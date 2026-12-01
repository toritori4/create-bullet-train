package com.example.bullettrain.control;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CatenaryTapStrategy;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.bridge.cee.FeederTopologyIndex;
import com.example.bullettrain.bridge.cee.NeoForgeCeeCircuitBridge;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.debug.Phase0aTelemetryLogger;
import com.example.bullettrain.debug.Phase0bTelemetryLogger;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.joml.Vector3d;

/**
 * Main-thread Phase 0A coordinator running strictly inside {@link LevelTickEvent.Post}.
 *
 * <p>NEVER writes forces or velocities to Sable rigid bodies; only observes state, updates
 * {@link TrackCursor}, {@link SplineChunkPreloader}, and {@link ProtectionEnvelopeController},
 * and emits versioned {@link TrainPhysicsBridge.PhysicsCommand}s with {@code targetTick = obs_tick + 1}.
 */
public final class Phase0aOrchestrator {

    public enum BenchUpdateMode {
        OFF,
        RESIST,
        TOPO;

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final SplineChunkPreloader preloader;
    private final ProtectionEnvelopeController envelopeController;
    private final Phase0aTelemetryLogger telemetryLogger;
    private final Phase0bTelemetryLogger phase0bTelemetryLogger;
    private final CeeCircuitBridge ceeBridge;
    private final TrainPhysicsBridge physicsBridge;

    private final Map<UUID, TrackCursor> cursors = new HashMap<>();
    private final Map<UUID, SplineChunkPreloader.PreloadSnapshot> lastPreloadSnapshots = new HashMap<>();
    private final Map<UUID, ProtectionEnvelopeController.EnvelopeDecision> lastDecisions = new HashMap<>();
    private final Map<UUID, CeeCircuitBridge.Step15Observation> lastStep15 = new HashMap<>();
    private final Map<UUID, CeeCircuitBridge.Phase4aEvaluation> lastPhase4a = new HashMap<>();

    // Phase 0B per-train test bench states
    private final Map<UUID, Double> benchLoadTargetsBps = new HashMap<>();
    private final Map<UUID, Double> regenInjectTargetsW = new HashMap<>();
    private final Map<UUID, Double> lastValidSignedVoltageV = new HashMap<>();
    private final Map<UUID, Double> lastTotalMass = new HashMap<>();
    private BenchUpdateMode benchUpdateMode = BenchUpdateMode.OFF;
    @Nullable
    private String manualBenchTag;
    private double lastServerTickMs;

    private boolean registered;

    public Phase0aOrchestrator() {
        this.preloader = new SplineChunkPreloader();
        this.envelopeController = new ProtectionEnvelopeController();
        this.telemetryLogger = new Phase0aTelemetryLogger();
        this.phase0bTelemetryLogger = new Phase0bTelemetryLogger();
        this.ceeBridge = new NeoForgeCeeCircuitBridge();
        this.physicsBridge = new TrainPhysicsBridge(
                this.envelopeController,
                this.telemetryLogger,
                this.phase0bTelemetryLogger
        );
    }

    public void registerEvents() {
        if (registered) {
            return;
        }
        this.physicsBridge.registerEventListeners();
        this.ceeBridge.registerEvents();
        NeoForge.EVENT_BUS.addListener(this::onLevelTickPost);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        registered = true;
    }

    public void onCommonSetup() {
        this.physicsBridge.registerCartLifecycleListener();
    }

    public SplineChunkPreloader preloader() {
        return preloader;
    }

    public ProtectionEnvelopeController envelopeController() {
        return envelopeController;
    }

    public Phase0aTelemetryLogger telemetryLogger() {
        return telemetryLogger;
    }

    public Phase0bTelemetryLogger phase0bTelemetryLogger() {
        return phase0bTelemetryLogger;
    }

    public CeeCircuitBridge ceeBridge() {
        return ceeBridge;
    }

    public TrainPhysicsBridge physicsBridge() {
        return physicsBridge;
    }

    // -------------------------------------------------------------------------
    // Main-thread observation & command emission (LevelTickEvent.Post ONLY)
    // -------------------------------------------------------------------------

