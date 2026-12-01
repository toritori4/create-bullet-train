package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.config.Phase0bConfig;
import com.george_vi.electroenergetics.events.AddToElectricGraphEvent;
import com.george_vi.electroenergetics.events.FinishElectricSimulationEvent;
import com.george_vi.electroenergetics.foundation.nodes.AttachedNode;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.george_vi.electroenergetics.simulation.CircuitBuilder;
import com.george_vi.electroenergetics.simulation.SimulationResults;
import com.george_vi.electroenergetics.simulation.WrappedIndexedNode;
import com.george_vi.electroenergetics.simulation.electrical_properties.ElectricalProperties;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.george_vi.electroenergetics.simulation.simulator.SimulationTicker;
import com.lycoris.loconautics.trainphysics.SableTrain;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Production NeoForge event-driven {@link CeeCircuitBridge} for CEE 1.1.4 (ZERO Mixins, ZERO main-thread blocking).
 *
 * <p>Lifecycle alignment with CEE's {@link SimulationTicker}:
 * <ol>
 *   <li>Tick {@code T} {@code LevelTickEvent.Post}: Step 1.5 invalidation -> Phase 4A non-blocking read
 *       -> Phase 4B enqueue {@link CircuitIntent} with {@code circuitGen = G}.</li>
 *   <li>Tick {@code T+1} {@code tickServer} HEAD ({@link AddToElectricGraphEvent}): inject virtual
 *       {@link AttachedNode}s, grounding ({@code 1.0 / R_ground} Siemens), tap, and load resistor or
 *       Norton reverse-feed source into {@link CircuitBuilder}.</li>
 *   <li>Tick {@code T+1} {@code tickServer} TAIL ({@link FinishElectricSimulationEvent}): verify Break deletion,
 *       extract voltages/currents from {@link SimulationResults}, and publish immutable {@link SolvedCircuitSnapshot}
 *       into {@link AtomicReference}.</li>
 *   <li>Tick {@code T+2} {@code LevelTickEvent.Post}: Phase 4A reads snapshot in {@code O(100 ns)} with
 *       {@code resultAgeTicks = 1}.</li>
 * </ol>
 */
public final class NeoForgeCeeCircuitBridge implements CeeCircuitBridge {

    private record CircuitIntent(
            ResourceKey<Level> dimension,
            long circuitGen,
            long enqueuedTick,
            boolean connectPantograph,
            boolean isBreakStage,
            String feederId,
            @Nullable InWorldNodeConnection span,
            float spanT,
            double loadResistanceOhm,
            double regenInjectedW,
            double regenCurrentA,
            double regenSourceResistanceOhm,
            boolean forceTopologyRecreate
    ) {
    }

    private record ActiveInjection(
            long circuitGen,
            long enqueuedTick,
            long injectedTick,
            boolean connected,
            boolean isBreakStage,
            String feederId,
            boolean bridgingDetectedAtInject,
            double regenInjectedW
    ) {
    }

    private record DelayedSnapshot(long releaseTick, SolvedCircuitSnapshot snapshot) {
    }

    private static final class TrainCircuitSlot {
        final UUID trainId;
        final AttachedNode groundNode;
        final AttachedNode busNode;
        final CatenaryTapStrategy.TrainTapState tapState = new CatenaryTapStrategy.TrainTapState();
        final AtomicReference<CircuitIntent> pendingIntent = new AtomicReference<>();
        final AtomicReference<SolvedCircuitSnapshot> publishedSnapshot = new AtomicReference<>();
        final Deque<DelayedSnapshot> delayQueue = new ArrayDeque<>();

        @Nullable
        ResourceKey<Level> dimension;
        long circuitGen = 1L;
        PantoState pantoState = PantoState.DISCONNECTED;
        String activeFeederId = FeederTopologyIndex.FEEDER_NONE;
        @Nullable
        InWorldNodeConnection activeSpan;
        float activeSpanT = 0.5f;

        // 2-stage Break-Before-Make tracking
        String pendingFeederId = FeederTopologyIndex.FEEDER_NONE;
        @Nullable
        InWorldNodeConnection pendingSpan;
        float pendingSpanT = 0.5f;
        long breakRequestedGen = -1L;
        volatile long verifiedBreakGen = -1L;

