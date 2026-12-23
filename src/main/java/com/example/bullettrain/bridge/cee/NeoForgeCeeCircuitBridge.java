package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import com.example.bullettrain.track.ModTrackMaterials;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Production NeoForge event-driven {@link CeeCircuitBridge} for CEE 1.1.4 (ZERO Mixins, ZERO main-thread blocking).
 *
 * <p>Supports BOTH Phase 0B single-car trains and Phase 1 Stage 1A 6-car EMUs with:
 * <ul>
 *   <li>Per-car virtual {@link AttachedNode} bus &amp; grounding bogeys ({@code 1.0 / R_ground} Siemens)</li>
 *   <li>Virtual {@code 0.02 Ohm} {@link HvBusCoupler} connections between adjacent cars, with HV breaker state
 *       strictly independent of {@code controlLinkActive}</li>
 *   <li>2-pantograph (e.g., Cars 2 &amp; 5) independent 3D sweep sensing with:
 *     <ul>
 *       <li>{@link HvBusCoupler.BreakerMode#AUTO}: automatic inter-unit tie breaker opening upon cross-feeder
 *           straddling so Unit A and Unit B perform independent 2-stage {@code SWITCHING_BREAK} BBM</li>
 *       <li>{@link HvBusCoupler.BreakerMode#CLOSE}: conducting-bus-group 2-stage {@code SWITCHING_BREAK} fallback
 *           (disconnecting all pantographs in the closed bus group before making the new feeder)</li>
 *       <li>{@link HvBusCoupler.BreakerMode#OPEN}: HV bus isolation ({@code hvEnergizedUnits = 0}) while keeping
 *           {@code controlLinkActive = true}</li>
 *     </ul>
 *   </li>
 *   <li>Defense-in-depth BFS multi-feeder bridging assertion over every conducting bus component inside
 *       {@link AddToElectricGraphEvent}</li>
 * </ul>
 */
public final class NeoForgeCeeCircuitBridge implements CeeCircuitBridge {

    private static final String OWNER_GND = FeederTopologyIndex.VIRTUAL_NODE_OWNER_PREFIX + "gnd";
    private static final String OWNER_BUS = FeederTopologyIndex.VIRTUAL_NODE_OWNER_PREFIX + "bus";

    private record PantoIntent(
            int pantoIndex,
            int canonicalCarIdx,
            UUID carTrainId,
            boolean connect,
            boolean isBreakStage,
            String feederId,
            @Nullable InWorldNodeConnection span,
            float spanT
    ) {
    }

    private record CircuitIntent(
            ResourceKey<Level> dimension,
            long circuitGen,
            long enqueuedTick,
            int carCount,
            int busTieCouplerIndex,
            boolean[] carRailed,
            boolean[] carOnSlabTrack,
            int[] carMotorCounts,
            boolean[] couplerClosed,
            boolean tieBreakerClosed,
            boolean anyBreakStage,
            List<PantoIntent> pantoIntents,
            double loadResistanceOhm,
            double regenInjectedW,
            double regenCurrentA,
            double regenSourceResistanceOhm,
            boolean forceTopologyRecreate
    ) {
    }

    private record PantoInjection(
            int pantoIndex,
            int canonicalCarIdx,
            boolean connected,
            boolean isBreakStage,
            String feederId
    ) {
    }

    private record ActiveInjection(
            long circuitGen,
            long enqueuedTick,
            long injectedTick,
            int carCount,
            int busTieCouplerIndex,
            boolean tieBreakerClosed,
            boolean anyConnected,
            boolean anyBreakStage,
            List<PantoInjection> pantoInjections,
            boolean[] couplerClosed,
            int[] carMotorCounts,
            int injectedVirtualNodes,
            String primaryFeederId,
            boolean bridgingDetectedAtInject,
            double regenInjectedW
    ) {
    }

    private record DelayedSnapshot(long releaseTick, SolvedCircuitSnapshot snapshot) {
    }

    private record CarBusNodes(AttachedNode groundNode, AttachedNode busNode) {
    }

    private static final class PantoSlot {
        final int canonicalCarIdx;
        final UUID carTrainId;
        final CatenaryTapStrategy.TrainTapState tapState = new CatenaryTapStrategy.TrainTapState();

        PantoState state = PantoState.DISCONNECTED;
        String activeFeederId = FeederTopologyIndex.FEEDER_NONE;
        @Nullable
        InWorldNodeConnection activeSpan;
        float activeSpanT = 0.5f;

        long breakRequestedGen = -1L;
        volatile long verifiedBreakGen = -1L;
        int connectingTicks;
        boolean spatialWireDetected;
        double spatialWireWorldY = Double.NaN;

        PantoSlot(int canonicalCarIdx, UUID carTrainId) {
            this.canonicalCarIdx = canonicalCarIdx;
            this.carTrainId = carTrainId;
        }
    }

    private static final class TrainCircuitSlot {
        final UUID consistId;
        final AtomicReference<CircuitIntent> pendingIntent = new AtomicReference<>();
        final AtomicReference<SolvedCircuitSnapshot> publishedSnapshot = new AtomicReference<>();
        final Deque<DelayedSnapshot> delayQueue = new ArrayDeque<>();

        @Nullable
        ResourceKey<Level> dimension;
        @Nullable
        String topologyFingerprint;

        CarBusNodes[] carNodes;
        HvBusCoupler[] couplers;
        List<PantoSlot> pantoSlots;
        int busTieCouplerIndex = -1;

        HvBusCoupler.BreakerMode breakerMode = HvBusCoupler.BreakerMode.AUTO;
        boolean breakerModeChanged;
        boolean tieBreakerClosed = true;
        long tieOpenRequestedGen = -1L;
        volatile long verifiedTieOpenGen = -1L;

        long circuitGen = 1L;
        boolean lastBridgingDetected;
        boolean everEnergized;
        long lastEnergizedTick = Long.MIN_VALUE;

        // Fault injection counters
        int forceDisconnectRemainingTicks;
        int delayHoldTicks;
        int delayRemainingTicks;
        boolean emitDelayedStaleOnce;

        // Consist-wide pantograph fold / non-electrified auto-lower state (Stage 3D-1)
        ConsistPantoCommand pantoCommand = ConsistPantoCommand.AUTO_RAISE;
        int pantoNoWireTicks;
        boolean pantoAutoLowered;
        float pantoExtension = 1.0f;
        boolean anySpatialWireDetected;

        // Active HEAD->TAIL injection metadata (main thread only)
        @Nullable
        ActiveInjection activeInjection;

        TrainCircuitSlot(UUID consistId, AttachedNode gnd0, AttachedNode bus0) {
            this.consistId = consistId;
            this.carNodes = new CarBusNodes[]{new CarBusNodes(gnd0, bus0)};
            this.couplers = new HvBusCoupler[0];
            this.pantoSlots = new ArrayList<>(List.of(new PantoSlot(0, consistId)));
        }
    }

    private final SweepPantographSensor sweepSensor = new SweepPantographSensor();
    private final Map<ResourceKey<Level>, FeederTopologyIndex> feederIndices = new HashMap<>();
    private final Map<ResourceKey<Level>, SimulationResults> lastProcessedResultsByDim = new HashMap<>();
    private final Map<ResourceKey<Level>, Double> lastCeeSolveMsByDim = new HashMap<>();
    private final Map<UUID, TrainCircuitSlot> slots = new ConcurrentHashMap<>();
    private final AtomicInteger nextNodeId = new AtomicInteger(10_000);

    private static final float PANTO_EXT_STEP_PER_TICK = 1.0f / 24.0f;
    private static final float PANTO_ELECTRICAL_CONTACT_THRESHOLD = 0.85f;

    private volatile CatenaryTapStrategy tapStrategy = CatenaryTapStrategy.create(CatenaryTapStrategy.Mode.SPAN_CUT);
    @Nullable
    private volatile Boolean autoLowerRuntimeOverride;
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
        CreateBulletTrain.LOGGER.info("[Phase0B/1A] Registered NeoForgeCeeCircuitBridge (AddToElectricGraphEvent + FinishElectricSimulationEvent)");
    }

    @Override
    public void setTapStrategyMode(CatenaryTapStrategy.Mode mode) {
        if (mode == null || this.tapStrategy.mode() == mode) {
            return;
        }
        CatenaryTapStrategy old = this.tapStrategy;
        for (TrainCircuitSlot slot : slots.values()) {
            for (PantoSlot panto : slot.pantoSlots) {
                old.cleanup(panto.tapState);
            }
        }
        this.tapStrategy = CatenaryTapStrategy.create(mode);
        this.configStrategySynced = true;
        CreateBulletTrain.LOGGER.info("[Phase0B/1A] Switched catenary tap strategy -> {}", mode.wireName());
    }

    @Override
    public CatenaryTapStrategy.Mode getTapStrategyMode() {
        syncStrategyFromConfigIfUnset();
        return this.tapStrategy.mode();
    }

    @Override
    public void setBreakerMode(UUID consistId, HvBusCoupler.BreakerMode mode) {
        if (mode == null) {
            return;
        }
        TrainCircuitSlot slot = getOrCreateSlot(consistId);
        if (slot.breakerMode != mode) {
            slot.breakerMode = mode;
            slot.breakerModeChanged = true;
        }
    }

    @Override
    public HvBusCoupler.BreakerMode getBreakerMode(UUID consistId) {
        TrainCircuitSlot slot = slots.get(consistId);
        return slot == null ? HvBusCoupler.BreakerMode.AUTO : slot.breakerMode;
    }

    @Override
    public void setConsistPantoCommand(UUID consistId, ConsistPantoCommand command) {
        if (consistId == null || command == null) {
            return;
        }
        TrainCircuitSlot slot = getOrCreateSlot(consistId);
        if (slot.pantoCommand != command) {
            slot.pantoCommand = command;
            if (command == ConsistPantoCommand.AUTO_RAISE) {
                slot.pantoNoWireTicks = 0;
                slot.pantoAutoLowered = false;
            }
        }
    }

    @Override
    public ConsistPantoCommand toggleConsistPantoCommand(UUID consistId) {
        TrainCircuitSlot slot = getOrCreateSlot(consistId);
        ConsistPantoCommand next = slot.pantoCommand == ConsistPantoCommand.AUTO_RAISE
                ? ConsistPantoCommand.FORCE_LOWER
                : ConsistPantoCommand.AUTO_RAISE;
        setConsistPantoCommand(consistId, next);
        return next;
    }

    @Override
    public ConsistPantoCommand getConsistPantoCommand(UUID consistId) {
        TrainCircuitSlot slot = slots.get(consistId);
        return slot == null ? ConsistPantoCommand.AUTO_RAISE : slot.pantoCommand;
    }

    @Override
    public void setAutoLowerOverride(@Nullable Boolean enabled) {
        this.autoLowerRuntimeOverride = enabled;
    }

    @Override
    public boolean isAutoLowerEffective() {
        Boolean ov = this.autoLowerRuntimeOverride;
        return ov != null ? ov : Phase3Config.autoLowerPantographNonElectrified();
    }

    @Override
    public String formatPantoStatus(UUID consistId) {
        TrainCircuitSlot slot = slots.get(consistId);
        if (slot == null) {
            return "untracked";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "cmd=%s ext=%.2f autoLowered=%s noWire=%dt/%dt spatialWire=%s autoLowerCfg=%s",
                slot.pantoCommand.name(),
                slot.pantoExtension,
                slot.pantoAutoLowered,
                slot.pantoNoWireTicks,
                Phase3Config.autoLowerNoWireDelayTicks(),
                slot.anySpatialWireDetected,
                isAutoLowerEffective()
        ));
        for (int i = 0; i < slot.pantoSlots.size(); i++) {
            PantoSlot p = slot.pantoSlots.get(i);
            sb.append(String.format(
                    Locale.ROOT,
                    " P%d(car=%d,%s,wire=%s,wireY=%s)",
                    i + 1,
                    p.canonicalCarIdx + 1,
                    p.state.name(),
                    p.spatialWireDetected,
                    Double.isFinite(p.spatialWireWorldY) ? String.format(Locale.ROOT, "%.2f", p.spatialWireWorldY) : "none"
            ));
        }
        return sb.toString();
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
    // Step 1.5 (Single-Car Backward-Compatible Path)
    // -------------------------------------------------------------------------

    @Override
    public Step15Observation step15ObserveAndInvalidate(
            ServerLevel level,
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            boolean isRailed,
            long obsTick
    ) {
        UUID trainId = train.id();
        UUID subId = train.car() != null ? train.car().subLevelId() : trainId;
        int runtimeId = subLevel != null ? subLevel.getRuntimeId() : -1;
        TrainConsistSnapshot.CarSnapshot car = new TrainConsistSnapshot.CarSnapshot(
                0,
                0,
                trainId,
                subId,
                runtimeId,
                train,
                subLevel,
                1.0,
                isRailed,
                true,
                subLevel != null ? subLevel.boundingBox() : null,
                List.of()
        );
        TrainConsistSnapshot singleConsist = new TrainConsistSnapshot(
                trainId,
                level.dimension(),
                List.of(car),
                List.of(car),
                1.0,
                0.0,
                !isRailed,
                isRailed,
                true,
                car.worldBox() != null ? List.of(car.worldBox()) : List.of(),
                List.of(0),
                -1,
                level.dimension().location() + "|" + trainId + ":" + subId + ":" + runtimeId
        );
        return step15ObserveConsist(level, singleConsist, obsTick).primaryStep15();
    }

    // -------------------------------------------------------------------------
    // Step 1.5 (Unified Multi-Car Consist: 2-Pantograph + HvBusCoupler + 2-Stage BBM)
    // -------------------------------------------------------------------------

    @Override
    public ConsistStep15Observation step15ObserveConsist(
            ServerLevel level,
            TrainConsistSnapshot consist,
            long obsTick
    ) {
        syncStrategyFromConfigIfUnset();
        UUID consistId = consist.consistId();
        TrainCircuitSlot slot = getOrCreateSlot(consistId);
        slot.dimension = level.dimension();

        boolean invalidatedThisTick = ensureConsistCircuitTopology(slot, consist);
        if (slot.breakerModeChanged) {
            slot.breakerModeChanged = false;
            invalidatedThisTick = true;
        }

        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        FeederTopologyIndex feederIndex = feederIndices.computeIfAbsent(level.dimension(), k -> new FeederTopologyIndex());

        boolean forceDisconnect = false;
        if (slot.forceDisconnectRemainingTicks > 0) {
            forceDisconnect = true;
            slot.forceDisconnectRemainingTicks--;
        }

        int pantoCount = slot.pantoSlots.size();
        int carCount = consist.carCount();
        SweepPantographSensor.ContactSample[] samples = new SweepPantographSensor.ContactSample[pantoCount];
        boolean[] spatialContact = new boolean[pantoCount];
        boolean[] rawContact = new boolean[pantoCount];
        String[] rawFeeder = new String[pantoCount];
        InWorldNodeConnection[] rawSpan = new InWorldNodeConnection[pantoCount];
        float[] rawT = new float[pantoCount];
        SweepPantographSensor.ContactSample firstSample = null;
        boolean anySpatialWire = false;

        List<Float> carSpatialWireWorldY = new ArrayList<>(carCount);
        for (int c = 0; c < carCount; c++) {
            carSpatialWireWorldY.add(Float.NaN);
        }

        List<TrainConsistSnapshot.CarSnapshot> canonicalCars = consist.canonicalCars();
        // 1. Spatial catenary sensing ALWAYS runs (even when lowered) for auto-raise & height tracking
        for (int i = 0; i < pantoCount; i++) {
            PantoSlot p = slot.pantoSlots.get(i);
            TrainConsistSnapshot.CarSnapshot car = canonicalCars.get(p.canonicalCarIdx);
            String preferredFeeder = (p.state == PantoState.ENERGIZED || p.state == PantoState.CONNECTING)
                    ? p.activeFeederId
                    : null;
            SweepPantographSensor.ContactSample sample = sweepSensor.sense(
                    car.train(),
                    car.subLevel(),
                    car.primaryPantoPos(),
                    sd,
                    feederIndex,
                    preferredFeeder,
                    car.railed()
            );
            samples[i] = sample;
            if (i == 0) {
                firstSample = sample;
            }
            boolean hasWire = car.railed() && sample.hasContact() && sample.span() != null;
            spatialContact[i] = hasWire;
            p.spatialWireDetected = hasWire;
            p.spatialWireWorldY = hasWire ? sample.wireWorldY() : Double.NaN;
            if (hasWire) {
                anySpatialWire = true;
                if (Double.isFinite(sample.wireWorldY())
                        && p.canonicalCarIdx >= 0
                        && p.canonicalCarIdx < carCount) {
                    carSpatialWireWorldY.set(p.canonicalCarIdx, (float) sample.wireWorldY());
                }
            }
        }

        // 2. Non-electrified auto-lower & immediate auto-raise hysteresis + smooth 1.2s extension
        boolean autoLowerEnabled = isAutoLowerEffective();
        int noWireDelayTicks = Phase3Config.autoLowerNoWireDelayTicks();
        slot.anySpatialWireDetected = anySpatialWire;
        if (!autoLowerEnabled) {
            slot.pantoNoWireTicks = 0;
            slot.pantoAutoLowered = false;
        } else if (slot.pantoCommand == ConsistPantoCommand.AUTO_RAISE) {
            if (anySpatialWire) {
                slot.pantoNoWireTicks = 0;
                slot.pantoAutoLowered = false;
            } else {
                slot.pantoNoWireTicks++;
                if (slot.pantoNoWireTicks >= noWireDelayTicks) {
                    slot.pantoAutoLowered = true;
                }
            }
        } else {
            if (anySpatialWire) {
                slot.pantoNoWireTicks = 0;
            }
            slot.pantoAutoLowered = false;
        }

        boolean consistShouldRaise = (slot.pantoCommand == ConsistPantoCommand.AUTO_RAISE) && !slot.pantoAutoLowered;
        if (consistShouldRaise) {
            slot.pantoExtension = Math.min(1.0f, slot.pantoExtension + PANTO_EXT_STEP_PER_TICK);
        } else {
            slot.pantoExtension = Math.max(0.0f, slot.pantoExtension - PANTO_EXT_STEP_PER_TICK);
        }

        // 3. Electrical collection eligibility gate (preserves 2-stage BBM & bridging assertions untouched)
        for (int i = 0; i < pantoCount; i++) {
            PantoSlot p = slot.pantoSlots.get(i);
            TrainConsistSnapshot.CarSnapshot car = canonicalCars.get(p.canonicalCarIdx);
            boolean electricallyEligible = consistShouldRaise
                    && car.hasManualRaisedPantograph()
                    && slot.pantoExtension >= PANTO_ELECTRICAL_CONTACT_THRESHOLD;
            boolean contact = electricallyEligible && spatialContact[i] && !forceDisconnect;
            rawContact[i] = contact;
            rawFeeder[i] = contact ? samples[i].feederId() : FeederTopologyIndex.FEEDER_NONE;
            rawSpan[i] = contact ? samples[i].span() : null;
            rawT[i] = contact ? samples[i].spanParamT() : 0.5f;
        }

        int tieIdx = slot.busTieCouplerIndex;
        boolean controlLinkActive = consist.controlLinkIntact();
        for (HvBusCoupler coupler : slot.couplers) {
            coupler.setControlLinkActive(controlLinkActive);
        }

        boolean topologyOrStateBumped = invalidatedThisTick;
        boolean tieJustOpened = false;

        if (slot.breakerMode == HvBusCoupler.BreakerMode.OPEN) {
            // 1A-T2: HV bus isolated -> traction 0 W, controlLinkActive remains true
            if (slot.tieBreakerClosed) {
                slot.tieBreakerClosed = false;
                topologyOrStateBumped = true;
            }
            for (HvBusCoupler coupler : slot.couplers) {
                coupler.setHvBreakerClosed(false);
            }
            for (PantoSlot p : slot.pantoSlots) {
                if (p.state != PantoState.DISCONNECTED) {
                    p.state = PantoState.DISCONNECTED;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                    p.breakRequestedGen = -1L;
                    topologyOrStateBumped = true;
                }
            }
        } else if (slot.breakerMode == HvBusCoupler.BreakerMode.TIE_OPEN && tieIdx >= 0) {
            // Stage 3A §1.2: Inter-unit tie breaker forced OPEN; Unit 0 and Unit 1 operate independently
            boolean prevTieClosed = slot.tieBreakerClosed;
            if (slot.tieBreakerClosed) {
                slot.tieBreakerClosed = false;
                tieJustOpened = true;
                topologyOrStateBumped = true;
            }
            for (int k = 0; k < slot.couplers.length; k++) {
                slot.couplers[k].setHvBreakerClosed(k != tieIdx);
            }
            List<Integer> unit0Pantos = new ArrayList<>();
            List<Integer> unit1Pantos = new ArrayList<>();
            for (int i = 0; i < pantoCount; i++) {
                PantoSlot p = slot.pantoSlots.get(i);
                (p.canonicalCarIdx <= tieIdx ? unit0Pantos : unit1Pantos).add(i);
            }
            boolean changed0 = updateConductingBusGroupBbm(
                    slot, consist, unit0Pantos, rawContact, rawFeeder, rawSpan, rawT, tieJustOpened && prevTieClosed
            );
            boolean changed1 = updateConductingBusGroupBbm(
                    slot, consist, unit1Pantos, rawContact, rawFeeder, rawSpan, rawT, tieJustOpened && prevTieClosed
            );
            topologyOrStateBumped |= (changed0 || changed1);
        } else if (slot.breakerMode == HvBusCoupler.BreakerMode.AUTO && tieIdx >= 0 && pantoCount >= 2) {
            // AUTO mode on multi-car consist with inter-unit tie breaker (Car 3 <-> Car 4)
            for (int k = 0; k < slot.couplers.length; k++) {
                if (k != tieIdx) {
                    slot.couplers[k].setHvBreakerClosed(true);
                }
            }

            List<Integer> unit0Pantos = new ArrayList<>();
            List<Integer> unit1Pantos = new ArrayList<>();
            Set<String> unit0Feeders = new HashSet<>();
            Set<String> unit1Feeders = new HashSet<>();
            boolean anyUnitTransitioning = false;

            for (int i = 0; i < pantoCount; i++) {
                PantoSlot p = slot.pantoSlots.get(i);
                boolean isUnit0 = p.canonicalCarIdx <= tieIdx;
                (isUnit0 ? unit0Pantos : unit1Pantos).add(i);
                Set<String> uSet = isUnit0 ? unit0Feeders : unit1Feeders;
                if (rawContact[i] && !FeederTopologyIndex.FEEDER_NONE.equals(rawFeeder[i])) {
                    uSet.add(rawFeeder[i]);
                }
                if ((p.state == PantoState.CONNECTING || p.state == PantoState.ENERGIZED)
                        && !FeederTopologyIndex.FEEDER_NONE.equals(p.activeFeederId)) {
                    uSet.add(p.activeFeederId);
                }
                if (p.state == PantoState.SWITCHING_BREAK) {
                    anyUnitTransitioning = true;
                } else if ((p.state == PantoState.CONNECTING || p.state == PantoState.ENERGIZED)
                        && rawContact[i]
                        && !rawFeeder[i].equals(p.activeFeederId)) {
                    anyUnitTransitioning = true;
                }
            }

            boolean crossUnitConflict = hasCrossUnitFeederConflict(unit0Feeders, unit1Feeders);
            boolean prevTieClosed = slot.tieBreakerClosed;

            if (crossUnitConflict || anyUnitTransitioning) {
                if (slot.tieBreakerClosed) {
                    slot.tieBreakerClosed = false;
                    tieJustOpened = true;
                    topologyOrStateBumped = true;
                }
            } else if (!slot.tieBreakerClosed) {
                // Safe re-close ONLY when both units are ENERGIZED on the exact same feeder, OR all disconnected
                boolean allEnergizedSameFeeder = !unit0Feeders.isEmpty()
                        && unit0Feeders.size() == 1
                        && unit0Feeders.equals(unit1Feeders)
                        && allPantosInState(slot.pantoSlots, PantoState.ENERGIZED);
                boolean allDisconnected = unit0Feeders.isEmpty()
                        && unit1Feeders.isEmpty()
                        && allPantosInState(slot.pantoSlots, PantoState.DISCONNECTED);
                if (allEnergizedSameFeeder || allDisconnected) {
                    slot.tieBreakerClosed = true;
                    slot.tieOpenRequestedGen = -1L;
                    topologyOrStateBumped = true;
                }
            }

            slot.couplers[tieIdx].setHvBreakerClosed(slot.tieBreakerClosed);

            if (slot.tieBreakerClosed) {
                List<Integer> allPantos = new ArrayList<>(pantoCount);
                for (int i = 0; i < pantoCount; i++) {
                    allPantos.add(i);
                }
                boolean changed = updateConductingBusGroupBbm(
                        slot, consist, allPantos, rawContact, rawFeeder, rawSpan, rawT, false
                );
                topologyOrStateBumped |= changed;
            } else {
                // Split into independent Unit 0 and Unit 1 conducting bus groups
                boolean changed0 = updateConductingBusGroupBbm(
                        slot, consist, unit0Pantos, rawContact, rawFeeder, rawSpan, rawT, tieJustOpened && prevTieClosed
                );
                boolean changed1 = updateConductingBusGroupBbm(
                        slot, consist, unit1Pantos, rawContact, rawFeeder, rawSpan, rawT, tieJustOpened && prevTieClosed
                );
                topologyOrStateBumped |= (changed0 || changed1);
            }
        } else {
            // CLOSE mode OR single-car / single-pantograph consist -> 1 conducting bus group with group-level 2-stage BBM fallback
            if (!slot.tieBreakerClosed) {
                slot.tieBreakerClosed = true;
                slot.tieOpenRequestedGen = -1L;
                topologyOrStateBumped = true;
            }
            for (HvBusCoupler coupler : slot.couplers) {
                coupler.setHvBreakerClosed(true);
            }
            List<Integer> allPantos = new ArrayList<>(pantoCount);
            for (int i = 0; i < pantoCount; i++) {
                allPantos.add(i);
            }
            boolean changed = updateConductingBusGroupBbm(
                    slot, consist, allPantos, rawContact, rawFeeder, rawSpan, rawT, false
            );
            topologyOrStateBumped |= changed;
        }

        if (topologyOrStateBumped) {
            slot.circuitGen++;
            invalidatedThisTick = true;
            if (tieJustOpened) {
                slot.tieOpenRequestedGen = slot.circuitGen;
                slot.verifiedTieOpenGen = -1L;
            }
            for (PantoSlot p : slot.pantoSlots) {
                if (p.state == PantoState.SWITCHING_BREAK && p.breakRequestedGen < 0L) {
                    p.breakRequestedGen = slot.circuitGen;
                    p.verifiedBreakGen = -1L;
                }
            }
        }

        // Build immutable per-pantograph snapshots & aggregate state
        List<PantoSnapshot> pantoSnaps = new ArrayList<>(pantoCount);
        boolean anyConnected = false;
        boolean anyBreak = false;
        boolean anyConnecting = false;
        int maxConnectingTicks = 0;
        boolean unit0Connected = false;
        boolean unit1Connected = false;

        for (PantoSlot p : slot.pantoSlots) {
            if (p.state == PantoState.CONNECTING) {
                p.connectingTicks++;
                anyConnecting = true;
                maxConnectingTicks = Math.max(maxConnectingTicks, p.connectingTicks);
            } else {
                p.connectingTicks = 0;
            }
            if (p.state == PantoState.SWITCHING_BREAK) {
                anyBreak = true;
            }
            boolean connected = (p.state == PantoState.CONNECTING || p.state == PantoState.ENERGIZED)
                    && p.activeSpan != null;
            if (connected) {
                anyConnected = true;
                if (tieIdx >= 0 && p.canonicalCarIdx > tieIdx) {
                    unit1Connected = true;
                } else {
                    unit0Connected = true;
                }
            }
            pantoSnaps.add(new PantoSnapshot(
                    p.canonicalCarIdx,
                    connected ? p.activeFeederId : FeederTopologyIndex.FEEDER_NONE,
                    p.state,
                    connected,
                    connected ? p.activeSpan : null,
                    p.activeSpanT,
                    p.connectingTicks
            ));
        }

        int connectedUnits;
        if (!anyConnected) {
            connectedUnits = 0;
        } else if (tieIdx < 0) {
            connectedUnits = 1;
        } else if (slot.tieBreakerClosed) {
            connectedUnits = 2;
        } else {
            connectedUnits = (unit0Connected ? 1 : 0) + (unit1Connected ? 1 : 0);
        }

        // Compute per-car conducting HV bus connectivity and active connected motor count (Stage 3A §1.2)
        boolean[] currentCouplerClosed = new boolean[slot.couplers.length];
        for (int k = 0; k < slot.couplers.length; k++) {
            currentCouplerClosed[k] = slot.couplers[k].isHvBreakerClosed();
        }
        int[] compId = computeBusComponents(carCount, currentCouplerClosed);
        Set<Integer> connectedComps = new HashSet<>();
        for (PantoSnapshot ps : pantoSnaps) {
            if (ps.connected() && ps.canonicalCarIndex() >= 0 && ps.canonicalCarIndex() < carCount) {
                connectedComps.add(compId[ps.canonicalCarIndex()]);
            }
        }
        List<Boolean> carUnitConnected = new ArrayList<>(carCount);
        int activeConnectedMotors = 0;
        for (int i = 0; i < carCount; i++) {
            boolean conn = slot.breakerMode != HvBusCoupler.BreakerMode.OPEN && connectedComps.contains(compId[i]);
            carUnitConnected.add(conn);
            if (conn) {
                activeConnectedMotors += canonicalCars.get(i).motorCount();
            }
        }

        boolean delayActive = slot.delayRemainingTicks > 0 || !slot.delayQueue.isEmpty();
        boolean wasEnergizedRecently = slot.everEnergized && (obsTick - slot.lastEnergizedTick <= 200L);

        PantoSnapshot primary = pantoSnaps.isEmpty() ? PantoSnapshot.ABSENT : pantoSnaps.get(0);
        // If Panto 1 is disconnected/breaking but Panto 2 is connected, report primary connected status for Phase 0B compat
        PantoSnapshot effectivePrimary = primary;
        if (!primary.connected() && pantoSnaps.size() >= 2 && pantoSnaps.get(1).connected()) {
            effectivePrimary = pantoSnaps.get(1);
        }

        Step15Observation primaryStep15 = new Step15Observation(
                slot.circuitGen,
                effectivePrimary.state(),
                anyConnected,
                effectivePrimary.feederId(),
                effectivePrimary.activeSpan(),
                effectivePrimary.activeSpanT(),
                slot.lastBridgingDetected,
                forceDisconnect,
                delayActive,
                invalidatedThisTick,
                wasEnergizedRecently,
                maxConnectingTicks,
                firstSample != null ? firstSample : SweepPantographSensor.ContactSample.disconnected(Vec3.ZERO, 0, 0)
        );

        return new ConsistStep15Observation(
                slot.circuitGen,
                slot.breakerMode,
                slot.tieBreakerClosed,
                controlLinkActive,
                Collections.unmodifiableList(pantoSnaps),
                connectedUnits,
                anyConnected,
                anyBreak,
                anyConnecting,
                maxConnectingTicks,
                slot.lastBridgingDetected,
                forceDisconnect,
                delayActive,
                invalidatedThisTick,
                wasEnergizedRecently,
                primaryStep15,
                Collections.unmodifiableList(carUnitConnected),
                activeConnectedMotors,
                slot.pantoCommand,
                slot.pantoAutoLowered,
                slot.pantoNoWireTicks,
                slot.pantoExtension,
                anySpatialWire,
                Collections.unmodifiableList(carSpatialWireWorldY)
        );
    }

    /**
     * Unified 2-stage Break-Before-Make state machine for a single electrically conducting HV bus group.
     * Structurally guarantees zero cross-feeder bridging whether the group has 1 pantograph (AUTO split / 1-car)
     * or multiple pantographs (CLOSE / indivisible bus group).
     */
    private boolean updateConductingBusGroupBbm(
            TrainCircuitSlot slot,
            TrainConsistSnapshot consist,
            List<Integer> groupPantoIndices,
            boolean[] rawContact,
            String[] rawFeeder,
            InWorldNodeConnection[] rawSpan,
            float[] rawT,
            boolean requireTieOpenVerificationBeforeMake
    ) {
        if (groupPantoIndices.isEmpty()) {
            return false;
        }

        String groupActiveFeeder = FeederTopologyIndex.FEEDER_NONE;
        boolean groupInBreak = false;
        for (int idx : groupPantoIndices) {
            PantoSlot p = slot.pantoSlots.get(idx);
            if (p.state == PantoState.SWITCHING_BREAK) {
                groupInBreak = true;
            }
            if ((p.state == PantoState.CONNECTING || p.state == PantoState.ENERGIZED)
                    && !FeederTopologyIndex.FEEDER_NONE.equals(p.activeFeederId)) {
                groupActiveFeeder = p.activeFeederId;
            }
        }

        // Resolve target feeder across all pantographs in this conducting bus group.
        // If >1 distinct feeders are sensed simultaneously (straddling in a closed bus group),
        // prefer the frontmost pantograph along the active travel direction.
        String targetFeeder = FeederTopologyIndex.FEEDER_NONE;
        int bestTravelOrder = Integer.MAX_VALUE;
        for (int idx : groupPantoIndices) {
            if (rawContact[idx] && !FeederTopologyIndex.FEEDER_NONE.equals(rawFeeder[idx])) {
                PantoSlot p = slot.pantoSlots.get(idx);
                int travelOrder = consist.canonicalCars().get(p.canonicalCarIdx).travelOrderIndex();
                if (travelOrder < bestTravelOrder) {
                    bestTravelOrder = travelOrder;
                    targetFeeder = rawFeeder[idx];
                }
            }
        }

        // Case 1: Group is currently in 2-stage SWITCHING_BREAK -> wait for FinishElectricSimulationEvent verification
        if (groupInBreak) {
            boolean allBreaksVerified = true;
            for (int idx : groupPantoIndices) {
                PantoSlot p = slot.pantoSlots.get(idx);
                if (p.state == PantoState.SWITCHING_BREAK) {
                    if (p.breakRequestedGen <= 0L || p.verifiedBreakGen < p.breakRequestedGen) {
                        allBreaksVerified = false;
                        break;
                    }
                }
            }
            if (allBreaksVerified && slot.tieOpenRequestedGen > 0L && slot.verifiedTieOpenGen < slot.tieOpenRequestedGen) {
                allBreaksVerified = false;
            }
            if (!allBreaksVerified) {
                return false;
            }
            // Break verified in solved graph! Now safe to Make targetFeeder ONLY on matching pantograph(s).
            if (FeederTopologyIndex.FEEDER_NONE.equals(targetFeeder)) {
                for (int idx : groupPantoIndices) {
                    PantoSlot p = slot.pantoSlots.get(idx);
                    p.state = PantoState.DISCONNECTED;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                    p.breakRequestedGen = -1L;
                }
            } else {
                for (int idx : groupPantoIndices) {
                    PantoSlot p = slot.pantoSlots.get(idx);
                    p.breakRequestedGen = -1L;
                    if (rawContact[idx] && targetFeeder.equals(rawFeeder[idx])) {
                        p.state = PantoState.CONNECTING;
                        p.activeFeederId = targetFeeder;
                        p.activeSpan = rawSpan[idx];
                        p.activeSpanT = rawT[idx];
                    } else {
                        // Any rear pantograph still straddling an old feeder stays strictly DISCONNECTED
                        p.state = PantoState.DISCONNECTED;
                        p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                        p.activeSpan = null;
                    }
                }
            }
            return true;
        }

        // Case 2: No pantograph in this group touches any catenary wire
        if (FeederTopologyIndex.FEEDER_NONE.equals(targetFeeder)) {
            boolean changed = false;
            for (int idx : groupPantoIndices) {
                PantoSlot p = slot.pantoSlots.get(idx);
                if (p.state != PantoState.DISCONNECTED) {
                    p.state = PantoState.DISCONNECTED;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                    p.breakRequestedGen = -1L;
                    changed = true;
                }
            }
            return changed;
        }

        // Case 3: Group was completely DISCONNECTED, now making initial connection to targetFeeder
        if (FeederTopologyIndex.FEEDER_NONE.equals(groupActiveFeeder)) {
            if (requireTieOpenVerificationBeforeMake) {
                // Defensive 2-stage guard: wait 1 solved tick to confirm tie breaker isolation before Making new feeder
                for (int idx : groupPantoIndices) {
                    PantoSlot p = slot.pantoSlots.get(idx);
                    p.state = PantoState.SWITCHING_BREAK;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                    p.breakRequestedGen = -1L; // populated right after slot.circuitGen++
                }
                return true;
            }
            for (int idx : groupPantoIndices) {
                PantoSlot p = slot.pantoSlots.get(idx);
                if (rawContact[idx] && targetFeeder.equals(rawFeeder[idx])) {
                    p.state = PantoState.CONNECTING;
                    p.activeFeederId = targetFeeder;
                    p.activeSpan = rawSpan[idx];
                    p.activeSpanT = rawT[idx];
                } else {
                    p.state = PantoState.DISCONNECTED;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                }
            }
            return true;
        }

        // Case 4: Feeder change on this conducting bus group -> 2-stage Break-Before-Make across entire group!
        if (!targetFeeder.equals(groupActiveFeeder)) {
            for (int idx : groupPantoIndices) {
                PantoSlot p = slot.pantoSlots.get(idx);
                p.state = PantoState.SWITCHING_BREAK;
                p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                p.activeSpan = null;
                p.breakRequestedGen = -1L; // populated right after slot.circuitGen++
            }
            CreateBulletTrain.LOGGER.debug(
                    "[Phase1A] Consist {} group initiated 2-stage BBM SWITCHING_BREAK ({} -> {})",
                    slot.consistId.toString().substring(0, 8),
                    groupActiveFeeder,
                    targetFeeder
            );
            return true;
        }

        // Case 5: Same feeder (MBB across consecutive spans of the same feeder)
        boolean changed = false;
        for (int idx : groupPantoIndices) {
            PantoSlot p = slot.pantoSlots.get(idx);
            if (rawContact[idx] && targetFeeder.equals(rawFeeder[idx])) {
                if (p.state == PantoState.DISCONNECTED) {
                    // Secondary pantograph finished crossing air section into matching feeder -> safe to connect!
                    p.state = PantoState.CONNECTING;
                    p.activeFeederId = targetFeeder;
                    p.activeSpan = rawSpan[idx];
                    p.activeSpanT = rawT[idx];
                    changed = true;
                } else {
                    p.activeSpan = rawSpan[idx];
                    p.activeSpanT = rawT[idx];
                }
            } else {
                // This pantograph lost contact or sits on a non-matching feeder -> isolate it immediately
                if (p.state != PantoState.DISCONNECTED) {
                    p.state = PantoState.DISCONNECTED;
                    p.activeFeederId = FeederTopologyIndex.FEEDER_NONE;
                    p.activeSpan = null;
                    changed = true;
                }
            }
        }
        return changed;
    }

    private boolean ensureConsistCircuitTopology(TrainCircuitSlot slot, TrainConsistSnapshot consist) {
        String fp = consist.topologyFingerprint();
        int carCount = consist.carCount();
        List<Integer> pantoCarIndices = consist.pantographCanonicalIndices();
        int tieIdx = consist.busTieCouplerIndex();

        boolean matches = fp.equals(slot.topologyFingerprint)
                && slot.carNodes.length == carCount
                && slot.pantoSlots.size() == pantoCarIndices.size()
                && slot.busTieCouplerIndex == tieIdx;
        if (matches) {
            for (int i = 0; i < pantoCarIndices.size(); i++) {
                PantoSlot ps = slot.pantoSlots.get(i);
                TrainConsistSnapshot.CarSnapshot car = consist.canonicalCars().get(pantoCarIndices.get(i));
                if (ps.canonicalCarIdx != pantoCarIndices.get(i) || !ps.carTrainId.equals(car.trainId())) {
                    matches = false;
                    break;
                }
            }
        }
        if (matches) {
            return false;
        }

        // Clean up any existing cuts before re-allocating bus nodes / pantograph slots
        for (PantoSlot oldPanto : slot.pantoSlots) {
            tapStrategy.cleanup(oldPanto.tapState);
        }

        CarBusNodes[] newCarNodes = new CarBusNodes[carCount];
        for (int i = 0; i < carCount; i++) {
            int baseId = nextNodeId.getAndAdd(2);
            newCarNodes[i] = new CarBusNodes(
                    new AttachedNode(baseId, OWNER_GND),
                    new AttachedNode(baseId + 1, OWNER_BUS)
            );
        }

        HvBusCoupler[] newCouplers = new HvBusCoupler[Math.max(0, carCount - 1)];
        boolean defaultClosed = slot.breakerMode != HvBusCoupler.BreakerMode.OPEN;
        for (int k = 0; k < newCouplers.length; k++) {
            UUID subA = consist.canonicalCars().get(k).subLevelId();
            UUID subB = consist.canonicalCars().get(k + 1).subLevelId();
            newCouplers[k] = new HvBusCoupler(
                    k,
                    subA,
                    subB,
                    k == tieIdx,
                    defaultClosed,
                    consist.controlLinkIntact()
            );
        }

        List<PantoSlot> newPantos = new ArrayList<>(pantoCarIndices.size());
        for (int cIdx : pantoCarIndices) {
            UUID carTrainId = consist.canonicalCars().get(cIdx).trainId();
            newPantos.add(new PantoSlot(cIdx, carTrainId));
        }

        boolean wasInitialized = slot.topologyFingerprint != null;
        slot.topologyFingerprint = fp;
        slot.carNodes = newCarNodes;
        slot.couplers = newCouplers;
        slot.pantoSlots = newPantos;
        slot.busTieCouplerIndex = tieIdx;
        slot.tieBreakerClosed = defaultClosed;
        slot.tieOpenRequestedGen = -1L;
        slot.verifiedTieOpenGen = -1L;
        return wasInitialized;
    }

    private static boolean hasCrossUnitFeederConflict(Set<String> unit0Feeders, Set<String> unit1Feeders) {
        if (unit0Feeders.isEmpty() || unit1Feeders.isEmpty()) {
            return false;
        }
        if (unit0Feeders.size() > 1 || unit1Feeders.size() > 1) {
            return true;
        }
        String f0 = unit0Feeders.iterator().next();
        String f1 = unit1Feeders.iterator().next();
        return !f0.equals(f1);
    }

    private static boolean allPantosInState(List<PantoSlot> pantos, PantoState target) {
        for (PantoSlot p : pantos) {
            if (p.state != target) {
                return false;
            }
        }
        return !pantos.isEmpty();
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
        PantoSnapshot p1 = new PantoSnapshot(
                0,
                step15.feederId(),
                step15.pantoState(),
                step15.pantoConnected(),
                step15.activeSpan(),
                step15.activeSpanT(),
                step15.connectingTicks()
        );
        ConsistStep15Observation wrapped = new ConsistStep15Observation(
                step15.circuitGen(),
                getBreakerMode(trainId),
                true,
                true,
                List.of(p1),
                step15.pantoConnected() ? 1 : 0,
                step15.pantoConnected(),
                step15.pantoState() == PantoState.SWITCHING_BREAK,
                step15.pantoState() == PantoState.CONNECTING,
                step15.connectingTicks(),
                step15.bridgingDetected(),
                step15.forceDisconnectActive(),
                step15.delayFaultActive(),
                step15.invalidatedThisTick(),
                step15.wasEnergizedRecently(),
                step15
        );
        return phase4aConsumeConsistNonBlocking(trainId, wrapped, obsTick);
    }

    @Override
    public Phase4aEvaluation phase4aConsumeConsistNonBlocking(
            UUID consistId,
            ConsistStep15Observation step15,
            long obsTick
    ) {
        TrainCircuitSlot slot = getOrCreateSlot(consistId);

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
                    0.0,
                    0,
                    latestDimSolveMs
            );
        }

        int ageTicks = (int) Math.max(0L, obsTick - snap.solvedTick());
        boolean genMatch = snap.circuitGen() == step15.circuitGen();
        boolean ttlExpired = ageTicks > Phase0bConfig.maxResultAgeTicks();
        boolean bridging = step15.bridgingDetected() || snap.bridgingDetected();
        double wireVoltageV = snap.wireVoltageMagV();
        boolean underVoltage = wireVoltageV < Phase0bConfig.minOperatingVoltageV();

        boolean stateAllowsPower = step15.anyPantoConnected()
                && step15.breakerMode() != HvBusCoupler.BreakerMode.OPEN;

        boolean valid = stateAllowsPower
                && snap.connectedInCircuit()
                && genMatch
                && !ttlExpired
                && !bridging
                && !underVoltage
                && snap.hvEnergizedUnits() > 0;

        if (valid) {
            for (PantoSlot p : slot.pantoSlots) {
                if (p.state == PantoState.CONNECTING) {
                    p.state = PantoState.ENERGIZED;
                }
            }
            slot.everEnergized = true;
            slot.lastEnergizedTick = obsTick;
        }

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
                safeToReportLive ? snap.maxPantoCurrentA() : 0.0,
                safeToReportLive ? snap.drawnPowerW() : 0.0,
                safeToReportLive ? snap.regenInjectedW() : 0.0,
                safeToReportLive ? snap.regenAcceptedW() : 0.0,
                safeToReportLive ? snap.hvEnergizedUnits() : 0,
                snap.ceeSolveMs() > 0.0 ? snap.ceeSolveMs() : latestDimSolveMs,
                valid ? snap.carUnitEnergized() : List.of(),
                valid ? snap.activeEnergizedMotors() : 0,
                snap.injectedVirtualNodes()
        );
    }

    // -------------------------------------------------------------------------
    // Phase 4B: Non-Blocking Enqueue (Single-Car & Multi-Car Consist)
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
        boolean isBreak = step15.pantoState() == PantoState.SWITCHING_BREAK;
        PantoIntent p0 = new PantoIntent(
                0,
                0,
                trainId,
                connect,
                isBreak,
                step15.feederId(),
                connect ? step15.activeSpan() : null,
                step15.activeSpanT()
        );
        enqueueCompiledIntent(
                slot,
                level.dimension(),
                step15.circuitGen(),
                obsTick,
                1,
                -1,
                new boolean[]{true},
                new boolean[]{false},
                new int[]{1},
                new boolean[0],
                true,
                isBreak,
                List.of(p0),
                connect,
                targetLoadResistanceOhm,
                regenInjectedW,
                regenReferenceVoltageSignedV,
                forceTopologyRecreate
        );
    }

    @Override
    public void phase4bEnqueueConsistIntent(
            ServerLevel level,
            TrainConsistSnapshot consist,
            ConsistStep15Observation step15,
            double targetConsistLoadResistanceOhm,
            double regenInjectedW,
            double regenReferenceVoltageSignedV,
            boolean forceTopologyRecreate,
            long obsTick
    ) {
        TrainCircuitSlot slot = getOrCreateSlot(consist.consistId());
        slot.dimension = level.dimension();

        int carCount = consist.carCount();
        boolean[] carRailed = new boolean[carCount];
        boolean[] carOnSlabTrack = new boolean[carCount];
        int[] carMotorCounts = new int[carCount];
        for (int i = 0; i < carCount; i++) {
            TrainConsistSnapshot.CarSnapshot carSnap = consist.canonicalCars().get(i);
            carRailed[i] = carSnap.railed();
            carMotorCounts[i] = carSnap.motorCount();
            boolean slab = false;
            if (carSnap.train().car() != null && carSnap.train().car().carriage() != null) {
                slab = ModTrackMaterials.isHighSpeedSlab(carSnap.train().car().carriage().trackMaterial());
            }
            carOnSlabTrack[i] = slab;
        }
        boolean[] couplerClosed = new boolean[slot.couplers.length];
        for (int k = 0; k < slot.couplers.length; k++) {
            couplerClosed[k] = slot.couplers[k].isHvBreakerClosed();
        }

        List<PantoIntent> pantoIntents = new ArrayList<>(step15.pantographs().size());
        for (int i = 0; i < step15.pantographs().size(); i++) {
            PantoSnapshot ps = step15.pantographs().get(i);
            UUID carTrainId = consist.canonicalCars().get(ps.canonicalCarIndex()).trainId();
            boolean connect = ps.connected() && ps.activeSpan() != null;
            pantoIntents.add(new PantoIntent(
                    i,
                    ps.canonicalCarIndex(),
                    carTrainId,
                    connect,
                    ps.state() == PantoState.SWITCHING_BREAK,
                    ps.feederId(),
                    connect ? ps.activeSpan() : null,
                    ps.activeSpanT()
            ));
        }

        enqueueCompiledIntent(
                slot,
                level.dimension(),
                step15.circuitGen(),
                obsTick,
                carCount,
                slot.busTieCouplerIndex,
                carRailed,
                carOnSlabTrack,
                carMotorCounts,
                couplerClosed,
                step15.tieBreakerClosed(),
                step15.anySwitchingBreak(),
                Collections.unmodifiableList(pantoIntents),
                step15.anyPantoConnected(),
                targetConsistLoadResistanceOhm,
                regenInjectedW,
                regenReferenceVoltageSignedV,
                forceTopologyRecreate
        );
    }

    private static void enqueueCompiledIntent(
            TrainCircuitSlot slot,
            ResourceKey<Level> dimension,
            long circuitGen,
            long obsTick,
            int carCount,
            int busTieCouplerIndex,
            boolean[] carRailed,
            boolean[] carOnSlabTrack,
            int[] carMotorCounts,
            boolean[] couplerClosed,
            boolean tieBreakerClosed,
            boolean anyBreakStage,
            List<PantoIntent> pantoIntents,
            boolean anyConnected,
            double targetLoadResistanceOhm,
            double regenInjectedW,
            double regenReferenceVoltageSignedV,
            boolean forceTopologyRecreate
    ) {
        double safeLoadR = Mth.clamp(
                Double.isFinite(targetLoadResistanceOhm) ? targetLoadResistanceOhm : Phase0bConfig.idleAuxResistanceOhm(),
                Phase0bConfig.minLoadResistanceOhm(),
                Phase0bConfig.idleAuxResistanceOhm()
        );

        double effectiveRegenW = anyConnected ? Math.max(0.0, regenInjectedW) : 0.0;
        double rSrc = Math.max(1.0, Phase0bConfig.regenSourceResistanceOhm());
        double regenCurrentA = 0.0;

        if (effectiveRegenW > 0.0) {
            double refMagV = Math.abs(regenReferenceVoltageSignedV);
            if (refMagV < Phase0bConfig.minOperatingVoltageV()) {
                refMagV = Phase0bConfig.nominalBusVoltageV();
            }
            // Hardware voltage-clamped Norton source: guarantees open-circuit Norton voltage
            // (|I_n| * rSrcEff) NEVER exceeds vClampCap (< 20,000 V catenary limit) even on unloaded high-Z feeders.
            double vClampCap = Math.min(
                    Phase0bConfig.maxOperatingVoltageV() - 250.0,
                    Phase2Config.regenFadeCutoffVoltageV()
            );
            if (refMagV >= vClampCap) {
                effectiveRegenW = 0.0;
                regenCurrentA = 0.0;
            } else {
                double polaritySign = regenReferenceVoltageSignedV < -1.0 ? -1.0 : 1.0;
                double rawI = effectiveRegenW / Math.max(1.0, refMagV);
                double rSrcEff = Math.min(rSrc, Math.max(20.0, (vClampCap - refMagV) / Math.max(rawI, 1.0e-3)));
                double compensatedI = rawI + (refMagV / rSrcEff);
                double maxVocCurrent = vClampCap / rSrcEff;
                double clampedMagI = Math.min(Math.min(Phase0bConfig.regenMaxCurrentA(), maxVocCurrent), compensatedI);
                rSrc = rSrcEff;
                regenCurrentA = polaritySign * clampedMagI;
            }
        }

        slot.pendingIntent.set(new CircuitIntent(
                dimension,
                circuitGen,
                obsTick,
                carCount,
                busTieCouplerIndex,
                carRailed,
                carOnSlabTrack,
                carMotorCounts,
                couplerClosed,
                tieBreakerClosed,
                anyBreakStage,
                pantoIntents,
                safeLoadR,
                effectiveRegenW,
                regenCurrentA,
                rSrc,
                forceTopologyRecreate
        ));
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
            if (intent.carCount() != slot.carNodes.length || intent.pantoIntents().size() != slot.pantoSlots.size()) {
                // Topology changed concurrently before Phase 4B re-enqueued; safely disconnect all taps
                for (PantoSlot p : slot.pantoSlots) {
                    strategy.disconnect(p.tapState, sd);
                }
                continue;
            }

            int carCount = intent.carCount();
            boolean[] couplerClosed = intent.couplerClosed();

            // 1. Identify which connected bus components actually have >= 1 requested pantograph connection.
            //    Unenergized components (DISCONNECTED / SWITCHING_BREAK / OPEN) are NOT injected so their
            //    busNodes remain cleanly absent from CircuitBuilder (required by verifyDisconnected & zero MNA overhead).
            int[] compId = computeBusComponents(carCount, couplerClosed);
            Set<Integer> activeComps = new HashSet<>();
            for (PantoIntent pi : intent.pantoIntents()) {
                if (pi.connect() && pi.span() != null) {
                    activeComps.add(compId[pi.canonicalCarIdx()]);
                }
            }

            // 1.5 Pre-connect per-component cross-feeder bridging guard (B-14):
            //     CircuitBuilder has no edge-removal API, so ENDPOINT_TAP & SPAN_CUT MUST verify that no
            //     conducting HV bus component will bridge >= 2 feeders BEFORE adding ANY edge to builder.
            if (detectPreConnectIntentBridging(sd, feederIndex, intent.pantoIntents(), compId)) {
                List<PantoInjection> abortedInjections = new ArrayList<>(intent.pantoIntents().size());
                String firstFeeder = FeederTopologyIndex.FEEDER_NONE;
                for (PantoIntent pi : intent.pantoIntents()) {
                    PantoSlot ps = slot.pantoSlots.get(pi.pantoIndex());
                    strategy.disconnect(ps.tapState, sd);
                    if (FeederTopologyIndex.FEEDER_NONE.equals(firstFeeder)
                            && !FeederTopologyIndex.FEEDER_NONE.equals(pi.feederId())) {
                        firstFeeder = pi.feederId();
                    }
                    abortedInjections.add(new PantoInjection(
                            pi.pantoIndex(), pi.canonicalCarIdx(), false, pi.isBreakStage(), FeederTopologyIndex.FEEDER_NONE
                    ));
                }
                slot.lastBridgingDetected = true;
                CreateBulletTrain.LOGGER.error(
                        "[Phase1A] EMERGENCY (pre-connect): Cross-feeder bridging blocked on HV bus group for consist {} (gen={}) — zero edges injected!",
                        slot.consistId.toString().substring(0, 8),
                        intent.circuitGen()
                );
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        carCount,
                        intent.busTieCouplerIndex(),
                        intent.tieBreakerClosed(),
                        false,
                        false,
                        Collections.unmodifiableList(abortedInjections),
                        couplerClosed,
                        intent.carMotorCounts(),
                        0,
                        firstFeeder,
                        true,
                        0.0
                );
                continue;
            }

            // 2. Connect / disconnect each pantograph tap independently
            List<PantoInjection> pantoInjections = new ArrayList<>(intent.pantoIntents().size());
            Set<Integer> actuallyTappedComps = new HashSet<>();
            String primaryFeeder = FeederTopologyIndex.FEEDER_NONE;
            boolean anyConnected = false;

            for (PantoIntent pi : intent.pantoIntents()) {
                PantoSlot ps = slot.pantoSlots.get(pi.pantoIndex());
                if (!pi.connect() || pi.span() == null) {
                    strategy.disconnect(ps.tapState, sd);
                    pantoInjections.add(new PantoInjection(pi.pantoIndex(), pi.canonicalCarIdx(), false, pi.isBreakStage(), FeederTopologyIndex.FEEDER_NONE));
                    continue;
                }
                AttachedNode carBus = slot.carNodes[pi.canonicalCarIdx()].busNode();
                boolean tapped = strategy.connect(
                        pi.carTrainId(),
                        ps.tapState,
                        builder,
                        sd,
                        pi.span(),
                        pi.spanT(),
                        carBus,
                        Phase0bConfig.pantoContactResistanceOhm(),
                        intent.forceTopologyRecreate()
                );
                if (tapped) {
                    anyConnected = true;
                    actuallyTappedComps.add(compId[pi.canonicalCarIdx()]);
                    if (FeederTopologyIndex.FEEDER_NONE.equals(primaryFeeder)) {
                        primaryFeeder = pi.feederId();
                    }
                    pantoInjections.add(new PantoInjection(pi.pantoIndex(), pi.canonicalCarIdx(), true, false, pi.feederId()));
                } else {
                    pantoInjections.add(new PantoInjection(pi.pantoIndex(), pi.canonicalCarIdx(), false, pi.isBreakStage(), FeederTopologyIndex.FEEDER_NONE));
                }
            }

            if (!anyConnected) {
                slot.lastBridgingDetected = false;
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        carCount,
                        intent.busTieCouplerIndex(),
                        intent.tieBreakerClosed(),
                        false,
                        intent.anyBreakStage(),
                        Collections.unmodifiableList(pantoInjections),
                        couplerClosed,
                        intent.carMotorCounts(),
                        0,
                        FeederTopologyIndex.FEEDER_NONE,
                        false,
                        0.0
                );
                continue;
            }

            // 3. Connect closed inter-car HV bus couplers (0.02 Ohm) inside active components ONLY
            double rCoupler = Phase1Config.hvBusCouplerResistanceOhm();
            for (int k = 0; k < couplerClosed.length; k++) {
                if (couplerClosed[k] && actuallyTappedComps.contains(compId[k])) {
                    builder.connect(
                            slot.carNodes[k].busNode(),
                            slot.carNodes[k + 1].busNode(),
                            ElectricalProperties.resistor(rCoupler)
                    );
                }
            }

            // 4. Defense-in-depth BFS bridging check over EVERY conducting bus component!
            boolean bridging = detectConsistBusGroupBridging(
                    builder, sd, feederIndex, slot.carNodes, intent.pantoIntents(), compId, actuallyTappedComps
            );
            if (bridging) {
                // Emergency abort: remove ALL pantograph taps immediately so cross-feeder bridge NEVER enters solver
                for (PantoSlot ps : slot.pantoSlots) {
                    strategy.disconnect(ps.tapState, sd);
                }
                slot.lastBridgingDetected = true;
                CreateBulletTrain.LOGGER.error(
                        "[Phase1A] EMERGENCY: Cross-feeder bridging detected on HV bus group for consist {} (gen={}) — disconnected all pantographs!",
                        slot.consistId.toString().substring(0, 8),
                        intent.circuitGen()
                );
                slot.activeInjection = new ActiveInjection(
                        intent.circuitGen(),
                        intent.enqueuedTick(),
                        currentTick,
                        carCount,
                        intent.busTieCouplerIndex(),
                        intent.tieBreakerClosed(),
                        false,
                        false,
                        Collections.unmodifiableList(pantoInjections),
                        couplerClosed,
                        intent.carMotorCounts(),
                        0,
                        primaryFeeder,
                        true,
                        0.0
                );
                continue;
            }
            slot.lastBridgingDetected = false;

            // 5. Ground every railed car in an active component + distribute traction load / regen source
            //    proportionally across M-cars (traction_motor >= 1) in energized components ONLY (Stage 3A §1.2).
            int energizedCarCount = 0;
            int energizedMotorTotal = 0;
            int[] motorCounts = intent.carMotorCounts();
            for (int i = 0; i < carCount; i++) {
                if (actuallyTappedComps.contains(compId[i])) {
                    energizedCarCount++;
                    if (motorCounts != null && i < motorCounts.length && motorCounts[i] > 0) {
                        energizedMotorTotal += motorCounts[i];
                    }
                }
            }
            int injectedVirtualNodes = energizedCarCount * 2;
            energizedCarCount = Math.max(1, energizedCarCount);

            // Grounding conductance in Siemens (1.0 / R_ground):
            //   1-car train on standard track -> Phase 0B default (0.1 Ohm = 10 S) for 100% backward compatibility
            //   High-Speed Slab Track -> Spec v1.2 §4.1 slab ground (0.05 Ohm = 20.0 S per car)
            //   Multi-car EMU on standard track -> Spec v1.2 §4.1 standard track ground (0.85 Ohm = 1.176 S per car)
            double slabGroundSiemens = 1.0 / Math.max(0.005, Phase1Config.slabTrackGroundResistanceOhm());
            double stdGroundSiemens = (carCount == 1)
                    ? Phase0bConfig.groundConductanceSiemens()
                    : (1.0 / Math.max(0.005, Phase1Config.standardTrackGroundResistanceOhm()));

            boolean useRegen = energizedMotorTotal > 0
                    && intent.regenInjectedW() > 0.0
                    && Math.abs(intent.regenCurrentA()) > 1.0e-6;
            double idleAuxR = Phase0bConfig.idleAuxResistanceOhm();

            for (int i = 0; i < carCount; i++) {
                if (!actuallyTappedComps.contains(compId[i])) {
                    continue;
                }
                CarBusNodes cn = slot.carNodes[i];
                if (i < intent.carRailed().length && intent.carRailed()[i]) {
                    boolean onSlab = i < intent.carOnSlabTrack().length && intent.carOnSlabTrack()[i];
                    builder.ground(cn.groundNode(), onSlab ? slabGroundSiemens : stdGroundSiemens);
                } else {
                    // Fallback weak reference if a single car momentarily reports unrailed while energized
                    builder.ground(cn.groundNode(), 1.0e-3);
                }

                int carMotors = (motorCounts != null && i < motorCounts.length) ? motorCounts[i] : 0;
                if (energizedMotorTotal > 0 && carMotors > 0) {
                    double share = (double) carMotors / (double) energizedMotorTotal;
                    if (useRegen) {
                        double rCarRegenSrc = Math.max(1.0, intent.regenSourceResistanceOhm() / share);
                        double iCarRegen = intent.regenCurrentA() * share;
                        ElectricalProperties nortonSource = new ElectricalProperties(rCarRegenSrc, 0.0, iCarRegen);
                        builder.connect(cn.groundNode(), cn.busNode(), nortonSource);
                    } else {
                        double rCarLoad = Math.max(
                                Phase0bConfig.minLoadResistanceOhm(),
                                intent.loadResistanceOhm() / share
                        );
                        builder.connect(cn.groundNode(), cn.busNode(), ElectricalProperties.resistor(rCarLoad));
                    }
                } else {
                    // Trailer car (or pure-T energized unit): bus continuity + rail return + high-Z bleed only (0 traction/regen)
                    builder.connect(cn.groundNode(), cn.busNode(), ElectricalProperties.resistor(idleAuxR * energizedCarCount));
                }
            }

            slot.activeInjection = new ActiveInjection(
                    intent.circuitGen(),
                    intent.enqueuedTick(),
                    currentTick,
                    carCount,
                    intent.busTieCouplerIndex(),
                    intent.tieBreakerClosed(),
                    true,
                    intent.anyBreakStage(),
                    Collections.unmodifiableList(pantoInjections),
                    couplerClosed,
                    motorCounts,
                    injectedVirtualNodes,
                    primaryFeeder,
                    false,
                    useRegen ? intent.regenInjectedW() : 0.0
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
            ActiveInjection inj = slot.activeInjection;
            if (inj == null) {
                continue;
            }
            long tickDelta = currentTick - inj.injectedTick();
            if (tickDelta < 0L || tickDelta > 1L) {
                continue;
            }
            slot.activeInjection = null;

            if (inj.carCount() != slot.carNodes.length || inj.pantoInjections().size() != slot.pantoSlots.size()) {
                continue;
            }

            // 1. Verify tie-breaker isolation if requested OPEN
            int tieIdx = inj.busTieCouplerIndex();
            if (!inj.tieBreakerClosed() && tieIdx >= 0 && tieIdx + 1 < slot.carNodes.length) {
                boolean tieStillLinked = areBusNodesAdjacent(
                        results.circuitBuilder,
                        slot.carNodes[tieIdx].busNode(),
                        slot.carNodes[tieIdx + 1].busNode()
                );
                if (!tieStillLinked && slot.tieOpenRequestedGen > 0L && inj.circuitGen() >= slot.tieOpenRequestedGen) {
                    slot.verifiedTieOpenGen = inj.circuitGen();
                }
            }

            // 2. Verify 2-stage BBM Break deletion reflection for every pantograph in SWITCHING_BREAK
            for (PantoInjection pi : inj.pantoInjections()) {
                if (pi.isBreakStage()) {
                    PantoSlot ps = slot.pantoSlots.get(pi.pantoIndex());
                    AttachedNode carBus = slot.carNodes[pi.canonicalCarIdx()].busNode();
                    boolean disconnectedCleanly = strategy.verifyDisconnected(ps.tapState, results, event.sd, carBus);
                    if (disconnectedCleanly) {
                        ps.verifiedBreakGen = inj.circuitGen();
                    }
                }
            }

            // 3. Extract worst-case wire voltage, aggregate & max per-pantograph current, power, and energized unit count
            double minMagVoltageV = Double.POSITIVE_INFINITY;
            double worstSignedVoltageV = 0.0;
            double totalDrawnCurrentA = 0.0;
            double maxPantoCurrentA = 0.0;
            double totalDrawnPowerW = 0.0;
            double totalRegenAcceptedW = 0.0;
            boolean bridging = inj.bridgingDetectedAtInject();

            boolean unit0Energized = false;
            boolean unit1Energized = false;
            double minOpV = Phase0bConfig.minOperatingVoltageV();
            int[] compId = computeBusComponents(inj.carCount(), inj.couplerClosed());
            Set<Integer> energizedComps = new HashSet<>();

            if (inj.anyConnected() && !bridging) {
                for (PantoInjection pi : inj.pantoInjections()) {
                    if (!pi.connected()) {
                        continue;
                    }
                    PantoSlot ps = slot.pantoSlots.get(pi.pantoIndex());
                    CarBusNodes cn = slot.carNodes[pi.canonicalCarIdx()];
                    double rawV = results.getVoltageAt(cn.busNode(), cn.groundNode());
                    double signedV = Double.isFinite(rawV) ? rawV : 0.0;
                    double magV = Math.abs(signedV);
                    if (magV < minMagVoltageV) {
                        minMagVoltageV = magV;
                        worstSignedVoltageV = signedV;
                    }

                    double iPantoIntoTrain = strategy.readPantographCurrentIntoTrain(ps.tapState, results);
                    double iMag = Math.abs(iPantoIntoTrain);
                    if (iMag > maxPantoCurrentA) {
                        maxPantoCurrentA = iMag;
                    }

                    double netPowerW = signedV * iPantoIntoTrain;
                    if (netPowerW >= 0.0) {
                        totalDrawnPowerW += netPowerW;
                        totalDrawnCurrentA += iMag;
                    } else {
                        totalRegenAcceptedW += (-netPowerW);
                    }

                    if (magV >= minOpV) {
                        energizedComps.add(compId[pi.canonicalCarIdx()]);
                        if (tieIdx >= 0 && pi.canonicalCarIdx() > tieIdx) {
                            unit1Energized = true;
                        } else {
                            unit0Energized = true;
                        }
                    }
                }
            }

            if (!Double.isFinite(minMagVoltageV)) {
                worstSignedVoltageV = 0.0;
            }

            List<Boolean> carUnitEnergized = new ArrayList<>(inj.carCount());
            int activeEnergizedMotors = 0;
            int[] injMotors = inj.carMotorCounts();
            for (int i = 0; i < inj.carCount(); i++) {
                boolean carEn = !bridging && energizedComps.contains(compId[i]);
                carUnitEnergized.add(carEn);
                if (carEn && injMotors != null && i < injMotors.length && injMotors[i] > 0) {
                    activeEnergizedMotors += injMotors[i];
                }
            }

            int hvEnergizedUnits;
            if (!inj.anyConnected() || bridging || (!unit0Energized && !unit1Energized)) {
                hvEnergizedUnits = 0;
            } else if (tieIdx < 0) {
                hvEnergizedUnits = 1;
            } else if (inj.tieBreakerClosed()) {
                // Closed tie breaker energizes both 3-car units from any energized pantograph
                hvEnergizedUnits = 2;
            } else {
                hvEnergizedUnits = (unit0Energized ? 1 : 0) + (unit1Energized ? 1 : 0);
            }

            int latencyTicks = (int) Math.max(0L, currentTick - inj.enqueuedTick());
            SolvedCircuitSnapshot snap = new SolvedCircuitSnapshot(
                    inj.circuitGen(),
                    inj.enqueuedTick(),
                    currentTick,
                    latencyTicks,
                    inj.primaryFeederId(),
                    inj.anyConnected(),
                    bridging,
                    worstSignedVoltageV,
                    totalDrawnCurrentA,
                    maxPantoCurrentA,
                    totalDrawnPowerW,
                    inj.regenInjectedW(),
                    totalRegenAcceptedW,
                    hvEnergizedUnits,
                    ceeSolveMs,
                    Collections.unmodifiableList(carUnitEnergized),
                    activeEnergizedMotors,
                    inj.injectedVirtualNodes()
            );

            publishWithOptionalDelay(slot, snap, currentTick);
        }
    }

    private static int[] computeBusComponents(int carCount, boolean[] couplerClosed) {
        int[] comp = new int[carCount];
        int currentComp = 0;
        for (int i = 0; i < carCount; i++) {
            comp[i] = currentComp;
            if (i < couplerClosed.length && !couplerClosed[i]) {
                currentComp++;
            }
        }
        return comp;
    }

    /**
     * Pre-connect cross-feeder bridging check over conducting HV bus components (B-14).
     * Runs BEFORE any {@code strategy.connect} / {@code builder.connect} call so no short-circuit
     * edges can ever be inserted into {@link CircuitBuilder} (which has no edge-removal API).
     */
    private static boolean detectPreConnectIntentBridging(
            InfrastructureSavedData sd,
            FeederTopologyIndex feederIndex,
            List<PantoIntent> pantoIntents,
            int[] compId
    ) {
        Map<Integer, Set<String>> feedersByComp = new HashMap<>();
        for (PantoIntent pi : pantoIntents) {
            if (!pi.connect() || pi.span() == null) {
                continue;
            }
            int c = compId[pi.canonicalCarIdx()];
            Set<String> set = feedersByComp.computeIfAbsent(c, k -> new HashSet<>());
            if (pi.feederId() != null && !FeederTopologyIndex.FEEDER_NONE.equals(pi.feederId())) {
                set.add(pi.feederId());
            }
            String spanFeeder = feederIndex.resolveFeederId(sd, pi.span());
            if (!FeederTopologyIndex.FEEDER_NONE.equals(spanFeeder)) {
                set.add(spanFeeder);
            }
            String f1 = feederIndex.resolveFeederId(sd, pi.span().node1());
            if (!FeederTopologyIndex.FEEDER_NONE.equals(f1)) {
                set.add(f1);
            }
            String f2 = feederIndex.resolveFeederId(sd, pi.span().node2());
            if (!FeederTopologyIndex.FEEDER_NONE.equals(f2)) {
                set.add(f2);
            }
            if (set.size() > 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * Defense-in-depth BFS over every energized conducting HV bus component in {@link CircuitBuilder}.
     * Traverses virtual bus nodes ({@code bt_virtual_bus}) and catenary cut nodes (strictly NEVER crossing
     * {@code bt_virtual_gnd}) to assert that EVERY conducting component touches at most 1 external feeder ID.
     */
    private static boolean detectConsistBusGroupBridging(
            CircuitBuilder builder,
            InfrastructureSavedData sd,
            FeederTopologyIndex feederIndex,
            CarBusNodes[] carNodes,
            List<PantoIntent> pantoIntents,
            int[] compId,
            Set<Integer> activeComps
    ) {
        Map<Integer, Set<String>> feedersByComp = new HashMap<>();

        // 1. Seed directly from connected pantograph spans
        for (PantoIntent pi : pantoIntents) {
            if (!pi.connect() || pi.span() == null) {
                continue;
            }
            int c = compId[pi.canonicalCarIdx()];
            String f = feederIndex.resolveFeederId(sd, pi.span());
            if (!FeederTopologyIndex.FEEDER_NONE.equals(f)) {
                feedersByComp.computeIfAbsent(c, k -> new HashSet<>()).add(f);
            }
        }

        // 2. Graph BFS starting from each car's busNode across virtual bus edges and cut nodes
        List<WrappedIndexedNode> all = builder.allNodes();
        for (int comp : activeComps) {
            Set<String> compFeeders = feedersByComp.computeIfAbsent(comp, k -> new HashSet<>());
            Set<Object> visited = new HashSet<>();
            ArrayDeque<WrappedIndexedNode> queue = new ArrayDeque<>();

            for (int i = 0; i < carNodes.length; i++) {
                if (compId[i] != comp) {
                    continue;
                }
                WrappedIndexedNode start = builder.getNode(carNodes[i].busNode());
                if (start != null && visited.add(start.node)) {
                    queue.addLast(start);
                }
            }

            while (!queue.isEmpty()) {
                WrappedIndexedNode cur = queue.removeFirst();
                if (cur.adjacency == null) {
                    continue;
                }
                for (Int2ObjectMap.Entry<ElectricalProperties> edge : cur.adjacency.int2ObjectEntrySet()) {
                    int nbrOrd = edge.getIntKey();
                    if (nbrOrd < 0 || nbrOrd >= all.size()) {
                        continue;
                    }
                    WrappedIndexedNode nbr = all.get(nbrOrd);
                    if (nbr == null || nbr.node == null) {
                        continue;
                    }
                    if (nbr.node instanceof InWorldNode iwn) {
                        String f = feederIndex.resolveFeederId(sd, iwn);
                        if (!FeederTopologyIndex.FEEDER_NONE.equals(f)) {
                            compFeeders.add(f);
                        }
                    } else if (nbr.node instanceof AttachedNode an) {
                        // NEVER traverse through grounding bogey nodes!
                        if (OWNER_GND.equals(an.ownerID)) {
                            continue;
                        }
                        if (visited.add(an)) {
                            queue.addLast(nbr);
                        }
                    }
                }
            }

            if (compFeeders.size() > 1) {
                return true;
            }
        }
        return false;
    }

    private static boolean areBusNodesAdjacent(
            @Nullable CircuitBuilder builder,
            AttachedNode a,
            AttachedNode b
    ) {
        if (builder == null) {
            return false;
        }
        WrappedIndexedNode wa = builder.getNode(a);
        if (wa == null || wa.adjacency == null) {
            return false;
        }
        List<WrappedIndexedNode> all = builder.allNodes();
        for (Int2ObjectMap.Entry<ElectricalProperties> edge : wa.adjacency.int2ObjectEntrySet()) {
            int ord = edge.getIntKey();
            if (ord >= 0 && ord < all.size()) {
                WrappedIndexedNode nbr = all.get(ord);
                if (nbr != null && b.equals(nbr.node)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void publishWithOptionalDelay(
            TrainCircuitSlot slot,
            SolvedCircuitSnapshot liveSnapshot,
            long currentTick
    ) {
        if (slot.delayRemainingTicks > 0) {
            slot.delayQueue.addLast(new DelayedSnapshot(currentTick + slot.delayHoldTicks, liveSnapshot));
            slot.delayRemainingTicks--;
            while (!slot.delayQueue.isEmpty() && slot.delayQueue.peekFirst().releaseTick() <= currentTick) {
                DelayedSnapshot due = slot.delayQueue.removeFirst();
                slot.publishedSnapshot.set(withEffectiveLatency(due.snapshot(), currentTick));
            }
            return;
        }

        if (!slot.delayQueue.isEmpty()) {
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
                base.maxPantoCurrentA(),
                base.drawnPowerW(),
                base.regenInjectedW(),
                base.regenAcceptedW(),
                base.hvEnergizedUnits(),
                base.ceeSolveMs(),
                base.carUnitEnergized(),
                base.activeEnergizedMotors(),
                base.injectedVirtualNodes()
        );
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

    private TrainCircuitSlot getOrCreateSlot(UUID consistId) {
        return slots.computeIfAbsent(consistId, id -> {
            int baseId = nextNodeId.getAndAdd(2);
            return new TrainCircuitSlot(
                    id,
                    new AttachedNode(baseId, OWNER_GND),
                    new AttachedNode(baseId + 1, OWNER_BUS)
            );
        });
    }

    @Override
    public void bypassNonElectrifiedConsist(ServerLevel level, UUID consistId) {
        TrainCircuitSlot slot = slots.remove(consistId);
        if (slot == null) {
            return;
        }
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        CatenaryTapStrategy strategy = this.tapStrategy;
        for (PantoSlot p : slot.pantoSlots) {
            strategy.disconnect(p.tapState, sd);
            strategy.cleanup(p.tapState);
            sweepSensor.removeTrain(p.carTrainId);
        }
        sweepSensor.removeTrain(consistId);
    }

    @Override
    public void forceRefreshFeederTopology(ServerLevel level) {
        if (level == null || level.getServer() == null) {
            return;
        }
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        FeederTopologyIndex feederIndex = feederIndices.computeIfAbsent(level.dimension(), k -> new FeederTopologyIndex());
        long tick = level.getServer().getTickCount();
        feederIndex.refresh(sd, null, tick, true);
    }

    @Override
    public void removeTrain(UUID trainId) {
        TrainCircuitSlot slot = slots.remove(trainId);
        if (slot != null) {
            for (PantoSlot p : slot.pantoSlots) {
                tapStrategy.cleanup(p.tapState);
                sweepSensor.removeTrain(p.carTrainId);
            }
        }
        sweepSensor.removeTrain(trainId);
    }

    @Override
    public void clearAll() {
        for (TrainCircuitSlot slot : slots.values()) {
            for (PantoSlot p : slot.pantoSlots) {
                tapStrategy.cleanup(p.tapState);
            }
        }
        slots.clear();
        sweepSensor.clearAll();
        feederIndices.clear();
        lastProcessedResultsByDim.clear();
        lastCeeSolveMsByDim.clear();
        autoLowerRuntimeOverride = null;
    }
}