    private void onLevelTickPost(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer server = level.getServer();
        long obsTick = server.getTickCount();
        long targetTick = obsTick + 1L;
        this.lastServerTickMs = readLastCompletedTickMs(server);
        preloader.syncDefaultBudgetIfUnset();

        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        Set<UUID> liveIdsInAllLevels = new HashSet<>();

        for (SableTrain train : SableTrainRegistry.all()) {
            liveIdsInAllLevels.add(train.id());
            if (train.level() != level || train.isGhost()) {
                continue;
            }
            tickSingleTrain(level, container, train, obsTick, targetTick);
        }

        // Prune state for trains that have been permanently removed from SableTrainRegistry
        if (!cursors.isEmpty()) {
            List<UUID> removed = new ArrayList<>();
            for (UUID id : cursors.keySet()) {
                if (!liveIdsInAllLevels.contains(id)) {
                    removed.add(id);
                }
            }
            for (UUID id : removed) {
                cursors.remove(id);
                lastPreloadSnapshots.remove(id);
                lastDecisions.remove(id);
                lastStep15.remove(id);
                lastPhase4a.remove(id);
                benchLoadTargetsBps.remove(id);
                regenInjectTargetsW.remove(id);
                lastValidSignedVoltageV.remove(id);
                lastTotalMass.remove(id);
                preloader.removeTrain(level, id);
                envelopeController.removeTrain(id);
                physicsBridge.removeTrain(id);
                ceeBridge.removeTrain(id);
            }
        }
    }