        // Runtime bridging flag and recent energization memory
        boolean lastBridgingDetected;
        boolean everEnergized;
        long lastEnergizedTick = Long.MIN_VALUE;
        int connectingTicks;

        // Fault injection counters
        int forceDisconnectRemainingTicks;
        int delayHoldTicks;
        int delayRemainingTicks;
        boolean emitDelayedStaleOnce;

        // Active HEAD->TAIL injection metadata (main thread only)
        @Nullable
        ActiveInjection activeInjection;

        TrainCircuitSlot(UUID trainId, int baseNodeId) {
            this.trainId = trainId;
            this.groundNode = new AttachedNode(baseNodeId, FeederTopologyIndex.VIRTUAL_NODE_OWNER_PREFIX + "gnd");
            this.busNode = new AttachedNode(baseNodeId + 1, FeederTopologyIndex.VIRTUAL_NODE_OWNER_PREFIX + "bus");
        }
    }

    private final SweepPantographSensor sweepSensor = new SweepPantographSensor();
    private final Map<ResourceKey<Level>, FeederTopologyIndex> feederIndices = new HashMap<>();
    private final Map<ResourceKey<Level>, SimulationResults> lastProcessedResultsByDim = new HashMap<>();
    private final Map<ResourceKey<Level>, Double> lastCeeSolveMsByDim = new HashMap<>();
    private final Map<UUID, TrainCircuitSlot> slots = new ConcurrentHashMap<>();
    private final AtomicInteger nextNodeId = new AtomicInteger(10_000);

    private volatile CatenaryTapStrategy tapStrategy = CatenaryTapStrategy.create(CatenaryTapStrategy.Mode.SPAN_CUT);
    private boolean registered;
    private boolean configStrategySynced;