    private void tickSingleTrain(
            ServerLevel level,
            @Nullable ServerSubLevelContainer container,
            SableTrain train,
            long obsTick,
            long targetTick
    ) {
        UUID trainId = train.id();
        ServerSubLevel subLevel = container != null ? TrainPhysicsBridge.resolveSubLevel(container, train) : null;

        // =====================================================================
        // Step 1: Observe rigid-body speed, railed state, mass, and TrackCursor
        //         (READ-ONLY; never writes to RigidBodyHandle here)
        // =====================================================================
        double signedSpeedBps = observeSignedSpeedBps(train, subLevel);
        double speedBps = Math.abs(signedSpeedBps);
        boolean isStopped = speedBps <= Phase0aConfig.stopSpeedThresholdBps();
        boolean isRailed = !train.isDerailed() && !train.isTrackless();
        double totalTrainMass = TrainPhysicsBridge.resolveTotalTrainMass(container, subLevel);
        lastTotalMass.put(trainId, totalTrainMass);

        TrackCursor cursor = cursors.computeIfAbsent(trainId, id -> new TrackCursor());
        double rawDriverTargetBps = physicsBridge.getRawDriverTargetSpeedBps(trainId);
        boolean allowStandstillSwitch = !preloader.isPermitFrozen(trainId)
                && !telemetryLogger.isRecording()
                && !phase0bTelemetryLogger.isRecording();
        cursor.update(train, subLevel, signedSpeedBps, rawDriverTargetBps, allowStandstillSwitch);

        // =====================================================================
        // Step 1.5: Pantograph 3D-sweep sensing, feeder check, and IMMEDIATE
        //           circuitGeneration invalidation on disconnect / feeder switch
        // =====================================================================
        boolean ceeEnabled = Phase0bConfig.enabled();
        CeeCircuitBridge.Step15Observation step15 = null;
        if (ceeEnabled) {
            step15 = ceeBridge.step15ObserveAndInvalidate(level, train, subLevel, isRailed && !cursor.isDerailed(), obsTick);
            lastStep15.put(trainId, step15);
        }

        // =====================================================================
        // Step 2: Dynamic chunk preloader & Phase 0A stopping protection envelope
        //         (Protection ALWAYS outranks electrical propulsion)
        // =====================================================================
        SplineChunkPreloader.PreloadSnapshot preload = preloader.update(level, trainId, cursor, obsTick, isStopped);
        lastPreloadSnapshots.put(trainId, preload);

        boolean forwardPermitValid = !preload.permitFrozen()
                && !cursor.isDerailed()
                && preload.dReady() > Phase0aConfig.marginM() + 1.0;
        physicsBridge.verifyStructuralIdentity(train, subLevel, isStopped, cursor.isDerailed(), forwardPermitValid);

        boolean genPending = physicsBridge.isGenerationReestablishRequired(trainId);
        ProtectionEnvelopeController.EnvelopeDecision decision = envelopeController.evaluate(
                trainId,
                speedBps,
                preload.dReady(),
                preload.permitFrozen(),
                cursor.isDerailed(),
                genPending
        );
        lastDecisions.put(trainId, decision);

        // =====================================================================
        // Step 3 (Phase 4A): Non-blocking CEE snapshot consumption & TTL check
        // =====================================================================
        CeeCircuitBridge.Phase4aEvaluation p4a = null;
        if (ceeEnabled && step15 != null) {
            p4a = ceeBridge.phase4aConsumeNonBlocking(trainId, step15, obsTick);
            lastPhase4a.put(trainId, p4a);
            if (p4a.resultValid() && p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV()) {
                lastValidSignedVoltageV.put(trainId, p4a.signedWireVoltageV());
            }
        }

        // =====================================================================
        // Step 4: Protection-prioritized arbitration & PhysicsCommand emission
        // =====================================================================
        Double benchTargetBps = benchLoadTargetsBps.get(trainId);
        double regenTargetW = regenInjectTargetsW.getOrDefault(trainId, 0.0);
        boolean benchActive = benchTargetBps != null && benchTargetBps > 0.0;

        double finalAllowedTraction = decision.allowedTraction();
        double finalBrakeAccel = decision.brakeAccel();
        boolean ceePropulsionActive = false;
        double ceeTractionAccel = 0.0;

        if (ceeEnabled && step15 != null && p4a != null) {
            boolean ceeControlEnforced = benchActive
                    || phase0bTelemetryLogger.isRecording()
                    || step15.forceDisconnectActive()
                    || step15.delayFaultActive()
                    || p4a.bridgingDetected();

            if (finalAllowedTraction <= 0.0 || finalBrakeAccel > 0.0) {
                // Phase 0A protection envelope wins unconditionally
                ceePropulsionActive = false;
                ceeTractionAccel = 0.0;
            } else if (ceeControlEnforced) {
                if (p4a.resultValid()) {
                    if (benchActive && regenTargetW <= 0.0) {
                        double aDrag = Phase0bConfig.universalDragCoeff() * speedBps;
                        double aReq = Mth.clamp(
                                aDrag + Phase0bConfig.cruiseSpeedKp() * (benchTargetBps - speedBps),
                                0.0,
                                Phase0bConfig.maxTractionAccelBps2()
                        );
                        double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
                        double mechPowerW = p4a.drawnPowerW() * Phase0bConfig.motorEfficiency();
                        double powerLimitedAccel = mechPowerW / Math.max(1.0e-6, totalTrainMass * vEff * Phase0bConfig.mechanicalPowerScale());
                        ceePropulsionActive = true;
                        ceeTractionAccel = Mth.clamp(
                                Math.min(aReq, powerLimitedAccel),
                                0.0,
                                Phase0bConfig.maxTractionAccelBps2()
                        );
                    }
                } else {
                    // Invalid / disconnected / TTL-expired / gen-mismatched / bridging -> ZERO traction guaranteed
                    finalAllowedTraction = 0.0;
                    ceePropulsionActive = false;
                    ceeTractionAccel = 0.0;

                    boolean plannedBbmBreak = step15.pantoState() == CeeCircuitBridge.PantoState.SWITCHING_BREAK
                            && !step15.forceDisconnectActive()
                            && !step15.delayFaultActive()
                            && !p4a.bridgingDetected();
                    boolean normalConnectHandshake = step15.pantoState() == CeeCircuitBridge.PantoState.CONNECTING
                            && step15.connectingTicks() <= (Phase0bConfig.maxResultAgeTicks() + 2)
                            && !step15.forceDisconnectActive()
                            && !step15.delayFaultActive()
                            && !p4a.bridgingDetected()
                            && !p4a.ttlExpired()
                            && !(p4a.resultGen() == step15.circuitGen() && p4a.underVoltage());

                    if (!plannedBbmBreak && !normalConnectHandshake) {
                        boolean faultOrLostSupply = step15.forceDisconnectActive()
                                || step15.delayFaultActive()
                                || p4a.ttlExpired()
                                || p4a.bridgingDetected()
                                || (step15.wasEnergizedRecently() && !step15.pantoConnected())
                                || benchActive;
                        if (faultOrLostSupply) {
                            finalBrakeAccel = Math.max(finalBrakeAccel, Phase0aConfig.bMin());
                        }
                    }
                }
            }
        }

        String activeBenchTag = resolveBenchTag(benchActive, benchTargetBps, regenTargetW, speedBps);

        TrainPhysicsBridge.Phase0bTickContext phase0bCtx = null;
        if (ceeEnabled && step15 != null && p4a != null) {
            phase0bCtx = new TrainPhysicsBridge.Phase0bTickContext(
                    step15.circuitGen(),
                    p4a.resultGen(),
                    p4a.resultAgeTicks(),
                    p4a.resultValid(),
                    step15.feederId(),
                    step15.pantoConnected(),
                    p4a.bridgingDetected(),
                    p4a.mainThreadWaitNs(),
                    p4a.solverLatencyTicks(),
                    p4a.wireVoltageV(),
                    p4a.drawnCurrentA(),
                    p4a.drawnPowerW(),
                    p4a.regenInjectedW(),
                    p4a.regenAcceptedW(),
                    preload.baselineLoadedChunks(),
                    preload.hsrAddedChunks(),
                    preload.tier1EffectiveChunks(),
                    preload.tier2EffectiveChunks(),
                    p4a.ceeSolveMs(),
                    this.lastServerTickMs,
                    step15.pantoState(),
                    activeBenchTag
            );
        }

        long cmdGen = physicsBridge.getControllerGeneration(trainId);
        TrainPhysicsBridge.PhysicsCommand command = new TrainPhysicsBridge.PhysicsCommand(
                physicsBridge.nextCommandId(),
                targetTick,
                cmdGen,
                finalAllowedTraction,
                finalBrakeAccel,
                ceePropulsionActive,
                ceeTractionAccel
        );
        TrainPhysicsBridge.ObservationContext obs = new TrainPhysicsBridge.ObservationContext(
                obsTick,
                cursor.tipS(),
                preload.permitEndS(),
                decision.envSpeedBps(),
                preload.effectiveLoadedChunks(),
                cursor.obsBodyPosCopy(),
                cursor.travelDirCopy(),
                cursor.hasObsBodyPos(),
                cursor.lastTravelSign(),
                phase0bCtx
        );
        physicsBridge.submitCommand(trainId, command, obs);

        // =====================================================================
        // Step 5 (Phase 4B): Non-blocking CEE circuit intent enqueue
        //                    (separates topology switching vs resistance update)
        // =====================================================================
        if (ceeEnabled && step15 != null && p4a != null) {
            double targetLoadR = Phase0bConfig.idleAuxResistanceOhm();
            double effectiveRegenW = 0.0;
            boolean forceTopoRecreate = false;

            if (benchUpdateMode == BenchUpdateMode.RESIST && step15.pantoConnected()) {
                // 0B-T4 same-edge resistance continuous update benchmark (fixed cut, varying R every tick)
                targetLoadR = 200.0 + 100.0 * Math.sin(obsTick * 0.2);
                forceTopoRecreate = false;
            } else if (benchUpdateMode == BenchUpdateMode.TOPO && step15.pantoConnected()) {
                // 0B-T4 topology change benchmark (remove + recreate span cut every tick)
                targetLoadR = 250.0;
                forceTopoRecreate = true;
            } else if (regenTargetW > 0.0
                    && step15.pantoConnected()
                    && !step15.forceDisconnectActive()
                    && !step15.delayFaultActive()
                    && !p4a.bridgingDetected()
                    && !p4a.ttlExpired()) {
                effectiveRegenW = regenTargetW;
            } else if (benchActive
                    && decision.allowedTraction() > 0.0
                    && decision.brakeAccel() <= 0.0
                    && step15.pantoConnected()
                    && !step15.forceDisconnectActive()
                    && !step15.delayFaultActive()) {
                double aDrag = Phase0bConfig.universalDragCoeff() * speedBps;
                double aReq = Mth.clamp(
                        aDrag + Phase0bConfig.cruiseSpeedKp() * (benchTargetBps - speedBps),
                        0.0,
                        Phase0bConfig.maxTractionAccelBps2()
                );
                double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
                double pMechReq = totalTrainMass * aReq * vEff * Phase0bConfig.mechanicalPowerScale();
                double pElecReq = Math.min(
                        Phase0bConfig.maxTractionPowerW(),
                        pMechReq / Math.max(0.1, Phase0bConfig.motorEfficiency())
                );
                double vRef = p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV()
                        ? p4a.wireVoltageV()
                        : Math.max(Phase0bConfig.minOperatingVoltageV(), Math.abs(lastValidSignedVoltageV.getOrDefault(trainId, Phase0bConfig.nominalBusVoltageV())));
                if (pElecReq > 1.0) {
                    targetLoadR = Mth.clamp(
                            (vRef * vRef) / pElecReq,
                            Phase0bConfig.minLoadResistanceOhm(),
                            Phase0bConfig.idleAuxResistanceOhm()
                    );
                }
            }

            double refSignedV = p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV()
                    ? p4a.signedWireVoltageV()
                    : lastValidSignedVoltageV.getOrDefault(trainId, Phase0bConfig.nominalBusVoltageV());

            ceeBridge.phase4bEnqueueIntent(
                    level,
                    trainId,
                    step15,
                    targetLoadR,
                    effectiveRegenW,
                    refSignedV,
                    forceTopoRecreate,
                    obsTick
            );
        }
    }