    @Override
    public void registerEvents() {
        if (registered) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::onAddToElectricGraph);
        NeoForge.EVENT_BUS.addListener(this::onFinishElectricSimulation);
        registered = true;
        CreateBulletTrain.LOGGER.info("[Phase0B] Registered NeoForgeCeeCircuitBridge (AddToElectricGraphEvent + FinishElectricSimulationEvent)");
    }

    @Override
    public void setTapStrategyMode(CatenaryTapStrategy.Mode mode) {
        if (mode == null || this.tapStrategy.mode() == mode) {
            return;
        }
        // Clean up any existing wire cuts before switching strategies
        CatenaryTapStrategy old = this.tapStrategy;
        for (TrainCircuitSlot slot : slots.values()) {
            old.cleanup(slot.tapState);
        }
        this.tapStrategy = CatenaryTapStrategy.create(mode);
        this.configStrategySynced = true;
        CreateBulletTrain.LOGGER.info("[Phase0B] Switched catenary tap strategy -> {}", mode.wireName());
    }

    @Override
    public CatenaryTapStrategy.Mode getTapStrategyMode() {
        syncStrategyFromConfigIfUnset();
        return this.tapStrategy.mode();
    }

    @Override
    public void injectSolverDelay(UUID trainId, int ticks) {
        TrainCircuitSlot slot = getOrCreateSlot(trainId);
        if (ticks <= 0) {
            slot.delayHoldTicks = 0;
            slot.delayRemainingTicks = 0;
            slot.emitDelayedStaleOnce = false;
            slot.delayQueue.clear();
            return;
        }
        slot.delayHoldTicks = ticks;
        slot.delayRemainingTicks = ticks;
        slot.emitDelayedStaleOnce = true;
    }

    @Override
    public void injectForceDisconnect(UUID trainId, int ticks) {
        TrainCircuitSlot slot = getOrCreateSlot(trainId);
        if (ticks <= 0) {
            slot.forceDisconnectRemainingTicks = 0;
            return;
        }
        slot.forceDisconnectRemainingTicks = ticks;
    }

    @Override
    public boolean isDelayFaultActive(UUID trainId) {
        TrainCircuitSlot slot = slots.get(trainId);
        return slot != null && (slot.delayRemainingTicks > 0 || !slot.delayQueue.isEmpty());
    }

    @Override
    public boolean isForceDisconnectActive(UUID trainId) {
        TrainCircuitSlot slot = slots.get(trainId);
        return slot != null && slot.forceDisconnectRemainingTicks > 0;
    }

    // -------------------------------------------------------------------------
    // Step 1.5: Pantograph Sweep Sensing, Immediate Invalidation, 2-Stage BBM
    // -------------------------------------------------------------------------

    @Override
    public Step15Observation step15ObserveAndInvalidate(
            ServerLevel level,
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            boolean isRailed,
            long obsTick
    ) {
        syncStrategyFromConfigIfUnset();
        UUID trainId = train.id();
        TrainCircuitSlot slot = getOrCreateSlot(trainId);
        slot.dimension = level.dimension();

        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        FeederTopologyIndex feederIndex = feederIndices.computeIfAbsent(level.dimension(), k -> new FeederTopologyIndex());

        String preferredFeeder = (slot.pantoState == PantoState.ENERGIZED || slot.pantoState == PantoState.CONNECTING)
                ? slot.activeFeederId
                : null;
        SweepPantographSensor.ContactSample rawSample = sweepSensor.sense(
                train,
                subLevel,
                sd,
                feederIndex,
                preferredFeeder,
                isRailed
        );

        boolean forceDisconnect = false;
        if (slot.forceDisconnectRemainingTicks > 0) {
            forceDisconnect = true;
            slot.forceDisconnectRemainingTicks--;
        }

        boolean effectiveContact = isRailed && !forceDisconnect && rawSample.hasContact() && rawSample.span() != null;
        boolean invalidatedThisTick = false;

        if (!effectiveContact) {
            // Immediate Step 1.5 invalidation on derailment, wire loss, or force_disconnect
            if (slot.pantoState != PantoState.DISCONNECTED) {
                slot.circuitGen++;
                invalidatedThisTick = true;
                slot.pantoState = PantoState.DISCONNECTED;
                slot.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                slot.activeSpan = null;
                slot.pendingFeederId = FeederTopologyIndex.FEEDER_NONE;
                slot.pendingSpan = null;
                slot.breakRequestedGen = -1L;
            }
        } else {
            String detectedFeeder = rawSample.feederId();
            InWorldNodeConnection detectedSpan = rawSample.span();
            float detectedT = rawSample.spanParamT();

            switch (slot.pantoState) {
                case DISCONNECTED -> {
                    slot.circuitGen++;
                    invalidatedThisTick = true;
                    slot.pantoState = PantoState.CONNECTING;
                    slot.activeFeederId = detectedFeeder;
                    slot.activeSpan = detectedSpan;
                    slot.activeSpanT = detectedT;
                }
                case CONNECTING, ENERGIZED -> {
                    if (!detectedFeeder.equals(slot.activeFeederId)) {
                        // 2-Stage Break-Before-Make: NEVER connect F2 in the same tick as F1.
                        // Immediately invalidate F1, transition to unenergized SWITCHING_BREAK.
                        slot.circuitGen++;
                        invalidatedThisTick = true;
                        slot.pantoState = PantoState.SWITCHING_BREAK;
                        slot.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                        slot.activeSpan = null;
                        slot.pendingFeederId = detectedFeeder;
                        slot.pendingSpan = detectedSpan;
                        slot.pendingSpanT = detectedT;
                        slot.breakRequestedGen = slot.circuitGen;
                        slot.verifiedBreakGen = -1L;
                        CreateBulletTrain.LOGGER.debug(
                                "[Phase0B] Train {} initiated 2-stage BBM SWITCHING_BREAK -> pending feeder={} (gen={})",
                                trainId.toString().substring(0, 8),
                                detectedFeeder,
                                slot.circuitGen
                        );
                    } else {
                        // Same feeder: Make-Before-Break allowed across consecutive spans without bumping circuitGen
                        slot.activeSpan = detectedSpan;
                        slot.activeSpanT = detectedT;
                    }
                }
                case SWITCHING_BREAK -> {
                    slot.pendingFeederId = detectedFeeder;
                    slot.pendingSpan = detectedSpan;
                    slot.pendingSpanT = detectedT;
                    // Transition to Make (CONNECTING) ONLY after FinishElectricSimulationEvent verified
                    // that the old cut/bus was completely absent from the solved CircuitBuilder and WireSimulationState.
                    if (slot.verifiedBreakGen == slot.breakRequestedGen && slot.breakRequestedGen > 0L) {
                        slot.circuitGen++;
                        invalidatedThisTick = true;
                        slot.pantoState = PantoState.CONNECTING;
                        slot.activeFeederId = detectedFeeder;
                        slot.activeSpan = detectedSpan;
                        slot.activeSpanT = detectedT;
                        slot.pendingFeederId = FeederTopologyIndex.FEEDER_NONE;
                        slot.pendingSpan = null;
                        slot.breakRequestedGen = -1L;
                        CreateBulletTrain.LOGGER.debug(
                                "[Phase0B] Train {} BBM Break verified -> Make CONNECTING feeder={} (gen={})",
                                trainId.toString().substring(0, 8),
                                detectedFeeder,
                                slot.circuitGen
                        );
                    }
                }
            }
        }

        if (slot.pantoState == PantoState.CONNECTING) {
            slot.connectingTicks++;
        } else {
            slot.connectingTicks = 0;
        }

        boolean pantoConnectedInCircuit =
                (slot.pantoState == PantoState.CONNECTING || slot.pantoState == PantoState.ENERGIZED)
                        && slot.activeSpan != null;
        String reportedFeeder = pantoConnectedInCircuit ? slot.activeFeederId : FeederTopologyIndex.FEEDER_NONE;
        boolean delayActive = slot.delayRemainingTicks > 0 || !slot.delayQueue.isEmpty();
        boolean wasEnergizedRecently = slot.everEnergized && (obsTick - slot.lastEnergizedTick <= 200L);

        return new Step15Observation(
                slot.circuitGen,
                slot.pantoState,
                pantoConnectedInCircuit,
                reportedFeeder,
                slot.activeSpan,
                slot.activeSpanT,
                slot.lastBridgingDetected,
                forceDisconnect,
                delayActive,
                invalidatedThisTick,
                wasEnergizedRecently,
                slot.connectingTicks,
                rawSample
        );
    }

    // -------------------------------------------------------------------------
    // Phase 4A: Non-Blocking Snapshot Read & Strict Gen / TTL Validation
    // -------------------------------------------------------------------------

    @Override
    public Phase4aEvaluation phase4aConsumeNonBlocking(
            UUID trainId,
            Step15Observation step15,
            long obsTick
    ) {
        TrainCircuitSlot slot = getOrCreateSlot(trainId);

        // Strictly non-blocking atomic read (ZERO Future#get, ZERO locks)
        long t0 = System.nanoTime();
        SolvedCircuitSnapshot snap = slot.publishedSnapshot.get();
        long waitNs = System.nanoTime() - t0;

        double latestDimSolveMs = slot.dimension != null
                ? lastCeeSolveMsByDim.getOrDefault(slot.dimension, 0.0)
                : 0.0;

        if (snap == null) {
            return new Phase4aEvaluation(
                    -1L,
                    -1,
                    false,
                    false,
                    true,
                    false,
                    step15.bridgingDetected(),
                    waitNs,
                    -1,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    latestDimSolveMs
            );
        }

        int ageTicks = (int) Math.max(0L, obsTick - snap.solvedTick());
        boolean genMatch = snap.circuitGen() == step15.circuitGen();
        boolean ttlExpired = ageTicks > Phase0bConfig.maxResultAgeTicks();
        boolean bridging = step15.bridgingDetected() || snap.bridgingDetected();
        double wireVoltageV = snap.wireVoltageMagV();
        boolean underVoltage = wireVoltageV < Phase0bConfig.minOperatingVoltageV();

        boolean stateAllowsPower = step15.pantoConnected()
                && (step15.pantoState() == PantoState.CONNECTING || step15.pantoState() == PantoState.ENERGIZED);

        boolean valid = stateAllowsPower
                && snap.connectedInCircuit()
                && genMatch
                && !ttlExpired
                && !bridging
                && !underVoltage;

        if (valid) {
            if (slot.pantoState == PantoState.CONNECTING) {
                slot.pantoState = PantoState.ENERGIZED;
            }
            slot.everEnergized = true;
            slot.lastEnergizedTick = obsTick;
        }

        // Report actual solved values only when generation matches & connected; otherwise zero electrical outputs
        // to prevent stale voltage/current leaking into control calculations.
        boolean safeToReportLive = stateAllowsPower && snap.connectedInCircuit() && genMatch && !ttlExpired && !bridging;

        return new Phase4aEvaluation(
                snap.circuitGen(),
                ageTicks,
                valid,
                ttlExpired,
                !genMatch,
                underVoltage,
                bridging,
                waitNs,
                snap.solverLatencyTicks(),
                safeToReportLive ? wireVoltageV : 0.0,
                safeToReportLive ? snap.signedWireVoltageV() : 0.0,
                safeToReportLive ? snap.drawnCurrentA() : 0.0,
                safeToReportLive ? snap.drawnPowerW() : 0.0,
                safeToReportLive ? snap.regenInjectedW() : 0.0,
                safeToReportLive ? snap.regenAcceptedW() : 0.0,
                snap.ceeSolveMs() > 0.0 ? snap.ceeSolveMs() : latestDimSolveMs
        );
    }

    // -------------------------------------------------------------------------
    // Phase 4B: Non-Blocking Enqueue (Topology vs Same-Edge Resistance / Norton)
    // -------------------------------------------------------------------------

    @Override
    public void phase4bEnqueueIntent(
            ServerLevel level,
            UUID trainId,
            Step15Observation step15,
            double targetLoadResistanceOhm,
            double regenInjectedW,
            double regenReferenceVoltageSignedV,
            boolean forceTopologyRecreate,
            long obsTick
    ) {
        TrainCircuitSlot slot = getOrCreateSlot(trainId);
        slot.dimension = level.dimension();

        boolean connect = step15.pantoConnected() && step15.activeSpan() != null;
        boolean isBreakStage = step15.pantoState() == PantoState.SWITCHING_BREAK;

        double safeLoadR = Mth.clamp(
                Double.isFinite(targetLoadResistanceOhm) ? targetLoadResistanceOhm : Phase0bConfig.idleAuxResistanceOhm(),
                Phase0bConfig.minLoadResistanceOhm(),
                Phase0bConfig.idleAuxResistanceOhm()
        );

        double effectiveRegenW = connect ? Math.max(0.0, regenInjectedW) : 0.0;
        double rSrc = Math.max(1.0, Phase0bConfig.regenSourceResistanceOhm());
        double regenCurrentA = 0.0;

        if (effectiveRegenW > 0.0) {
            double refMagV = Math.abs(regenReferenceVoltageSignedV);
            if (refMagV < Phase0bConfig.minOperatingVoltageV()) {
                refMagV = Phase0bConfig.nominalBusVoltageV();
            }
            // Overvoltage curtailment: smoothly clamp injected current to zero above maxOperatingVoltageV
            double maxV = Phase0bConfig.maxOperatingVoltageV();
            if (refMagV >= maxV) {
                effectiveRegenW = 0.0;
                regenCurrentA = 0.0;
            } else {
                double polaritySign = regenReferenceVoltageSignedV < -1.0 ? -1.0 : 1.0;
                double rawI = effectiveRegenW / Math.max(1.0, refMagV);
                // Add shunt compensation V/R_src so delivered Norton current tracks target regenInjectedW cleanly
                double compensatedI = rawI + (refMagV / rSrc);
                double clampedMagI = Math.min(Phase0bConfig.regenMaxCurrentA(), compensatedI);
                regenCurrentA = polaritySign * clampedMagI;
            }
        }

        CircuitIntent intent = new CircuitIntent(
                level.dimension(),
                step15.circuitGen(),
                obsTick,
                connect,
                isBreakStage,
                step15.feederId(),
                connect ? step15.activeSpan() : null,
                step15.activeSpanT(),
                safeLoadR,
                effectiveRegenW,
                regenCurrentA,
                rSrc,
                forceTopologyRecreate
        );
        slot.pendingIntent.set(intent);
    }

    // -------------------------------------------------------------------------
    // CEE Event Hook A (Main Thread, tickServer HEAD): AddToElectricGraphEvent
    // -------------------------------------------------------------------------

    private void onAddToElectricGraph(AddToElectricGraphEvent event) {
        if (!Phase0bConfig.enabled()) {
            return;
        }
        ServerLevel level = event.level;
        ResourceKey<Level> dim = level.dimension();
        long currentTick = level.getServer().getTickCount();
        CircuitBuilder builder = event.builder;
        InfrastructureSavedData sd = event.sd;
        FeederTopologyIndex feederIndex = feederIndices.computeIfAbsent(dim, k -> new FeederTopologyIndex());
        CatenaryTapStrategy strategy = this.tapStrategy;

        for (TrainCircuitSlot slot : slots.values()) {
            CircuitIntent intent = slot.pendingIntent.get();
            if (intent == null || !dim.equals(intent.dimension())) {
                continue;
            }

            if (!intent.connectPantograph() || intent.span() == null) {
                strategy.disconnect(slot.tapState, sd);
                slot.lastBridgingDetected = false;
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        false,
                        intent.isBreakStage(),
                        FeederTopologyIndex.FEEDER_NONE,
                        false,
                        0.0
                );
                continue;
            }

            // 1. Grounding bogey: CircuitBuilder#ground takes CONDUCTANCE in Siemens (1.0 / R_ground), NOT Ohms!
            builder.ground(slot.groundNode, Phase0bConfig.groundConductanceSiemens());

            // 2. Tap catenary span via selected strategy (Path A SPAN_CUT or Path B ENDPOINT_TAP)
            boolean tapped = strategy.connect(
                    slot.trainId,
                    slot.tapState,
                    builder,
                    sd,
                    intent.span(),
                    intent.spanT(),
                    slot.busNode,
                    Phase0bConfig.pantoContactResistanceOhm(),
                    intent.forceTopologyRecreate()
            );
            if (!tapped) {
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        false,
                        intent.isBreakStage(),
                        FeederTopologyIndex.FEEDER_NONE,
                        false,
                        0.0
                );
                continue;
            }

            // 3. Bus-group multi-feeder bridging assertion (Phase 0B §3.2 future multi-panto bus-group guard)
            boolean bridging = detectBusGroupBridging(builder, sd, feederIndex, slot.busNode, intent.span());
            if (bridging) {
                // Emergency abort: disconnect immediately so no cross-feeder bridge ever enters the solver
                strategy.disconnect(slot.tapState, sd);
                slot.lastBridgingDetected = true;
                CreateBulletTrain.LOGGER.error(
                        "[Phase0B] EMERGENCY: Cross-feeder bridging detected on bus group for train {} (gen={}) — disconnected!",
                        slot.trainId.toString().substring(0, 8),
                        intent.circuitGen()
                );
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        false,
                        false,
                        intent.feederId(),
                        true,
                        0.0
                );
                continue;
            }
            slot.lastBridgingDetected = false;

            // 4. Inject either Norton reverse-feed source (regen_inject) OR virtual load resistor (R > 0)
            if (intent.regenInjectedW() > 0.0 && Math.abs(intent.regenCurrentA()) > 1.0e-6) {
                // MUST use Norton current source (voltageSource = 0, isForcedVoltageSource = false) —
                // avoids MNA singularity & CEE SimulationTicker InWorldNode-only sourceAmps limitation.
                ElectricalProperties nortonSource = new ElectricalProperties(
                        intent.regenSourceResistanceOhm(),
                        0.0,
                        intent.regenCurrentA()
                );
                builder.connect(slot.groundNode, slot.busNode, nortonSource);
            } else {
                double rLoad = Math.max(Phase0bConfig.minLoadResistanceOhm(), intent.loadResistanceOhm());
                builder.connect(slot.groundNode, slot.busNode, ElectricalProperties.resistor(rLoad));
            }

            slot.activeInjection = new ActiveInjection(
                    intent.circuitGen(),
                    intent.enqueuedTick(),
                    currentTick,
                    true,
                    false,
                    intent.feederId(),
                    false,
                    intent.regenInjectedW()
            );
        }
    }

    // -------------------------------------------------------------------------
    // CEE Event Hook B (Main Thread, tickServer TAIL): FinishElectricSimulationEvent
    // -------------------------------------------------------------------------

    private void onFinishElectricSimulation(FinishElectricSimulationEvent event) {
        if (!Phase0bConfig.enabled()) {
            return;
        }
        ServerLevel level = event.level;
        ResourceKey<Level> dim = level.dimension();
        SimulationResults results = event.results;
        if (results == null) {
            return;
        }

        // Guard against CEE upstream quirk where SimulationTicker#future is not cleared on empty-node early return
        if (lastProcessedResultsByDim.get(dim) == results) {
            return;
        }
        lastProcessedResultsByDim.put(dim, results);

        long currentTick = level.getServer().getTickCount();
        double ceeSolveMs = SimulationTicker.profiler != null
                ? (SimulationTicker.profiler.getThreadedNanos() / 1_000_000.0)
                : 0.0;
        lastCeeSolveMsByDim.put(dim, ceeSolveMs);

        FeederTopologyIndex feederIndex = feederIndices.computeIfAbsent(dim, k -> new FeederTopologyIndex());
        feederIndex.refresh(event.sd, results.circuitBuilder, currentTick, false);

        CatenaryTapStrategy strategy = this.tapStrategy;

        for (TrainCircuitSlot slot : slots.values()) {
            if (!dim.equals(slot.dimension)) {
                continue;
            }
            // MinecraftServer#tickServer increments tickCount between HEAD (AddToElectricGraphEvent)
            // and TAIL (FinishElectricSimulationEvent), so currentTick is typically injectedTick + 1.
            ActiveInjection inj = slot.activeInjection;
            if (inj == null) {
                continue;
            }
            long tickDelta = currentTick - inj.injectedTick();
            if (tickDelta < 0L || tickDelta > 1L) {
                continue;
            }
            slot.activeInjection = null;

            // 1. Verify 2-stage BBM Break deletion reflection in the actually solved graph
            if (inj.isBreakStage()) {
                boolean disconnectedCleanly = strategy.verifyDisconnected(slot.tapState, results, event.sd, slot.busNode);
                if (disconnectedCleanly) {
                    slot.verifiedBreakGen = inj.circuitGen();
                }
            }

            // 2. Extract polarity-agnostic voltage & net pantograph current from solved graph
            double signedWireVoltageV = 0.0;
            double drawnCurrentA = 0.0;
            double drawnPowerW = 0.0;
            double regenAcceptedW = 0.0;
            boolean bridging = inj.bridgingDetectedAtInject();

            if (inj.connected() && !bridging) {
                double rawV = results.getVoltageAt(slot.busNode, slot.groundNode);
                signedWireVoltageV = Double.isFinite(rawV) ? rawV : 0.0;
                double iPantoIntoTrain = strategy.readPantographCurrentIntoTrain(slot.tapState, results);
                double netPowerIntoTrainW = signedWireVoltageV * iPantoIntoTrain;
                if (netPowerIntoTrainW >= 0.0) {
                    drawnPowerW = netPowerIntoTrainW;
                    drawnCurrentA = Math.abs(iPantoIntoTrain);
                    regenAcceptedW = 0.0;
                } else {
                    drawnPowerW = 0.0;
                    drawnCurrentA = 0.0;
                    regenAcceptedW = -netPowerIntoTrainW;
                }
            }

            int latencyTicks = (int) Math.max(0L, currentTick - inj.enqueuedTick());
            SolvedCircuitSnapshot snap = new SolvedCircuitSnapshot(
                    inj.circuitGen(),
                    inj.enqueuedTick(),
                    currentTick,
                    latencyTicks,
                    inj.feederId(),
                    inj.connected(),
                    bridging,
                    signedWireVoltageV,
                    drawnCurrentA,
                    drawnPowerW,
                    inj.regenInjectedW(),
                    regenAcceptedW,
                    ceeSolveMs
            );

            publishWithOptionalDelay(slot, snap, currentTick);
        }
    }

    private static void publishWithOptionalDelay(
            TrainCircuitSlot slot,
            SolvedCircuitSnapshot liveSnapshot,
            long currentTick
    ) {
        // Non-blocking artificial solver delay simulation (/btdebug phase0b delay_solver <ticks>)
        if (slot.delayRemainingTicks > 0) {
            slot.delayQueue.addLast(new DelayedSnapshot(currentTick + slot.delayHoldTicks, liveSnapshot));
            slot.delayRemainingTicks--;
            // Release any earlier queued snapshot whose releaseTick has arrived
            while (!slot.delayQueue.isEmpty() && slot.delayQueue.peekFirst().releaseTick() <= currentTick) {
                DelayedSnapshot due = slot.delayQueue.removeFirst();
                slot.publishedSnapshot.set(withEffectiveLatency(due.snapshot(), currentTick));
            }
            return;
        }

        if (!slot.delayQueue.isEmpty()) {
            // Drain one delayed stale snapshot first so Phase 4A visibly observes & rejects the late result
            if (slot.emitDelayedStaleOnce) {
                DelayedSnapshot stale = slot.delayQueue.removeFirst();
                slot.emitDelayedStaleOnce = false;
                slot.delayQueue.clear();
                slot.publishedSnapshot.set(withEffectiveLatency(stale.snapshot(), currentTick));
                return;
            }
            slot.delayQueue.clear();
        }

        slot.publishedSnapshot.set(liveSnapshot);
    }

    private static SolvedCircuitSnapshot withEffectiveLatency(SolvedCircuitSnapshot base, long publishTick) {
        int effectiveLatency = (int) Math.max(base.solverLatencyTicks(), publishTick - base.enqueuedTick());
        return new SolvedCircuitSnapshot(
                base.circuitGen(),
                base.enqueuedTick(),
                base.solvedTick(),
                effectiveLatency,
                base.feederId(),
                base.connectedInCircuit(),
                base.bridgingDetected(),
                base.signedWireVoltageV(),
                base.drawnCurrentA(),
                base.drawnPowerW(),
                base.regenInjectedW(),
                base.regenAcceptedW(),
                base.ceeSolveMs()
        );
    }

    /**
     * Checks the set of feeder IDs reachable from all non-ground contacts attached to {@code busNode}.
     * Supports single-pantograph now and multi-pantograph HV bus groups in Phase 1+.
     */
    private static boolean detectBusGroupBridging(
            CircuitBuilder builder,
            InfrastructureSavedData sd,
            FeederTopologyIndex feederIndex,
            AttachedNode busNode,
            InWorldNodeConnection primarySpan
    ) {
        Set<String> busFeederIds = new HashSet<>();
        String primaryFeeder = feederIndex.resolveFeederId(sd, primarySpan);
        if (!FeederTopologyIndex.FEEDER_NONE.equals(primaryFeeder)) {
            busFeederIds.add(primaryFeeder);
        }

        WrappedIndexedNode busWrapped = builder.getNode(busNode);
        if (busWrapped != null && busWrapped.adjacency != null) {
            List<WrappedIndexedNode> all = builder.allNodes();
            for (Int2ObjectMap.Entry<ElectricalProperties> edge : busWrapped.adjacency.int2ObjectEntrySet()) {
                int nbrOrd = edge.getIntKey();
                if (nbrOrd < 0 || nbrOrd >= all.size()) {
                    continue;
                }
                WrappedIndexedNode nbr = all.get(nbrOrd);
                if (nbr == null || feederIndex.isBulletTrainVirtualNode(nbr.node)) {
                    continue;
                }
                if (nbr.node instanceof InWorldNode iwn) {
                    String f = feederIndex.resolveFeederId(sd, iwn);
                    if (!FeederTopologyIndex.FEEDER_NONE.equals(f)) {
                        busFeederIds.add(f);
                    }
                }
            }
        }
        return busFeederIds.size() > 1;
    }

    private void syncStrategyFromConfigIfUnset() {
        if (configStrategySynced) {
            return;
        }
        CatenaryTapStrategy.Mode configured = CatenaryTapStrategy.Mode.parse(Phase0bConfig.tapStrategyRaw());
        if (configured != null && configured != this.tapStrategy.mode()) {
            this.tapStrategy = CatenaryTapStrategy.create(configured);
        }
        configStrategySynced = true;
    }

    private TrainCircuitSlot getOrCreateSlot(UUID trainId) {
        return slots.computeIfAbsent(trainId, id -> new TrainCircuitSlot(id, nextNodeId.getAndAdd(4)));
    }

    @Override
    public void removeTrain(UUID trainId) {
        TrainCircuitSlot slot = slots.remove(trainId);
        if (slot != null) {
            tapStrategy.cleanup(slot.tapState);
        }
        sweepSensor.removeTrain(trainId);
    }

    @Override
    public void clearAll() {
        for (TrainCircuitSlot slot : slots.values()) {
            tapStrategy.cleanup(slot.tapState);
        }
        slots.clear();
        sweepSensor.clearAll();
        feederIndices.clear();
        lastProcessedResultsByDim.clear();
        lastCeeSolveMsByDim.clear();
    }
}