    private String resolveBenchTag(
            boolean benchActive,
            @Nullable Double benchTargetBps,
            double regenTargetW,
            double speedBps
    ) {
        if (manualBenchTag != null && !manualBenchTag.isEmpty()) {
            return manualBenchTag;
        }
        if (benchUpdateMode == BenchUpdateMode.RESIST) {
            return "update_resist";
        }
        if (benchUpdateMode == BenchUpdateMode.TOPO) {
            return "update_topo";
        }
        if (regenTargetW > 0.0) {
            return "regen";
        }
        if (benchActive && benchTargetBps != null) {
            return speedBps >= (benchTargetBps - 1.5) ? "cruise" : "accel";
        }
        return "none";
    }

    private static double readLastCompletedTickMs(MinecraftServer server) {
        long[] times = server.getTickTimesNanos();
        if (times == null || times.length == 0) {
            return 0.0;
        }
        int idx = Math.floorMod(server.getTickCount() - 1, times.length);
        return times[idx] / 1_000_000.0;
    }

    private void onServerStopping(ServerStoppingEvent event) {
        CreateBulletTrain.LOGGER.info("[Phase0A/0B] Server stopping — closing telemetry, cleaning CEE cuts, and releasing HSR chunk tickets");
        telemetryLogger.stop();
        phase0bTelemetryLogger.stop();
        ceeBridge.clearAll();
        preloader.clearAll(event.getServer());
        envelopeController.clearAll();
        physicsBridge.clearAll();
        cursors.clear();
        lastPreloadSnapshots.clear();
        lastDecisions.clear();
        lastStep15.clear();
        lastPhase4a.clear();
        benchLoadTargetsBps.clear();
        regenInjectTargetsW.clear();
        lastValidSignedVoltageV.clear();
        lastTotalMass.clear();
        benchUpdateMode = BenchUpdateMode.OFF;
        manualBenchTag = null;
    }

    private static double observeSignedSpeedBps(SableTrain train, @Nullable ServerSubLevel subLevel) {
        if (subLevel != null) {
            RigidBodyHandle handle = RigidBodyHandle.of(subLevel);
            if (handle != null) {
                Vector3d bodyVel = handle.getLinearVelocity(new Vector3d());
                Vector3d railVel = train.car() != null
                        ? SableTrainDriver.railVelocityUnder(subLevel, train.car())
                        : new Vector3d();
                Vector3d relVel = bodyVel.sub(railVel);
                if (!train.isDerailed() && !train.isTrackless() && train.car() != null) {
                    Vector3d tangent = SableTrainDriver.railTangent(train.car());
                    if (tangent != null && tangent.lengthSquared() > 1.0e-9) {
                        return relVel.dot(tangent.normalize());
                    }
                }
                return relVel.length();
            }
        }
        return train.speed() * 20.0;
    }

    // -------------------------------------------------------------------------
    // Command Facade (used by /btdebug phase0a ...)
    // -------------------------------------------------------------------------

    public List<UUID> activeTrainIds() {
        List<UUID> ids = new ArrayList<>();
        for (SableTrain train : SableTrainRegistry.all()) {
            if (!train.isGhost()) {
                ids.add(train.id());
            }
        }
        return ids;
    }

    public Path startRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = activeTrainIds();
        // Reset tip_s origin to 0.0 for clean per-run logs while shifting frozenPermitEndS and cached obs identically
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            if (cursor != null) {
                double shift = cursor.resetOriginToZero();
                preloader.shiftCoordinateOrigin(id, shift);
                physicsBridge.shiftObservationOrigin(id, shift);
            }
        }
        physicsBridge.setTelemetryTargetTrain(ids.size() == 1 ? ids.get(0) : null);
        return telemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopRecording() {
        physicsBridge.setTelemetryTargetTrain(null);
        return telemetryLogger.stop();
    }

    public int freezePermitAll(boolean freeze) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            preloader.freezePermitExtension(id, freeze);
        }
        return ids.size();
    }

    public int injectCommandDropAll(int ticks) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            physicsBridge.injectCommandDrop(id, ticks);
        }
        return ids.size();
    }

    public Map<UUID, Long> bumpGenerationAll() {
        Map<UUID, Long> bumped = new HashMap<>();
        for (UUID id : activeTrainIds()) {
            long newGen = physicsBridge.bumpCarriageGeneration(id);
            bumped.put(id, newGen);
        }
        return bumped;
    }

    public String reestablishGenerationAll() {
        List<UUID> ids = activeTrainIds();
        if (ids.isEmpty()) {
            return "No active Loconautics trains found.";
        }
        StringBuilder sb = new StringBuilder();
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            boolean derailed = cursor == null || cursor.isDerailed();
            double speed = physicsBridge.getLastMeasuredSpeedBps(id);
            boolean stopped = speed <= stopThreshold;
            boolean ok = physicsBridge.reestablishGeneration(id, stopped, derailed);
            boolean frozen = preloader.isPermitFrozen(id);
            if (!sb.isEmpty()) {
                sb.append(" | ");
            }
            if (ok) {
                sb.append(shortId(id))
                        .append(": gen re-established (gen=")
                        .append(physicsBridge.getControllerGeneration(id))
                        .append(frozen ? ", still locked: permit frozen)" : ", awaiting 20-tick permit hysteresis)");
            } else {
                sb.append(shortId(id))
                        .append(": REFUSED (stopped=")
                        .append(stopped)
                        .append(", speed=")
                        .append(String.format(Locale.ROOT, "%.3f", speed))
                        .append(", derailed=")
                        .append(derailed)
                        .append(")");
            }
        }
        return sb.toString();
    }

    public void setGlobalBudgetCap(int maxEffectiveChunks) {
        preloader.setGlobalBudgetCap(maxEffectiveChunks);
    }

    public void setControlMode(TrainPhysicsBridge.ControlMode mode) {
        physicsBridge.setControlMode(mode);
    }

    public int queueInitialSpeedAll(double speedBps) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            physicsBridge.queueInitialSpeedBps(id, speedBps);
        }
        return ids.size();
    }

    public int setTestDriveAll(@Nullable Double speedBps) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            physicsBridge.setTestDriveSpeedBps(id, speedBps);
        }
        return ids.size();
    }

    public int flipDirectionAll() {
        List<UUID> ids = activeTrainIds();
        int flipped = 0;
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            if (cursor != null && physicsBridge.getLastMeasuredSpeedBps(id) <= stopThreshold) {
                cursor.flipTravelSign();
                flipped++;
            }
        }
        return flipped;
    }

    public String formatStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "mode=%s recording=%s(%s) budget=%d/%d b_min=%.2f tau=%.2f margin=%.1f",
                physicsBridge.getControlMode().wireName(),
                telemetryLogger.isRecording(),
                telemetryLogger.isRecording()
                        ? telemetryLogger.activeTestId() + "_run" + telemetryLogger.activeRunNo() + " rows=" + telemetryLogger.rowsWritten()
                        : "idle",
                preloader.getEffectiveLoadedChunks(),
                preloader.getGlobalBudgetCap(),
                Phase0aConfig.bMin(),
                Phase0aConfig.tau(),
                Phase0aConfig.marginM()
        ));

        List<UUID> ids = activeTrainIds();
        sb.append(" trains=").append(ids.size());
        if (ids.isEmpty()) {
            int ghosts = 0;
            StringBuilder ghostInfo = new StringBuilder();
            for (SableTrain t : SableTrainRegistry.all()) {
                if (t.isGhost()) {
                    ghosts++;
                    String posStr = "?";
                    if (t.car() != null && t.car().carriage() != null && t.car().carriage().graph() != null
                            && t.car().carriage().leading() != null && t.car().carriage().leading().edge != null) {
                        var p = t.car().carriage().leading().getPosition(t.car().carriage().graph());
                        posStr = String.format(Locale.ROOT, "(%.1f,%.1f,%.1f)", p.x, p.y, p.z);
                    }
                    if (!ghostInfo.isEmpty()) {
                        ghostInfo.append(",");
                    }
                    ghostInfo.append(shortId(t.id())).append("@").append(posStr);
                }
            }
            if (ghosts > 0) {
                sb.append(" ghost_trains=").append(ghosts).append("[").append(ghostInfo).append("]");
            }
        }
        for (UUID id : ids) {
            TrackCursor c = cursors.get(id);
            SplineChunkPreloader.PreloadSnapshot p = lastPreloadSnapshots.get(id);
            ProtectionEnvelopeController.EnvelopeDecision d = lastDecisions.get(id);
            sb.append("\n  [")
                    .append(shortId(id))
                    .append("] status=").append(physicsBridge.getLastCommandStatus(id))
                    .append(" gen=").append(physicsBridge.getControllerGeneration(id))
                    .append("/").append(physicsBridge.getLiveGeneration(id))
                    .append(String.format(Locale.ROOT, " v=%.2fb/s", physicsBridge.getLastMeasuredSpeedBps(id)));
            if (c != null) {
                Vector3d td = c.travelDirCopy();
                sb.append(String.format(
                        Locale.ROOT,
                        " dir=(%.1f,%.1f) sign=%+d tip_s=%.2f derailed=%s",
                        td.x,
                        td.z,
                        c.lastTravelSign(),
                        c.tipS(),
                        c.isDerailed()
                ));
            }
            if (p != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " permit_end=%.2f d_ready=%.2f tier1=%d tier2=%d frozen=%s capped=%s",
                        p.permitEndS(),
                        p.dReady(),
                        p.tier1ChunkCount(),
                        p.tier2ChunkCount(),
                        p.permitFrozen(),
                        p.budgetCapped()
                ));
            }
            if (d != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " env_v=%.2f brakeLatched=%s stoppedLock=%s hyst=%d",
                        d.envSpeedBps(),
                        d.brakingLatched(),
                        d.stoppedLockout(),
                        d.stableMarginTicks()
                ));
            }
        }
        return sb.toString();
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    // -------------------------------------------------------------------------
    // Phase 0B Command Facade (used by /btdebug phase0b ...)
    // -------------------------------------------------------------------------

    public Path startPhase0bRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            if (cursor != null) {
                double shift = cursor.resetOriginToZero();
                preloader.shiftCoordinateOrigin(id, shift);
                physicsBridge.shiftObservationOrigin(id, shift);
            }
        }
        physicsBridge.setTelemetryTargetTrain(ids.size() == 1 ? ids.get(0) : null);
        return phase0bTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase0bRecording() {
        if (!telemetryLogger.isRecording()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return phase0bTelemetryLogger.stop();
    }

    public int injectSolverDelayAll(int ticks) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            ceeBridge.injectSolverDelay(id, ticks);
        }
        return ids.size();
    }

    public int injectForceDisconnectAll(int ticks) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            ceeBridge.injectForceDisconnect(id, ticks);
        }
        return ids.size();
    }

    public int setRegenInjectAll(double watts, @Nullable String optionalTag) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            if (watts <= 0.0) {
                regenInjectTargetsW.remove(id);
            } else {
                regenInjectTargetsW.put(id, watts);
            }
        }
        if (optionalTag != null) {
            this.manualBenchTag = optionalTag;
        } else if (watts <= 0.0 && this.manualBenchTag != null && this.manualBenchTag.startsWith("regen_")) {
            this.manualBenchTag = null;
        }
        return ids.size();
    }

    public int setBenchLoadAll(@Nullable Double targetBps) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            if (targetBps == null || targetBps <= 0.0) {
                benchLoadTargetsBps.remove(id);
            } else {
                benchLoadTargetsBps.put(id, targetBps);
            }
        }
        return ids.size();
    }

    public void setBenchUpdateMode(BenchUpdateMode mode) {
        this.benchUpdateMode = mode == null ? BenchUpdateMode.OFF : mode;
    }

    public BenchUpdateMode getBenchUpdateMode() {
        return benchUpdateMode;
    }

    public void setManualBenchTag(@Nullable String tag) {
        if (tag == null || tag.isEmpty() || "auto".equalsIgnoreCase(tag) || "none".equalsIgnoreCase(tag)) {
            this.manualBenchTag = null;
        } else {
            this.manualBenchTag = tag;
        }
    }

    public void setTapStrategyMode(CatenaryTapStrategy.Mode mode) {
        ceeBridge.setTapStrategyMode(mode);
    }

    public String formatPhase0bStatus() {
        return formatPhase0bStatus(null);
    }

    public String formatPhase0bStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "enabled=%s recording=%s(%s) tap=%s bench_update=%s tag=%s ttl=%dt tick_ms=%.2f",
                Phase0bConfig.enabled(),
                phase0bTelemetryLogger.isRecording(),
                phase0bTelemetryLogger.isRecording()
                        ? phase0bTelemetryLogger.activeTestId() + "_run" + phase0bTelemetryLogger.activeRunNo()
                                + " rows=" + phase0bTelemetryLogger.rowsWritten()
                        : "idle",
                ceeBridge.getTapStrategyMode().wireName(),
                benchUpdateMode.wireName(),
                manualBenchTag != null ? manualBenchTag : "auto",
                Phase0bConfig.maxResultAgeTicks(),
                this.lastServerTickMs
        ));

        if (level != null) {
            InfrastructureSavedData sd = InfrastructureSavedData.load(level);
            Set<CatenaryConnection> catenaries = sd.getAllCatenaryConnections();
            FeederTopologyIndex idx = new FeederTopologyIndex();
            idx.refresh(sd, sd.ticker.lastResults != null ? sd.ticker.lastResults.circuitBuilder : null, level.getServer().getTickCount(), true);
            java.util.Set<String> catenaryFeeders = new java.util.TreeSet<>();
            for (CatenaryConnection cc : catenaries) {
                String fid = idx.resolveFeederId(sd, new InWorldNode(0, cc.pos1()));
                if (!FeederTopologyIndex.FEEDER_NONE.equals(fid)) {
                    catenaryFeeders.add(fid);
                }
            }
            sb.append(String.format(
                    Locale.ROOT,
                    " catenary_spans=%d catenary_feeders=%d(%s)",
                    catenaries.size(),
                    catenaryFeeders.size(),
                    String.join(",", catenaryFeeders)
            ));
        }

        List<UUID> ids = activeTrainIds();
        sb.append(" trains=").append(ids.size());
        if (ids.isEmpty()) {
            int ghosts = 0;
            StringBuilder ghostInfo = new StringBuilder();
            for (SableTrain t : SableTrainRegistry.all()) {
                if (t.isGhost()) {
                    ghosts++;
                    String posStr = "?";
                    if (t.car() != null && t.car().carriage() != null && t.car().carriage().graph() != null
                            && t.car().carriage().leading() != null && t.car().carriage().leading().edge != null) {
                        var p = t.car().carriage().leading().getPosition(t.car().carriage().graph());
                        posStr = String.format(Locale.ROOT, "(%.1f,%.1f,%.1f)", p.x, p.y, p.z);
                    }
                    if (!ghostInfo.isEmpty()) {
                        ghostInfo.append(",");
                    }
                    ghostInfo.append(shortId(t.id())).append("@").append(posStr);
                }
            }
            if (ghosts > 0) {
                sb.append(" ghost_trains=").append(ghosts).append("[").append(ghostInfo).append("]");
            }
        }
        for (UUID id : ids) {
            CeeCircuitBridge.Step15Observation s15 = lastStep15.get(id);
            CeeCircuitBridge.Phase4aEvaluation p4a = lastPhase4a.get(id);
            SplineChunkPreloader.PreloadSnapshot pl = lastPreloadSnapshots.get(id);
            Double benchTarget = benchLoadTargetsBps.get(id);
            double regenW = regenInjectTargetsW.getOrDefault(id, 0.0);

            sb.append("\n  [").append(shortId(id))
                    .append(String.format(Locale.ROOT, "] mass=%.1f", lastTotalMass.getOrDefault(id, 0.0)));
            if (s15 != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " circuit_gen=%d state=%s connected=%s feeder=%s bridging=%s",
                        s15.circuitGen(),
                        s15.pantoState().name(),
                        s15.pantoConnected(),
                        s15.feederId(),
                        s15.bridgingDetected()
                ));
            }
            if (p4a != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " res_gen=%d age=%dt valid=%s lat=%dt V=%.1fV I=%.2fA P=%.0fW regen=%.0f/%.0fW solve=%.3fms wait=%dns",
                        p4a.resultGen(),
                        p4a.resultAgeTicks(),
                        p4a.resultValid(),
                        p4a.solverLatencyTicks(),
                        p4a.wireVoltageV(),
                        p4a.drawnCurrentA(),
                        p4a.drawnPowerW(),
                        p4a.regenAcceptedW(),
                        p4a.regenInjectedW(),
                        p4a.ceeSolveMs(),
                        p4a.mainThreadWaitNs()
                ));
            }
            if (pl != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " chunks(eff=%d base=%d hsr+=%d t1=%d t2=%d)",
                        pl.effectiveLoadedChunks(),
                        pl.baselineLoadedChunks(),
                        pl.hsrAddedChunks(),
                        pl.tier1EffectiveChunks(),
                        pl.tier2EffectiveChunks()
                ));
            }
            if (benchTarget != null || regenW > 0.0) {
                sb.append(String.format(
                        Locale.ROOT,
                        " bench_load=%s regen_cmd=%.0fW",
                        benchTarget != null ? String.format(Locale.ROOT, "%.1fb/s", benchTarget) : "off",
                        regenW
                ));
            }
        }
        return sb.toString();
    }
}
