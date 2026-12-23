package com.example.bullettrain.bridge.loconautics;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.control.ProtectionEnvelopeController;
import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.debug.Phase0aTelemetryLogger;
import com.example.bullettrain.debug.Phase0bTelemetryLogger;
import com.example.bullettrain.debug.Phase1aTelemetryLogger;
import com.example.bullettrain.debug.Phase1bTelemetryLogger;
import com.example.bullettrain.debug.Phase2aTelemetryLogger;
import com.example.bullettrain.debug.Phase2bTelemetryLogger;
import com.example.bullettrain.debug.Phase3aTelemetryLogger;
import com.example.bullettrain.debug.Phase3cTelemetryLogger;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.TrainConsist;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.state.CartEvent;
import com.lycoris.loconautics.trainphysics.state.CartLifecycle;
import com.lycoris.loconautics.trainphysics.state.CartStateStore;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies;
import dev.ryanhcode.sable.api.physics.force.ForceTotal;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.physics.mass.MassData;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.neoforge.event.ForgeSablePrePhysicsTickEvent;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Physics boundary bridge between the main-thread control layer ({@code LevelTickEvent.Post})
 * and Sable 2.0 / Loconautics physics substeps ({@link ForgeSablePrePhysicsTickEvent}) (Phase 0A §2.4).
 *
 * <p>No Mixins are used. Hooks strictly verified public APIs:
 * <ul>
 *   <li>{@link CartLifecycle#register(CartStateStore...)} for {@code carriageGeneration} invalidation.</li>
 *   <li>{@link ForgeSablePrePhysicsTickEvent} at {@link EventPriority#HIGH} (pre-Loconautics bypass guard)
 *       and {@link EventPriority#LOW} (post-Loconautics, pre-{@code Rapier3D.step(dt)} per-substep impulse).</li>
 * </ul>
 *
 * <p>Mode rules (0A-T1):
 * <ul>
 *   <li>{@link ControlMode#UNCONTROLLED} and {@link ControlMode#VANILLA_BRAKE}: zero HIGH bypass, zero LOW impulse;
 *       pure observation and logging of native Loconautics behavior.</li>
 *   <li>{@link ControlMode#HSR_PROTECTION}: HIGH bypass and LOW per-substep impulse ({@code m * a * dt}) activate
 *       ONLY when HSR suppresses traction / applies protective or holding braking, OR on fail-safe
 *       ({@code MISS} / {@code EXPIRED} / {@code GEN_MISMATCH}).</li>
 * </ul>
 */
public final class TrainPhysicsBridge implements CartStateStore {

    /**
     * Authoritative versioned physics command produced on {@code LevelTickEvent.Post} (tick T)
     * for execution on the next server tick ({@code targetTick = T + 1}).
     */
    public record PhysicsCommand(
            long cmdId,
            long targetTick,
            long carriageGeneration,
            double allowedTraction,
            double brakeAccel,
            boolean ceePropulsionActive,
            double ceeTractionAccelBps2,
            boolean atoFinalApproachActive,
            double aeroDragAccelBps2,
            boolean nonElectrifiedMode,
            double nonElectrifiedClampLimitBps,
            double nonElectrifiedCurveLiftBps
    ) {
        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, false, 0.0, false, 0.0, false, Double.POSITIVE_INFINITY, 0.0);
        }

        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel,
                boolean ceePropulsionActive,
                double ceeTractionAccelBps2
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, ceePropulsionActive, ceeTractionAccelBps2, false, 0.0, false, Double.POSITIVE_INFINITY, 0.0);
        }

        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel,
                boolean ceePropulsionActive,
                double ceeTractionAccelBps2,
                boolean atoFinalApproachActive
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, ceePropulsionActive, ceeTractionAccelBps2, atoFinalApproachActive, 0.0, false, Double.POSITIVE_INFINITY, 0.0);
        }

        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel,
                boolean ceePropulsionActive,
                double ceeTractionAccelBps2,
                boolean atoFinalApproachActive,
                double aeroDragAccelBps2
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, ceePropulsionActive, ceeTractionAccelBps2, atoFinalApproachActive, aeroDragAccelBps2, false, Double.POSITIVE_INFINITY, 0.0);
        }

        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel,
                boolean ceePropulsionActive,
                double ceeTractionAccelBps2,
                boolean atoFinalApproachActive,
                double aeroDragAccelBps2,
                boolean nonElectrifiedMode,
                double nonElectrifiedClampLimitBps
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, ceePropulsionActive, ceeTractionAccelBps2, atoFinalApproachActive, aeroDragAccelBps2, nonElectrifiedMode, nonElectrifiedClampLimitBps, 0.0);
        }
    }

    public enum CommandStatus {
        OK,
        MISS,
        EXPIRED,
        GEN_MISMATCH
    }

    public enum ControlMode {
        UNCONTROLLED,
        VANILLA_BRAKE,
        HSR_PROTECTION;

        @Nullable
        public static ControlMode parse(String raw) {
            if (raw == null) {
                return null;
            }
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "uncontrolled" -> UNCONTROLLED;
                case "vanilla_brake" -> VANILLA_BRAKE;
                case "hsr_protection" -> HSR_PROTECTION;
                default -> null;
            };
        }

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Phase 0B electrical &amp; benchmark context attached to {@link ObservationContext} so the physics boundary
     * emits ground-truth per-tick Phase 0B CSV rows aligned 1:1 with the applied {@link PhysicsCommand}.
     */
    public record Phase0bTickContext(
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            String feederId,
            boolean pantoConnected,
            boolean bridgingDetected,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double wireVoltageV,
            double drawnCurrentA,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            double ceeSolveMs,
            double tickMs,
            CeeCircuitBridge.PantoState pantoState,
            String benchTag
    ) {
    }

    /**
     * Phase 1 Stage 1A multi-car EMU electrical, HV bus, and chunk telemetry context attached to
     * {@link ObservationContext} for 1:1 aligned 41-column CSV logging.
     */
    public record Phase1aTickContext(
            int consistCars,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            String panto1Feeder,
            CeeCircuitBridge.PantoState panto1State,
            boolean panto1Connected,
            String panto2Feeder,
            CeeCircuitBridge.PantoState panto2State,
            boolean panto2Connected,
            HvBusCoupler.BreakerMode breakerMode,
            boolean tieBreakerClosed,
            int hvEnergizedUnits,
            boolean controlLinkActive,
            boolean bridgingDetected,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double wireVoltageV,
            double drawnCurrentA,
            double maxPantoCurrentA,
            double drawnPowerW,
            double consistLengthBlocks,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            double ceeSolveMs,
            double tickMs,
            String benchTag
    ) {
    }

    /**
     * Phase 1 Stage 1B cant, turnout, roll-rate, tilting bogey, and hunting telemetry context attached to
     * {@link ObservationContext} for 1:1 aligned 43-column Stage 1B CSV logging.
     */
    public record Phase1bTickContext(
            int consistCars,
            double effectiveSpeedLimitBps,
            String speedLimitReason,
            BogeyTier bogeyTier,
            boolean onHighSpeedSlab,
            double signedCurvature,
            double effectiveRadiusB,
            double cantRad,
            double cantSlopeRadPerB,
            double transitionLengthB,
            double boundaryCantJumpRad,
            boolean edgeBoundaryCrossed,
            boolean onTurnoutZone,
            boolean onIntersection,
            double turnoutSpeedLimitBps,
            double rollRateSpeedLimitBps,
            double curveSpeedLimitBps,
            double tiltTargetRad,
            double tiltActualRad,
            double tiltLagRad,
            double comfortLatAccel,
            boolean huntingWarning,
            double huntingAmplitudeRad,
            double huntingSpeedCapBps,
            long oneHopRecalcCount,
            double tickMs,
            String benchTag
    ) {
    }

    public record Phase2aTickContext(
            int consistCars,
            int playersOnline,
            boolean unmannedRun,
            double consistLengthBlocks,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            String activeControlLayer,
            double engineLimitBps,
            double atcLimitBps,
            double atoTargetBps,
            double effectiveLimitBps,
            boolean hasComputer,
            double computerRpm,
            boolean computerSuOk,
            String backupSource,
            double backupRemainingS,
            boolean suLost,
            boolean commLost,
            boolean ebLatched,
            String ebLatchReason,
            int ebStableRecoveryTicks,
            int ebResetCount,
            boolean atcOperational,
            boolean atoOperational,
            boolean atoEnabled,
            String atoPhase,
            double stationTargetS,
            double stationDistanceB,
            double stationStopErrorB,
            boolean atoStoppedAtTarget,
            double leadTrainDistB,
            double activeTsrBps,
            boolean deadSectionNotice,
            boolean atoPassMode,
            double gradeWarningPct,
            long transponderPassCount,
            String lastTransponderMode,
            int lastTransponderRedstone,
            double tickMs,
            String benchTag
    ) {
    }

    public record Phase2bTickContext(
            int consistCars,
            int playersOnline,
            boolean unmannedRun,
            double consistLengthBlocks,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            String activeControlLayer,
            double brakeDemandBps2,
            double regenBrakeBps2,
            double eddyBrakeBps2,
            double airBrakeBps2,
            double emergencyBrakeBps2,
            double eddyTempC,
            boolean eddyOverheated,
            double airTempC,
            double airEfficiency,
            double regenFadeFactor,
            boolean regenFailedHandoff,
            int handoffLatencyTicks,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            boolean bridgingDetected,
            boolean pantoConnected,
            double wireVoltageV,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            double absorberPowerW,
            double absorberVoltageV,
            double ceeSolveMs,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double cAeroCached,
            int cAeroRecalcCount,
            double rhoEff,
            double davisResistAccelBps2,
            double aeroDragAccelBps2,
            boolean inTunnel,
            double tunnelBlockageRatio,
            boolean tunnelHoodDetected,
            double tunnelPressurePeakPa,
            int activeConsistCount,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            int pendingNewGenChunks,
            int newGenRequestsThisTick,
            double tickMs,
            String benchTag
    ) {
    }

    public record Phase3aTickContext(
            int consistCars,
            int playersOnline,
            boolean unmannedRun,
            double consistLengthBlocks,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            String activeControlLayer,
            TrainConsistSnapshot.PropulsionMode propulsionMode,
            int totalTractionMotors,
            int activeEnergizedMotors,
            int motorCars,
            int trailerCars,
            int totalPantographs,
            boolean virtualEquipmentActive,
            long equipmentScanCount,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            boolean bridgingDetected,
            boolean pantoConnected,
            boolean tieBreakerClosed,
            int hvEnergizedUnits,
            int injectedVirtualNodes,
            String panto1Feeder,
            CeeCircuitBridge.PantoState panto1State,
            String panto2Feeder,
            CeeCircuitBridge.PantoState panto2State,
            double wireVoltageV,
            double drawnPowerW,
            double regenBrakeBps2,
            double regenInjectedW,
            double regenAcceptedW,
            double ceeSolveMs,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            BogeyTier bogeyTier,
            double curveSpeedLimitBps,
            double huntingSpeedCapBps,
            double effectiveSpeedLimitBps,
            double tiltActualRad,
            boolean huntingWarning,
            String atoPhase,
            double stationStopErrorB,
            boolean atoStoppedAtTarget,
            int activeConsistCount,
            double tickMs,
            String benchTag
    ) {
    }

    public record Phase3cTickContext(
            String profileId,
            long profileReloadGen,
            double profileMotorPowerW,
            double profileMaxConsistPowerW,
            double profileOpMaxSpeedBps,
            double profileMaxTiltDeg,
            double profileCAeroMult,
            String profileVvvfId,
            double cAeroCached,
            int cAeroRecalcMotion,
            int cAeroRecalcReload,
            double cantDeg,
            double tiltDeg
    ) {
    }

    /**
     * Snapshot of main-thread observation accompanying a submitted {@link PhysicsCommand} for telemetry alignment.
     */
    public record ObservationContext(
            long obsTick,
            double obsTipS,
            double permitEndS,
            double envV,
            int effectiveLoadedChunks,
            Vector3d obsBodyPos,
            Vector3d travelDir,
            boolean hasObsBodyPos,
            int travelSign,
            @Nullable Phase0bTickContext phase0b,
            @Nullable Phase1aTickContext phase1a,
            @Nullable Phase1bTickContext phase1b,
            @Nullable Phase2aTickContext phase2a,
            @Nullable Phase2bTickContext phase2b,
            @Nullable Phase3aTickContext phase3a,
            @Nullable Phase3cTickContext phase3c
    ) {
        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, null, null, null, null, null, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, null, null, null, null, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b,
                @Nullable Phase1aTickContext phase1a
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, phase1a, null, null, null, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b,
                @Nullable Phase1aTickContext phase1a,
                @Nullable Phase1bTickContext phase1b
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, phase1a, phase1b, null, null, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b,
                @Nullable Phase1aTickContext phase1a,
                @Nullable Phase1bTickContext phase1b,
                @Nullable Phase2aTickContext phase2a
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, phase1a, phase1b, phase2a, null, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b,
                @Nullable Phase1aTickContext phase1a,
                @Nullable Phase1bTickContext phase1b,
                @Nullable Phase2aTickContext phase2a,
                @Nullable Phase2bTickContext phase2b
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, phase1a, phase1b, phase2a, phase2b, null, null);
        }

        public ObservationContext(
                long obsTick,
                double obsTipS,
                double permitEndS,
                double envV,
                int effectiveLoadedChunks,
                Vector3d obsBodyPos,
                Vector3d travelDir,
                boolean hasObsBodyPos,
                int travelSign,
                @Nullable Phase0bTickContext phase0b,
                @Nullable Phase1aTickContext phase1a,
                @Nullable Phase1bTickContext phase1b,
                @Nullable Phase2aTickContext phase2a,
                @Nullable Phase2bTickContext phase2b,
                @Nullable Phase3aTickContext phase3a
        ) {
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, phase0b, phase1a, phase1b, phase2a, phase2b, phase3a, null);
        }
    }

    private record StructuralFingerprint(
            UUID trainId,
            ResourceKey<Level> dimension,
            UUID subLevelId,
            int runtimeId
    ) {
    }

    private record SubstepPlan(
            long applyTick,
            int substepIdx,
            int substepCount,
            CommandStatus status,
            @Nullable PhysicsCommand command,
            @Nullable ObservationContext obs,
            boolean hsrIntervening,
            boolean failSafe,
            double effectiveBrakeAccel,
            boolean wasLoconauticsPowered,
            boolean highBypassActive,
            boolean nonElectrifiedClamped,
            @Nullable UUID leadTrainId
    ) {
    }

    private static final class TrainSlot {
        final UUID trainId;
        long liveGeneration = 1L;
        long controllerGeneration = 1L;
        boolean generationReestablishRequired;
        boolean manualGenBumpPending;
        boolean genMismatchObservedSinceBump;

        @Nullable
        StructuralFingerprint fingerprint;
        @Nullable
        String consistTopologyFingerprint;
        final Map<UUID, StructuralFingerprint> carFingerprints = new HashMap<>();
        @Nullable
        UUID leadTrainId;
        @Nullable
        PhysicsCommand latestCommand;
        @Nullable
        ObservationContext latestObs;
        @Nullable
        SubstepPlan activeSubstepPlan;

        int dropRemainingTicks;
        @Nullable
        Double pendingLaunchSpeedBps;
        @Nullable
        Double testDriveSpeedBps;
        @Nullable
        Double rawExternalDriveSpeedBps;

        long lastAppliedTick = Long.MIN_VALUE;
        int lastAppliedSubstepIdx = -1;
        long substepCounterTick = Long.MIN_VALUE;
        int substepsAppliedThisTick;
        int duplicateSubstepsThisTick;
        CommandStatus lastStatus = CommandStatus.MISS;
        double lastMeasuredSpeedBps;
        double lastTickEndSpeedBps;
        long lastTickEndTick = Long.MIN_VALUE;
        double rawDriverTargetSpeedBps;
        boolean rawDriverPowered;

        TrainSlot(UUID trainId) {
            this.trainId = trainId;
        }
    }

    private final ProtectionEnvelopeController envelopeController;
    private final Phase0aTelemetryLogger telemetryLogger;
    @Nullable
    private final Phase0bTelemetryLogger phase0bTelemetryLogger;
    @Nullable
    private final Phase1aTelemetryLogger phase1aTelemetryLogger;
    @Nullable
    private final Phase1bTelemetryLogger phase1bTelemetryLogger;
    @Nullable
    private final Phase2aTelemetryLogger phase2aTelemetryLogger;
    @Nullable
    private final Phase2bTelemetryLogger phase2bTelemetryLogger;
    @Nullable
    private final Phase3aTelemetryLogger phase3aTelemetryLogger;
    @Nullable
    private volatile Phase3cTelemetryLogger phase3cTelemetryLogger;
    @Nullable
    private volatile ExperimentalPhysicalRollController physicalRollController;
    private final Map<UUID, TrainSlot> slots = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> trainToConsist = new ConcurrentHashMap<>();
    private final Map<UUID, List<UUID>> consistMembers = new ConcurrentHashMap<>();
    private final AtomicLong cmdIdGenerator = new AtomicLong(1L);

    private volatile ControlMode controlMode = ControlMode.HSR_PROTECTION;
    @Nullable
    private volatile UUID telemetryTargetTrainId;
    private boolean registered;

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger
    ) {
        this(envelopeController, telemetryLogger, null, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger
    ) {
        this(envelopeController, telemetryLogger, phase0bTelemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger,
            @Nullable Phase1aTelemetryLogger phase1aTelemetryLogger
    ) {
        this(envelopeController, telemetryLogger, phase0bTelemetryLogger, phase1aTelemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger,
            @Nullable Phase1aTelemetryLogger phase1aTelemetryLogger,
            @Nullable Phase1bTelemetryLogger phase1bTelemetryLogger
    ) {
        this(envelopeController, telemetryLogger, phase0bTelemetryLogger, phase1aTelemetryLogger, phase1bTelemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger,
            @Nullable Phase1aTelemetryLogger phase1aTelemetryLogger,
            @Nullable Phase1bTelemetryLogger phase1bTelemetryLogger,
            @Nullable Phase2aTelemetryLogger phase2aTelemetryLogger
    ) {
        this(envelopeController, telemetryLogger, phase0bTelemetryLogger, phase1aTelemetryLogger, phase1bTelemetryLogger, phase2aTelemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger,
            @Nullable Phase1aTelemetryLogger phase1aTelemetryLogger,
            @Nullable Phase1bTelemetryLogger phase1bTelemetryLogger,
            @Nullable Phase2aTelemetryLogger phase2aTelemetryLogger,
            @Nullable Phase2bTelemetryLogger phase2bTelemetryLogger
    ) {
        this(envelopeController, telemetryLogger, phase0bTelemetryLogger, phase1aTelemetryLogger, phase1bTelemetryLogger, phase2aTelemetryLogger, phase2bTelemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger,
            @Nullable Phase1aTelemetryLogger phase1aTelemetryLogger,
            @Nullable Phase1bTelemetryLogger phase1bTelemetryLogger,
            @Nullable Phase2aTelemetryLogger phase2aTelemetryLogger,
            @Nullable Phase2bTelemetryLogger phase2bTelemetryLogger,
            @Nullable Phase3aTelemetryLogger phase3aTelemetryLogger
    ) {
        this.envelopeController = Objects.requireNonNull(envelopeController, "envelopeController");
        this.telemetryLogger = Objects.requireNonNull(telemetryLogger, "telemetryLogger");
        this.phase0bTelemetryLogger = phase0bTelemetryLogger;
        this.phase1aTelemetryLogger = phase1aTelemetryLogger;
        this.phase1bTelemetryLogger = phase1bTelemetryLogger;
        this.phase2aTelemetryLogger = phase2aTelemetryLogger;
        this.phase2bTelemetryLogger = phase2bTelemetryLogger;
        this.phase3aTelemetryLogger = phase3aTelemetryLogger;
    }

    public void attachPhase3cComponents(
            @Nullable Phase3cTelemetryLogger logger,
            @Nullable ExperimentalPhysicalRollController rollController
    ) {
        this.phase3cTelemetryLogger = logger;
        this.physicalRollController = rollController;
    }

    /**
     * Registers {@link ForgeSablePrePhysicsTickEvent} listeners (HIGH and LOW) on {@link NeoForge#EVENT_BUS}.
     */
    public void registerEventListeners() {
        if (registered) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, this::onPrePhysicsTickHigh);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOW, this::onPrePhysicsTickLow);
        registered = true;
    }

    /**
     * Registers this bridge as a Loconautics {@link CartStateStore} (call during {@code FMLCommonSetupEvent}).
     */
    public void registerCartLifecycleListener() {
        CartLifecycle.register(this);
        CreateBulletTrain.LOGGER.info("[Phase0A] Registered TrainPhysicsBridge with Loconautics CartLifecycle");
    }

    public ControlMode getControlMode() {
        return controlMode;
    }

    public void setControlMode(ControlMode mode) {
        this.controlMode = Objects.requireNonNull(mode, "mode");
    }

    public void setTelemetryTargetTrain(@Nullable UUID trainId) {
        this.telemetryTargetTrainId = trainId;
    }

    @Nullable
    public UUID getTelemetryTargetTrain() {
        return telemetryTargetTrainId;
    }

    public long nextCommandId() {
        return cmdIdGenerator.getAndIncrement();
    }

    public long getLiveGeneration(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? 1L : slot.liveGeneration;
    }

    public long getControllerGeneration(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? 1L : slot.controllerGeneration;
    }

    public boolean isGenerationReestablishRequired(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot != null && slot.generationReestablishRequired;
    }

    public CommandStatus getLastCommandStatus(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? CommandStatus.MISS : slot.lastStatus;
    }

    public double getLastMeasuredSpeedBps(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? 0.0 : slot.lastMeasuredSpeedBps;
    }

    /**
     * Returns the signed Loconautics driver target speed (blocks/s along {@code +railTangent})
     * captured at {@code HIGH} priority BEFORE HSR bypass overwrites {@code train.targetSpeed}.
     */
    public double getRawDriverTargetSpeedBps(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? 0.0 : slot.rawDriverTargetSpeedBps;
    }

    public boolean isRawDriverPowered(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot != null && slot.rawDriverPowered;
    }

    /**
     * Test fault injection hook (Phase 0A §2.4): drops main-thread command submissions for {@code ticks} ticks
     * so the physics boundary experiences {@code EXPIRED} / {@code MISS}.
     */
    public void injectCommandDrop(UUID trainId, int ticks) {
        if (ticks <= 0) {
            return;
        }
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.dropRemainingTicks += ticks;
    }

    /**
     * Test fault injection hook (Phase 0A §2.4): increments live {@code carriageGeneration},
     * forcing {@code GEN_MISMATCH} until explicitly re-established via {@link #reestablishGeneration}.
     */
    public long bumpCarriageGeneration(UUID trainId) {
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.liveGeneration++;
        slot.generationReestablishRequired = true;
        slot.manualGenBumpPending = true;
        slot.genMismatchObservedSinceBump = false;
        envelopeController.latchGenerationLockout(trainId);
        return slot.liveGeneration;
    }

    /**
     * Explicitly re-establishes {@code controllerGeneration = liveGeneration} after a generation change.
     * Succeeds only when the train is stopped and on-track; restart still remains locked in
     * {@link ProtectionEnvelopeController} until forward permit is also valid and stabilized.
     */
    public boolean reestablishGeneration(UUID trainId, boolean isStopped, boolean isDerailed) {
        TrainSlot slot = slots.get(trainId);
        if (slot == null) {
            return false;
        }
        if (!isStopped || isDerailed) {
            return false;
        }
        slot.controllerGeneration = slot.liveGeneration;
        slot.generationReestablishRequired = false;
        slot.manualGenBumpPending = false;
        slot.genMismatchObservedSinceBump = false;
        return true;
    }

    /**
     * Queues a one-shot initial speed injection to be executed safely inside {@link ForgeSablePrePhysicsTickEvent}.
     */
    public void queueInitialSpeedBps(UUID trainId, double speedBps) {
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.pendingLaunchSpeedBps = speedBps;
    }

    /**
     * Enables or disables a virtual test-bench throttle request (strictly overridden by HSR HIGH bypass
     * whenever HSR suppresses traction or activates braking/fail-safe; never applied in UNCONTROLLED/VANILLA_BRAKE).
     */
    public void setTestDriveSpeedBps(UUID trainId, @Nullable Double speedBps) {
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.testDriveSpeedBps = speedBps;
    }

    @Nullable
    public Double getTestDriveSpeedBps(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? null : slot.testDriveSpeedBps;
    }

    /**
     * Simulates an external Loconautics / Create: Diesel Generators throttle pushing raw {@code targetSpeed}
     * WITHOUT pre-clamping, allowing live verification of Stage 3A 2-stage {@code NON_ELECTRIFIED} protection
     * (Stage 1 smooth ceiling clamp + Stage 2 unconditional {@code hsrIntervening} + {@code b_min = 6.0}).
     */
    public void setRawExternalDriveSpeedBps(UUID trainId, @Nullable Double speedBps) {
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.rawExternalDriveSpeedBps = speedBps;
    }

    @Nullable
    public Double getRawExternalDriveSpeedBps(UUID trainId) {
        TrainSlot slot = slots.get(trainId);
        return slot == null ? null : slot.rawExternalDriveSpeedBps;
    }

    /**
     * Verifies multi-car consist structural identity &amp; coupling topology on the main thread
     * (Phase 1 Stage 1A). Detects live knuckle coupling/decoupling and Sable split/merge even when
     * {@code CartEvent.SPLIT}/{@code MERGED} do not fire, immediately incrementing {@code liveGeneration}.
     */
    public void verifyConsistIdentity(
            TrainConsistSnapshot consist,
            boolean isStopped,
            boolean forwardPermitValid
    ) {
        UUID consistId = consist.consistId();
        TrainSlot slot = slots.computeIfAbsent(consistId, TrainSlot::new);
        slot.leadTrainId = consist.leadCar().trainId();

        List<UUID> memberIds = consist.travelOrderTrainIds();
        List<UUID> previousMembers = consistMembers.put(consistId, memberIds);
        if (previousMembers != null) {
            for (UUID oldMember : previousMembers) {
                if (!memberIds.contains(oldMember)) {
                    trainToConsist.remove(oldMember, consistId);
                }
            }
        }
        for (UUID memberId : memberIds) {
            trainToConsist.put(memberId, consistId);
        }

        // Update single-car structural fingerprint from lead car for backward compatibility
        TrainConsistSnapshot.CarSnapshot lead = consist.leadCar();
        StructuralFingerprint leadFp = new StructuralFingerprint(
                lead.trainId(),
                consist.dimension(),
                lead.subLevelId(),
                lead.runtimeId()
        );
        if (slot.fingerprint == null) {
            slot.fingerprint = leadFp;
        } else if (!consist.isMultiCar() && !slot.fingerprint.equals(leadFp)) {
            slot.fingerprint = leadFp;
        }

        String currentTopo = consist.topologyFingerprint();
        if (slot.consistTopologyFingerprint == null) {
            slot.consistTopologyFingerprint = currentTopo;
            refreshCarFingerprints(slot, consist);
        } else if (!slot.consistTopologyFingerprint.equals(currentTopo)) {
            slot.consistTopologyFingerprint = currentTopo;
            refreshCarFingerprints(slot, consist);
            slot.liveGeneration++;
            slot.generationReestablishRequired = true;
            slot.genMismatchObservedSinceBump = false;
            envelopeController.latchGenerationLockout(consistId);
            CreateBulletTrain.LOGGER.info(
                    "[Phase1A] Consist topology changed for consist {} ({} car(s)) -> liveGeneration={}",
                    consistId,
                    consist.carCount(),
                    slot.liveGeneration
            );
        } else if (slot.carFingerprints.isEmpty()) {
            refreshCarFingerprints(slot, consist);
        }

        if (slot.generationReestablishRequired
                && !slot.manualGenBumpPending
                && slot.genMismatchObservedSinceBump
                && isStopped
                && !consist.anyDerailed()
                && forwardPermitValid) {
            slot.controllerGeneration = slot.liveGeneration;
            slot.generationReestablishRequired = false;
            slot.genMismatchObservedSinceBump = false;
        }
    }

    private static void refreshCarFingerprints(TrainSlot slot, TrainConsistSnapshot consist) {
        slot.carFingerprints.clear();
        for (TrainConsistSnapshot.CarSnapshot car : consist.canonicalCars()) {
            slot.carFingerprints.put(
                    car.trainId(),
                    new StructuralFingerprint(car.trainId(), consist.dimension(), car.subLevelId(), car.runtimeId())
            );
        }
    }

    /**
     * Verifies structural identity {@code (trainId, dim, subLevelId, runtimeId)} on the main thread
     * and increments {@code liveGeneration} if changed. Also handles automatic re-establishment for
     * natural (non-injected) lifecycle transitions once safely stopped with valid permit.
     */
    public void verifyStructuralIdentity(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            boolean isStopped,
            boolean isDerailed,
            boolean forwardPermitValid
    ) {
        UUID trainId = train.id();
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        UUID subLevelId = train.car() != null ? train.car().subLevelId() : null;
        int runtimeId = subLevel != null ? subLevel.getRuntimeId() : -1;
        StructuralFingerprint current = new StructuralFingerprint(
                trainId,
                train.level().dimension(),
                subLevelId,
                runtimeId
        );

        if (slot.fingerprint == null) {
            slot.fingerprint = current;
        } else if (!slot.fingerprint.equals(current)) {
            slot.fingerprint = current;
            slot.liveGeneration++;
            slot.generationReestablishRequired = true;
            slot.genMismatchObservedSinceBump = false;
            envelopeController.latchGenerationLockout(trainId);
            CreateBulletTrain.LOGGER.info(
                    "[Phase0A] Structural identity changed for train {} -> liveGeneration={}",
                    trainId,
                    slot.liveGeneration
            );
        }

        // Natural (non-injected) lifecycle transitions can re-establish once GEN_MISMATCH was enforced,
        // the train is safely stopped on rails, and forward permit is valid.
        if (slot.generationReestablishRequired
                && !slot.manualGenBumpPending
                && slot.genMismatchObservedSinceBump
                && isStopped
                && !isDerailed
                && forwardPermitValid) {
            slot.controllerGeneration = slot.liveGeneration;
            slot.generationReestablishRequired = false;
            slot.genMismatchObservedSinceBump = false;
        }
    }

    /**
     * Main-thread command submission called exclusively from {@code LevelTickEvent.Post}.
     * NEVER touches Sable physics directly.
     */
    public void submitCommand(UUID trainId, PhysicsCommand command, ObservationContext obs) {
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        // Always refresh observation metadata for telemetry (unless command is dropped, in which case
        // we still update live permit/chunk telemetry while withholding the new PhysicsCommand so
        // the physics boundary observes EXPIRED/MISS with the stale command's obs_tick/cmd_id).
        if (slot.dropRemainingTicks > 0) {
            slot.dropRemainingTicks--;
            return;
        }
        slot.latestCommand = command;
        slot.latestObs = obs;
    }

    /**
     * Shifts cached {@link ObservationContext} coordinates when a new run resets {@code tip_s} origin to zero.
     */
    public void shiftObservationOrigin(UUID trainId, double subtractedShift) {
        TrainSlot slot = slots.get(trainId);
        if (slot == null || slot.latestObs == null) {
            return;
        }
        ObservationContext prev = slot.latestObs;
        slot.latestObs = new ObservationContext(
                prev.obsTick(),
                prev.obsTipS() - subtractedShift,
                prev.permitEndS() - subtractedShift,
                prev.envV(),
                prev.effectiveLoadedChunks(),
                prev.obsBodyPos(),
                prev.travelDir(),
                prev.hasObsBodyPos(),
                prev.travelSign(),
                prev.phase0b(),
                prev.phase1a(),
                prev.phase1b(),
                prev.phase2a(),
                prev.phase2b()
        );
    }

    public void removeTrain(UUID trainId) {
        slots.remove(trainId);
        List<UUID> members = consistMembers.remove(trainId);
        if (members != null) {
            for (UUID memberId : members) {
                trainToConsist.remove(memberId, trainId);
            }
        }
        trainToConsist.remove(trainId, trainId);
    }

    public void clearAll() {
        slots.clear();
        trainToConsist.clear();
        consistMembers.clear();
    }

    // -------------------------------------------------------------------------
    // Loconautics CartStateStore implementation (verified public lifecycle hook)
    // -------------------------------------------------------------------------

    @Override
    public void forget(SableTrain train, UUID subLevelId, CartEvent event) {
        UUID trainId = train != null ? train.id() : null;
        if (trainId == null && subLevelId != null) {
            SableTrain bySub = SableTrainRegistry.bySubLevel(subLevelId);
            if (bySub != null) {
                trainId = bySub.id();
            }
        }
        if (trainId == null) {
            return;
        }
        UUID consistId = trainToConsist.getOrDefault(trainId, trainId);
        if (event == CartEvent.REMOVED) {
            List<UUID> members = consistMembers.get(consistId);
            if (members != null && members.size() > 1) {
                // One car removed from a multi-car consist: immediately trip fail-safe on the consist
                TrainSlot slot = slots.computeIfAbsent(consistId, TrainSlot::new);
                slot.liveGeneration++;
                slot.generationReestablishRequired = true;
                slot.genMismatchObservedSinceBump = false;
                envelopeController.latchGenerationLockout(consistId);
                trainToConsist.remove(trainId);
                return;
            }
            removeTrain(consistId);
            envelopeController.removeTrain(consistId);
            return;
        }
        TrainSlot slot = slots.computeIfAbsent(consistId, TrainSlot::new);
        slot.liveGeneration++;
        slot.generationReestablishRequired = true;
        slot.genMismatchObservedSinceBump = false;
        envelopeController.latchGenerationLockout(consistId);
        CreateBulletTrain.LOGGER.info(
                "[Phase0A] CartLifecycle event {} for train {} (consist {}) -> liveGeneration={}",
                event,
                trainId,
                consistId,
                slot.liveGeneration
        );
    }

    @Override
    public void retain(Set<UUID> trainIds, Set<UUID> subLevelIds) {
        slots.keySet().removeIf(id -> !trainIds.contains(id));
        trainToConsist.keySet().removeIf(id -> !trainIds.contains(id));
        consistMembers.keySet().removeIf(id -> !trainIds.contains(id));
    }

    @Override
    public String describe(UUID trainId, UUID subLevelId) {
        UUID consistId = trainId != null ? trainToConsist.getOrDefault(trainId, trainId) : null;
        TrainSlot slot = consistId != null ? slots.get(consistId) : null;
        if (slot == null) {
            return "bullet_train:untracked";
        }
        return "bullet_train:liveGen=" + slot.liveGeneration
                + ",ctrlGen=" + slot.controllerGeneration
                + ",status=" + slot.lastStatus;
    }

    // -------------------------------------------------------------------------
    // Physics Boundary Hook A: ForgeSablePrePhysicsTickEvent (EventPriority.HIGH)
    // Runs BEFORE Loconautics SableTrainDriver#onPhysicsTick (EventPriority.NORMAL)
    // -------------------------------------------------------------------------

    private record CarPhysicsEntry(
            SableTrain train,
            ServerSubLevel subLevel,
            @Nullable RigidBodyHandle handle
    ) {
    }

    private Map<UUID, List<CarPhysicsEntry>> groupConsistsInLevel(
            ServerLevel level,
            ServerSubLevelContainer container
    ) {
        Map<UUID, List<CarPhysicsEntry>> groups = new LinkedHashMap<>();
        List<SableTrain> liveTrains = new ArrayList<>();
        for (SableTrain train : SableTrainRegistry.all()) {
            if (train.level() == level && !train.isGhost()) {
                liveTrains.add(train);
            }
        }
        if (liveTrains.isEmpty()) {
            return groups;
        }
        liveTrains.sort(Comparator.comparing(SableTrain::id));

        Map<UUID, Map<UUID, CarPhysicsEntry>> groupedByTrainId = new LinkedHashMap<>();
        for (SableTrain train : liveTrains) {
            ServerSubLevel subLevel = resolveSubLevel(container, train);
            if (subLevel == null) {
                continue;
            }
            UUID consistId = resolveConsistIdForPhysics(level, train);
            groupedByTrainId.computeIfAbsent(consistId, k -> new LinkedHashMap<>())
                    .put(train.id(), new CarPhysicsEntry(train, subLevel, RigidBodyHandle.of(subLevel)));
        }

        // Order each consist strictly in physical front-to-rear chain order (B-04) so chainRefDir
        // propagates cleanly across >90 deg curves without inverting rear car impulses.
        for (Map.Entry<UUID, Map<UUID, CarPhysicsEntry>> e : groupedByTrainId.entrySet()) {
            UUID consistId = e.getKey();
            Map<UUID, CarPhysicsEntry> byId = e.getValue();
            if (byId.size() <= 1) {
                groups.put(consistId, new ArrayList<>(byId.values()));
                continue;
            }
            List<CarPhysicsEntry> ordered = new ArrayList<>(byId.size());
            List<UUID> knownTravelOrder = consistMembers.get(consistId);
            if (knownTravelOrder != null && !knownTravelOrder.isEmpty()) {
                for (UUID memberId : knownTravelOrder) {
                    CarPhysicsEntry entry = byId.remove(memberId);
                    if (entry != null) {
                        ordered.add(entry);
                    }
                }
            } else {
                CarPhysicsEntry first = byId.values().iterator().next();
                SableTrain.Car firstCar = first.train().car();
                if (firstCar != null && firstCar.subLevelId() != null) {
                    List<UUID> chainSubs = TrainConsist.orderedChainThisTick(level, firstCar.subLevelId());
                    if (chainSubs != null && chainSubs.size() > 1) {
                        TrainSlot slot = slots.get(consistId);
                        UUID preferredLead = slot != null ? slot.leadTrainId : null;
                        List<CarPhysicsEntry> chainEntries = new ArrayList<>(chainSubs.size());
                        for (UUID subId : chainSubs) {
                            SableTrain member = SableTrainRegistry.bySubLevel(subId);
                            if (member != null) {
                                CarPhysicsEntry entry = byId.remove(member.id());
                                if (entry != null) {
                                    chainEntries.add(entry);
                                }
                            }
                        }
                        if (preferredLead != null && chainEntries.size() > 1
                                && preferredLead.equals(chainEntries.get(chainEntries.size() - 1).train().id())) {
                            java.util.Collections.reverse(chainEntries);
                        }
                        ordered.addAll(chainEntries);
                    }
                }
            }
            if (!byId.isEmpty()) {
                ordered.addAll(byId.values());
            }
            groups.put(consistId, ordered);
        }
        return groups;
    }

    private UUID resolveConsistIdForPhysics(ServerLevel level, SableTrain train) {
        SableTrain.Car car = train.car();
        if (car != null && car.subLevelId() != null) {
            List<UUID> chain = TrainConsist.orderedChainThisTick(level, car.subLevelId());
            if (chain != null && !chain.isEmpty()) {
                if (chain.size() == 1) {
                    return train.id();
                }
                UUID minId = train.id();
                for (UUID subId : chain) {
                    SableTrain member = SableTrainRegistry.bySubLevel(subId);
                    if (member != null && !member.isGhost() && member.id().compareTo(minId) < 0) {
                        minId = member.id();
                    }
                }
                return minId;
            }
        }
        UUID mapped = trainToConsist.get(train.id());
        if (mapped != null) {
            return mapped;
        }
        return train.id();
    }

    private static CarPhysicsEntry selectLeadCar(List<CarPhysicsEntry> members, @Nullable UUID preferredLeadId) {
        if (preferredLeadId != null) {
            for (CarPhysicsEntry entry : members) {
                if (preferredLeadId.equals(entry.train().id())) {
                    return entry;
                }
            }
        }
        return members.get(0);
    }

    private void onPrePhysicsTickHigh(ForgeSablePrePhysicsTickEvent event) {
        SubLevelPhysicsSystem system = event.getPhysicsSystem();
        ServerLevel level = system.getLevel();
        if (level == null || SableTrainRegistry.isEmpty()) {
            return;
        }
        MinecraftServer server = level.getServer();
        long applyTick = server.getTickCount();
        int substepCount = Math.max(1, system.getConfig().substepsPerTick);
        int substepIdx = Mth.clamp((int) Math.round(system.getPartialPhysicsTick() * substepCount) - 1, 0, substepCount - 1);

        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }

        ControlMode mode = this.controlMode;
        Map<UUID, List<CarPhysicsEntry>> consists = groupConsistsInLevel(level, container);

        for (Map.Entry<UUID, List<CarPhysicsEntry>> group : consists.entrySet()) {
            UUID consistId = group.getKey();
            List<CarPhysicsEntry> members = group.getValue();
            if (members.isEmpty()) {
                continue;
            }

            TrainSlot slot = slots.computeIfAbsent(consistId, TrainSlot::new);
            CarPhysicsEntry lead = selectLeadCar(members, slot.leadTrainId);
            verifyConsistFingerprintsInPhysicsBoundary(consistId, members, slot);

            PhysicsCommand cmd = slot.latestCommand;
            CommandStatus status = classifyCommand(cmd, applyTick, slot.liveGeneration);
            slot.lastStatus = status;

            if (status == CommandStatus.GEN_MISMATCH) {
                slot.genMismatchObservedSinceBump = true;
            }

            boolean failSafe = (status != CommandStatus.OK);
            boolean hsrIntervening = false;
            double effectiveBrake = 0.0;

            if (mode == ControlMode.HSR_PROTECTION) {
                if (failSafe) {
                    hsrIntervening = true;
                    effectiveBrake = Phase0aConfig.bMin();
                } else {
                    hsrIntervening = cmd.allowedTraction() <= 0.0 || cmd.brakeAccel() > 0.0;
                    effectiveBrake = Math.max(0.0, cmd.brakeAccel());
                }
            }

            // Capture Loconautics driver intent on substep 0 BEFORE HSR HIGH bypass zeroes targetSpeed/powered
            if (substepIdx == 0) {
                boolean anyPowered = false;
                double leadTargetBps = 0.0;
                if (lead.train().isPowered()) {
                    anyPowered = true;
                    leadTargetBps = lead.train().targetSpeed() * 20.0;
                } else {
                    Vector3d leadTan = hasLiveCarriage(lead.train()) ? SableTrainDriver.railTangent(lead.train().car()) : null;
                    for (CarPhysicsEntry entry : members) {
                        if (entry.train().isPowered()) {
                            anyPowered = true;
                            double carTarget = entry.train().targetSpeed() * 20.0;
                            if (leadTan != null && leadTan.lengthSquared() > 1.0e-9 && hasLiveCarriage(entry.train())) {
                                Vector3d carTan = SableTrainDriver.railTangent(entry.train().car());
                                if (carTan != null && carTan.lengthSquared() > 1.0e-9 && carTan.dot(leadTan) < 0.0) {
                                    carTarget = -carTarget;
                                }
                            }
                            leadTargetBps = carTarget;
                            break;
                        }
                    }
                }
                slot.rawDriverPowered = anyPowered;
                slot.rawDriverTargetSpeedBps = leadTargetBps;
            }

            // Optional test-bench virtual throttle (only in HSR_PROTECTION; strictly overridden by HIGH bypass below)
            if (mode == ControlMode.HSR_PROTECTION && slot.testDriveSpeedBps != null) {
                double driveBps = slot.testDriveSpeedBps;
                if (slot.latestObs != null && slot.latestObs.phase1b() != null) {
                    double dynLim = slot.latestObs.phase1b().effectiveSpeedLimitBps();
                    if (Double.isFinite(dynLim) && dynLim > 0.0) {
                        driveBps = Math.min(driveBps, dynLim);
                    }
                }
                Vector3d refDir = resolveReferenceTravelDir(lead, slot.latestObs);
                Vector3d chainRef = refDir != null ? new Vector3d(refDir) : null;
                for (CarPhysicsEntry entry : members) {
                    SableTrain carTrain = entry.train();
                    Vector3d aligned = resolveAlignedCarAxis(carTrain, chainRef, new Vector3d());
                    if (aligned != null && aligned.lengthSquared() > 1.0e-9) {
                        chainRef = aligned;
                    }
                    double tanSign = computeTangentSignAlongDir(carTrain, chainRef != null ? chainRef : refDir, slot.latestObs);
                    carTrain.setPowered(true);
                    carTrain.setBraked(false);
                    carTrain.setServoBrake(false);
                    carTrain.setTargetSpeed((driveBps * tanSign) / 20.0);
                }
                if (substepIdx == 0) {
                    slot.rawDriverPowered = true;
                    double leadSign = computeTangentSignAlongDir(lead.train(), refDir, slot.latestObs);
                    slot.rawDriverTargetSpeedBps = driveBps * leadSign;
                }
            }

            // Optional raw external-drive test throttle (simulates Create: Diesel Generators pushing uncapped targetSpeed)
            if (mode == ControlMode.HSR_PROTECTION && slot.rawExternalDriveSpeedBps != null) {
                double rawDriveBps = slot.rawExternalDriveSpeedBps;
                Vector3d refDir = resolveReferenceTravelDir(lead, slot.latestObs);
                Vector3d chainRef = refDir != null ? new Vector3d(refDir) : null;
                for (CarPhysicsEntry entry : members) {
                    SableTrain carTrain = entry.train();
                    Vector3d aligned = resolveAlignedCarAxis(carTrain, chainRef, new Vector3d());
                    if (aligned != null && aligned.lengthSquared() > 1.0e-9) {
                        chainRef = aligned;
                    }
                    double tanSign = computeTangentSignAlongDir(carTrain, chainRef != null ? chainRef : refDir, slot.latestObs);
                    carTrain.setPowered(true);
                    carTrain.setBraked(false);
                    carTrain.setServoBrake(false);
                    carTrain.setTargetSpeed((rawDriveBps * tanSign) / 20.0);
                }
                if (substepIdx == 0) {
                    slot.rawDriverPowered = true;
                    double leadSign = computeTangentSignAlongDir(lead.train(), refDir, slot.latestObs);
                    slot.rawDriverTargetSpeedBps = rawDriveBps * leadSign;
                }
            }

            // Handle one-shot test launch speed injection synchronously across ALL cars + GhostWheelBodies
            if (substepIdx == 0 && slot.pendingLaunchSpeedBps != null) {
                double launchBps = slot.pendingLaunchSpeedBps;
                slot.pendingLaunchSpeedBps = null;
                if (mode == ControlMode.HSR_PROTECTION && hsrIntervening) {
                    CreateBulletTrain.LOGGER.info(
                            "[Phase0A] Blocked set_speed({}) for consist {} (status={}, hsrIntervening=true)",
                            launchBps,
                            consistId,
                            status
                    );
                } else {
                    applyConsistInitialSpeedSafely(container, members, lead, launchBps, slot.latestObs);
                }
            }

            boolean loconauticsPoweredBeforeBypass = false;
            for (CarPhysicsEntry entry : members) {
                if (entry.train().isPowered()) {
                    loconauticsPoweredBeforeBypass = true;
                    break;
                }
            }

            // Stage 3A: 2-stage NON_ELECTRIFIED real-time substep overspeed guard!
            // Even if an external engine (Create: Diesel Generators, etc.) pushes speed above effectiveLimitBps
            // between main-thread ticks, Stage 2 escalates IMMEDIATELY inside this substep to hsrIntervening + b_min.
            boolean nonElectrifiedMode = mode == ControlMode.HSR_PROTECTION && !failSafe && cmd != null && cmd.nonElectrifiedMode();
            boolean nonElectrifiedClamped = false;
            if (nonElectrifiedMode && !hsrIntervening && Double.isFinite(cmd.nonElectrifiedClampLimitBps())) {
                double limitBps = cmd.nonElectrifiedClampLimitBps();
                double instSpeedBps = Math.max(Math.abs(lead.train().speed() * 20.0), slot.lastMeasuredSpeedBps);
                double hardMargin = Phase3Config.nonElectrifiedOverspeedBrakeMarginBps();
                if (instSpeedBps > limitBps + hardMargin) {
                    hsrIntervening = true;
                    effectiveBrake = Math.max(effectiveBrake, Phase0aConfig.bMin());
                } else if (instSpeedBps > limitBps) {
                    hsrIntervening = true;
                }
            }

            // Strict mode isolation (0A-T1), multi-car synchronous bypass (Stage 1A), and NON_ELECTRIFIED coexistence (Stage 3A):
            // Suppress ALL cars in the consist whenever hsrIntervening or CEE propulsion is active;
            // in NON_ELECTRIFIED normal drive, leave powered/braked UN-BYPASSED and optionally smooth-clamp targetSpeed.
            boolean highBypassActive = false;
            if (mode == ControlMode.HSR_PROTECTION && hsrIntervening) {
                highBypassActive = true;
                for (CarPhysicsEntry entry : members) {
                    SableTrain carTrain = entry.train();
                    carTrain.setPowered(false);
                    carTrain.setServoBrake(false);
                    carTrain.setTargetSpeed(0.0);
                    carTrain.setBraked(true);
                    carTrain.setBrakeScale(0.0);
                }
            } else if (mode == ControlMode.HSR_PROTECTION && !failSafe && cmd != null && cmd.ceePropulsionActive()) {
                highBypassActive = true;
                for (CarPhysicsEntry entry : members) {
                    SableTrain carTrain = entry.train();
                    carTrain.setPowered(false);
                    carTrain.setServoBrake(false);
                    carTrain.setTargetSpeed(0.0);
                    carTrain.setBraked(false);
                    carTrain.setBrakeScale(0.0);
                }
            } else if (nonElectrifiedMode) {
                // Lift Loconautics ManualDrive#curveTop (Create trainTurningTopSpeed = 14.0 b/s) on curves
                // for tilting / high-speed bogeys or canted tracks up to our computed safe curve/engine ceiling.
                double finiteLimitBps = Double.isFinite(cmd.nonElectrifiedClampLimitBps())
                        ? Math.max(0.0, cmd.nonElectrifiedClampLimitBps())
                        : Double.POSITIVE_INFINITY;
                if (cmd.nonElectrifiedCurveLiftBps() > 0.0) {
                    boolean anyCarOnCurve = false;
                    for (CarPhysicsEntry entry : members) {
                        SableTrain.Car c = entry.train().car();
                        if (c != null && c.carriage() != null && c.carriage().isOnCurve()) {
                            anyCarOnCurve = true;
                            break;
                        }
                    }
                    if (anyCarOnCurve) {
                        double liftTargetBpt = Math.min(cmd.nonElectrifiedCurveLiftBps(), finiteLimitBps) / 20.0;
                        for (CarPhysicsEntry entry : members) {
                            SableTrain carTrain = entry.train();
                            if (carTrain.isPowered()) {
                                double curTargetBpt = carTrain.targetSpeed();
                                double curAbsBpt = Math.abs(curTargetBpt);
                                if (curAbsBpt >= 1.0e-4 && liftTargetBpt > curAbsBpt + 1.0e-4) {
                                    carTrain.setTargetSpeed(Math.copySign(liftTargetBpt, curTargetBpt));
                                }
                            }
                        }
                    }
                }
                if (Phase3Config.nonElectrifiedTargetSpeedClamp() && Double.isFinite(finiteLimitBps)) {
                    // Stage 1 smooth ceiling clamp: preserves external engine drive while capping targetSpeed <= limitBps
                    double limitBpt = finiteLimitBps / 20.0;
                    for (CarPhysicsEntry entry : members) {
                        SableTrain carTrain = entry.train();
                        if (carTrain.isPowered()) {
                            double curTargetBpt = carTrain.targetSpeed();
                            if (Math.abs(curTargetBpt) > limitBpt) {
                                carTrain.setTargetSpeed(Math.copySign(limitBpt, curTargetBpt));
                                nonElectrifiedClamped = true;
                            }
                        }
                    }
                }
            }

            slot.activeSubstepPlan = new SubstepPlan(
                    applyTick,
                    substepIdx,
                    substepCount,
                    status,
                    cmd,
                    slot.latestObs,
                    hsrIntervening,
                    failSafe,
                    effectiveBrake,
                    loconauticsPoweredBeforeBypass,
                    highBypassActive,
                    nonElectrifiedClamped,
                    lead.train().id()
            );
        }
    }

    // -------------------------------------------------------------------------
    // Physics Boundary Hook B: ForgeSablePrePhysicsTickEvent (EventPriority.LOW)
    // Runs AFTER Loconautics SableTrainDriver#onPhysicsTick, BEFORE Rapier3D.step(dt)
    // -------------------------------------------------------------------------

    private void onPrePhysicsTickLow(ForgeSablePrePhysicsTickEvent event) {
        SubLevelPhysicsSystem system = event.getPhysicsSystem();
        ServerLevel level = system.getLevel();
        if (level == null || SableTrainRegistry.isEmpty()) {
            return;
        }
        long applyTick = level.getServer().getTickCount();
        int substepCount = Math.max(1, system.getConfig().substepsPerTick);
        int substepIdx = Mth.clamp((int) Math.round(system.getPartialPhysicsTick() * substepCount) - 1, 0, substepCount - 1);
        double dt = event.getTimeStep();
        if (dt <= 1.0e-9) {
            return;
        }

        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }

        ControlMode mode = this.controlMode;
        Map<UUID, List<CarPhysicsEntry>> consists = groupConsistsInLevel(level, container);

        for (Map.Entry<UUID, List<CarPhysicsEntry>> group : consists.entrySet()) {
            UUID consistId = group.getKey();
            List<CarPhysicsEntry> members = group.getValue();
            if (members.isEmpty()) {
                continue;
            }

            TrainSlot slot = slots.get(consistId);
            if (slot == null) {
                continue;
            }
            SubstepPlan plan = slot.activeSubstepPlan;
            if (plan == null || plan.applyTick() != applyTick || plan.substepIdx() != substepIdx) {
                continue;
            }

            // Duplicate-application guard: never apply impulse more than once per (consist, applyTick, substepIdx)
            if (slot.substepCounterTick != applyTick) {
                slot.substepCounterTick = applyTick;
                slot.substepsAppliedThisTick = 0;
                slot.duplicateSubstepsThisTick = 0;
            }
            if (slot.lastAppliedTick == applyTick && slot.lastAppliedSubstepIdx == substepIdx) {
                slot.duplicateSubstepsThisTick++;
                continue;
            }
            slot.lastAppliedTick = applyTick;
            slot.lastAppliedSubstepIdx = substepIdx;
            slot.substepsAppliedThisTick++;

            CarPhysicsEntry lead = selectLeadCar(members, plan.leadTrainId());
            if (lead.handle() == null) {
                continue;
            }

            Vector3d refTravelDir = resolveReferenceTravelDir(lead, plan.obs());

            // Measure mass-weighted consist velocity along aligned rail axes
            int count = members.size();
            Vector3d[] carRelVels = new Vector3d[count];
            Vector3d[] carAxes = new Vector3d[count];
            double sumMass = 0.0;
            double sumMassVel = 0.0;

            // Propagate tangent orientation along the consist chain so large curves (> 90 deg) never flip rear car axes
            Vector3d chainRefDir = refTravelDir != null ? new Vector3d(refTravelDir) : null;
            for (int i = 0; i < count; i++) {
                CarPhysicsEntry entry = members.get(i);
                RigidBodyHandle h = entry.handle();
                if (h == null) {
                    carRelVels[i] = new Vector3d();
                    carAxes[i] = chainRefDir != null ? new Vector3d(chainRefDir) : null;
                    continue;
                }
                Vector3d bodyVel = h.getLinearVelocity(new Vector3d());
                Vector3d railVel = hasLiveCarriage(entry.train())
                        ? SableTrainDriver.railVelocityUnder(entry.subLevel(), entry.train().car())
                        : new Vector3d();
                Vector3d relVel = new Vector3d(bodyVel).sub(railVel);
                Vector3d axis = resolveAlignedCarAxis(entry.train(), chainRefDir, relVel);
                if (axis != null && axis.lengthSquared() > 1.0e-9) {
                    chainRefDir = axis;
                }

                carRelVels[i] = relVel;
                carAxes[i] = axis;

                double carMass = resolveTotalTrainMass(container, entry.subLevel());
                double vAlong = axis != null ? relVel.dot(axis) : relVel.length();
                sumMass += carMass;
                sumMassVel += carMass * vAlong;
            }

            double vConsistAlongDir = sumMass > 0.0 ? (sumMassVel / sumMass) : 0.0;
            double speedBps = Math.abs(vConsistAlongDir);
            slot.lastMeasuredSpeedBps = speedBps;

            double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
            boolean isStopped = speedBps <= stopThreshold;

            double appliedTraction = 0.0;
            double appliedBrake = 0.0;

            if (mode == ControlMode.HSR_PROTECTION) {
                if (plan.failSafe()) {
                    envelopeController.notifyFailSafeEvent(consistId, isStopped);
                }

                if (plan.hsrIntervening()) {
                    appliedTraction = 0.0;
                    double targetBrake = plan.effectiveBrakeAccel();
                    if (targetBrake > 0.0) {
                        appliedBrake = targetBrake;
                        // Relaxed < 0.15 b/s low-speed clamp is strictly confined to ATO final-20m positioning
                        // when NOT in fail-safe; protective/EB/lockout braking keeps strict Phase 1A clamp.
                        boolean relaxAtoClamp = !plan.failSafe()
                                && plan.command() != null
                                && plan.command().atoFinalApproachActive();
                        applyConsistBrakingOrHoldingImpulse(
                                container, members, carRelVels, carAxes, vConsistAlongDir, speedBps,
                                targetBrake, dt, isStopped, relaxAtoClamp
                        );
                    }
                } else if (plan.command() != null && plan.command().ceePropulsionActive()) {
                    // Phase 0B/1A/2B CEE electric propulsion: uniform dv_world across ALL cars + ALL GhostWheelBodies
                    double cmdAccel = Math.max(0.0, plan.command().ceeTractionAccelBps2());
                    double aeroDrag = (speedBps > 2.0 && !isStopped)
                            ? Math.max(0.0, plan.command().aeroDragAccelBps2())
                            : 0.0;
                    double netAccel = cmdAccel - aeroDrag;
                    if (netAccel >= 0.0) {
                        applyConsistTractionImpulse(
                                container, members, carAxes, vConsistAlongDir, netAccel, dt
                        );
                    } else {
                        applyConsistAeroDragImpulse(
                                container, members, carAxes, vConsistAlongDir, speedBps, -netAccel, dt
                        );
                    }
                    appliedTraction = cmdAccel;
                    appliedBrake = 0.0;
                } else if (plan.command() != null) {
                    // Normal HSR_PROTECTION cruise or coasting; apply quadratic Davis aero drag uniformly when moving
                    appliedTraction = plan.wasLoconauticsPowered() ? plan.command().allowedTraction() : 0.0;
                    appliedBrake = 0.0;
                    double aeroDrag = (speedBps > 2.0 && !isStopped)
                            ? Math.max(0.0, plan.command().aeroDragAccelBps2())
                            : 0.0;
                    if (aeroDrag > 1.0e-5) {
                        applyConsistAeroDragImpulse(
                                container, members, carAxes, vConsistAlongDir, speedBps, aeroDrag, dt
                        );
                    }
                }
            }
            // In UNCONTROLLED and VANILLA_BRAKE: zero impulse applied, appliedTraction = 0.0, appliedBrake = 0.0

            // Compute realized deceleration across full 1-tick (0.05 s) step on final substep
            double effectiveDecelBps2 = 0.0;
            boolean isFinalSubstep = substepIdx >= substepCount - 1;
            if (isFinalSubstep) {
                if (slot.lastTickEndTick == applyTick - 1L) {
                    effectiveDecelBps2 = (slot.lastTickEndSpeedBps - speedBps) / 0.05;
                }
                slot.lastTickEndSpeedBps = speedBps;
                slot.lastTickEndTick = applyTick;
            }

            // Record telemetry ONCE per consist aligned 1:1 with the applied PhysicsCommand
            UUID target = this.telemetryTargetTrainId;
            boolean matchesTarget = target == null || target.equals(consistId);
            if (matchesTarget && telemetryLogger.isRecording()) {
                recordTelemetryRow(lead.subLevel(), plan, speedBps, appliedTraction, appliedBrake);
            }
            if (matchesTarget && isFinalSubstep && phase0bTelemetryLogger != null && phase0bTelemetryLogger.isRecording()) {
                recordPhase0bTelemetryRow(lead.subLevel(), plan, speedBps, appliedTraction, appliedBrake, effectiveDecelBps2);
            }
            if (matchesTarget && isFinalSubstep && phase1aTelemetryLogger != null && phase1aTelemetryLogger.isRecording()) {
                recordPhase1aTelemetryRow(lead.subLevel(), plan, speedBps, appliedTraction, appliedBrake, effectiveDecelBps2);
            }
            if (matchesTarget && isFinalSubstep && phase1bTelemetryLogger != null && phase1bTelemetryLogger.isRecording()) {
                recordPhase1bTelemetryRow(lead.subLevel(), plan, speedBps, appliedTraction, appliedBrake, effectiveDecelBps2);
            }
            if (matchesTarget && isFinalSubstep && phase2aTelemetryLogger != null && phase2aTelemetryLogger.isRecording()) {
                recordPhase2aTelemetryRow(
                        lead.subLevel(), plan, slot.substepsAppliedThisTick, slot.duplicateSubstepsThisTick,
                        speedBps, appliedTraction, appliedBrake, effectiveDecelBps2
                );
            }
            if (matchesTarget && isFinalSubstep && phase2bTelemetryLogger != null && phase2bTelemetryLogger.isRecording()) {
                recordPhase2bTelemetryRow(
                        lead.subLevel(), plan, slot.substepsAppliedThisTick, slot.duplicateSubstepsThisTick,
                        speedBps, appliedTraction, appliedBrake, effectiveDecelBps2
                );
            }
            // Stage 3C Path A: Optional experimental physical roll applied strictly at LOW physics boundary
            // (after SableTrainDriver#onPhysicsTick, before Rapier3D.step(dt); default OFF = clean PoseTweak reset)
            ExperimentalPhysicalRollController rollCtrl = this.physicalRollController;
            if (rollCtrl != null) {
                for (CarPhysicsEntry member : members) {
                    rollCtrl.onPhysicsBoundaryLow(member.subLevel(), member.train());
                }
            }

            if (matchesTarget && isFinalSubstep && phase3aTelemetryLogger != null && phase3aTelemetryLogger.isRecording()) {
                recordPhase3aTelemetryRow(
                        lead.subLevel(), plan, slot.substepsAppliedThisTick, slot.duplicateSubstepsThisTick,
                        speedBps, appliedTraction, appliedBrake, effectiveDecelBps2
                );
            }
            if (matchesTarget && isFinalSubstep && phase3cTelemetryLogger != null && phase3cTelemetryLogger.isRecording()) {
                recordPhase3cTelemetryRow(
                        members, lead.subLevel(), plan, slot.substepsAppliedThisTick, slot.duplicateSubstepsThisTick,
                        speedBps, appliedTraction, appliedBrake
                );
            }
        }
    }

    private double applyConsistTractionImpulse(
            ServerSubLevelContainer container,
            List<CarPhysicsEntry> members,
            Vector3d[] carAxes,
            double vConsistAlongDir,
            double accelBps2,
            double dt
    ) {
        if (accelBps2 <= 1.0e-9 || dt <= 1.0e-9) {
            return 0.0;
        }
        double maxSpeedCap = Phase0bConfig.maxSpeedCapBps();
        double desiredDv = accelBps2 * dt;
        double nextAlong = vConsistAlongDir + desiredDv;
        if (Math.abs(nextAlong) > maxSpeedCap) {
            double clampedNext = Math.copySign(maxSpeedCap, nextAlong);
            desiredDv = clampedNext - vConsistAlongDir;
            if (desiredDv <= 0.0) {
                return 0.0;
            }
        }
        if (desiredDv <= 1.0e-12) {
            return 0.0;
        }
        double newSpeedAlongDir = vConsistAlongDir + desiredDv;

        for (int i = 0; i < members.size(); i++) {
            CarPhysicsEntry entry = members.get(i);
            Vector3d axis = carAxes[i];
            if (entry.handle() == null || axis == null || axis.lengthSquared() <= 1.0e-12) {
                continue;
            }
            Vector3d dvWorld = new Vector3d(axis).mul(desiredDv);
            applyDeltaVelocityAsImpulse(entry.subLevel(), entry.handle(), dvWorld);
            for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(entry.subLevel().getUniqueId())) {
                SubLevel wheelRaw = container.getSubLevel(wheelId);
                if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                    RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                    if (wheelHandle != null) {
                        applyDeltaVelocityAsImpulse(wheelSub, wheelHandle, dvWorld);
                    }
                }
            }
            double tanSign = computeTangentSignAlongDir(entry.train(), axis, null);
            entry.train().setSpeed((newSpeedAlongDir * tanSign) / 20.0);
        }
        return Math.abs(desiredDv) / dt;
    }

    private void applyConsistAeroDragImpulse(
            ServerSubLevelContainer container,
            List<CarPhysicsEntry> members,
            Vector3d[] carAxes,
            double vConsistAlongDir,
            double speedBps,
            double aeroDecelBps2,
            double dt
    ) {
        if (aeroDecelBps2 <= 1.0e-9 || dt <= 1.0e-9 || speedBps <= 0.5) {
            return;
        }
        double clampedDecel = Math.min(aeroDecelBps2, Math.max(0.0, (speedBps - 0.5) / dt));
        if (clampedDecel <= 1.0e-9) {
            return;
        }
        double motionSign = vConsistAlongDir >= 0.0 ? 1.0 : -1.0;
        double dvScalar = -clampedDecel * dt * motionSign;
        for (int i = 0; i < members.size(); i++) {
            CarPhysicsEntry entry = members.get(i);
            Vector3d axis = carAxes[i];
            if (entry.handle() == null || axis == null || axis.lengthSquared() <= 1.0e-12) {
                continue;
            }
            Vector3d dvWorld = new Vector3d(axis).mul(dvScalar);
            applyDeltaVelocityAsImpulse(entry.subLevel(), entry.handle(), dvWorld);
            for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(entry.subLevel().getUniqueId())) {
                SubLevel wheelRaw = container.getSubLevel(wheelId);
                if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                    RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                    if (wheelHandle != null) {
                        applyDeltaVelocityAsImpulse(wheelSub, wheelHandle, dvWorld);
                    }
                }
            }
        }
    }

    private void applyConsistBrakingOrHoldingImpulse(
            ServerSubLevelContainer container,
            List<CarPhysicsEntry> members,
            Vector3d[] carRelVels,
            Vector3d[] carAxes,
            double vConsistAlongDir,
            double speedBps,
            double brakeAccel,
            double dt,
            boolean isStopped,
            boolean relaxAtoFinalClamp
    ) {
        // Uniform scalar velocity change along each car's aligned rail tangent during moving deceleration
        // (-> zero inter-car coupler shear). Once within near-standstill clamp range, damp each carriage AND
        // each GhostWheelBody's individual residual velocity so 6-car knuckle-coupler elastic accordion bounce
        // settles dead still to 0.000 b/s immediately.
        // Stage 2A rule: relaxed clamp (< 0.15 b/s) is strictly limited to ATO final-20m positioning;
        // protective/EB/lockout braking always retains the exact strict Phase 1A clamp Math.max(0.25, maxDv).
        double maxDv = brakeAccel * dt;
        boolean nearStandstillClamp = relaxAtoFinalClamp
                ? (speedBps <= Math.min(Phase2Config.atoFinalClampSpeedBps(), maxDv))
                : (isStopped || speedBps <= Math.max(0.25, maxDv));
        double uniformDvScalar = 0.0;
        if (!nearStandstillClamp) {
            double actualDecel = Math.min(brakeAccel, speedBps / dt);
            double motionSign = vConsistAlongDir >= 0.0 ? 1.0 : -1.0;
            uniformDvScalar = -actualDecel * dt * motionSign;
        }

        for (int i = 0; i < members.size(); i++) {
            CarPhysicsEntry entry = members.get(i);
            if (entry.handle() == null) {
                continue;
            }
            Vector3d axis = carAxes[i];
            Vector3d relVel = carRelVels[i];
            Vector3d dvWorld = null;

            if (!nearStandstillClamp) {
                if (axis != null && axis.lengthSquared() > 1.0e-12) {
                    dvWorld = new Vector3d(axis).mul(uniformDvScalar);
                } else if (relVel.lengthSquared() > 1.0e-12) {
                    double actualDecel = Math.min(brakeAccel, speedBps / dt);
                    dvWorld = new Vector3d(relVel).normalize().mul(-actualDecel * dt);
                }
            } else {
                // Near-standstill / holding clamp: damp each car's own residual velocity without reversing direction
                double carAlong = axis != null ? relVel.dot(axis) : 0.0;
                if (axis != null && Math.abs(carAlong) > 1.0e-6) {
                    double clampedDv = isStopped ? -carAlong : Mth.clamp(-carAlong, -maxDv, maxDv);
                    dvWorld = new Vector3d(axis).mul(clampedDv);
                } else if (relVel.lengthSquared() > 1.0e-12) {
                    dvWorld = new Vector3d(relVel).mul(-1.0);
                }
                if (Math.abs(entry.train().speed()) > 1.0e-6) {
                    entry.train().setSpeed(0.0);
                }
            }

            if (dvWorld != null && dvWorld.lengthSquared() > 1.0e-18) {
                applyDeltaVelocityAsImpulse(entry.subLevel(), entry.handle(), dvWorld);
            }
            for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(entry.subLevel().getUniqueId())) {
                SubLevel wheelRaw = container.getSubLevel(wheelId);
                if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                    RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                    if (wheelHandle != null) {
                        Vector3d wheelDv = dvWorld;
                        if (nearStandstillClamp && axis != null && axis.lengthSquared() > 1.0e-12) {
                            Vector3d wVel = wheelHandle.getLinearVelocity(new Vector3d());
                            double wAlong = wVel.dot(axis);
                            if (Math.abs(wAlong) > 1.0e-6) {
                                double clampedWDv = isStopped ? -wAlong : Mth.clamp(-wAlong, -maxDv, maxDv);
                                wheelDv = new Vector3d(axis).mul(clampedWDv);
                            } else {
                                wheelDv = null;
                            }
                        }
                        if (wheelDv != null && wheelDv.lengthSquared() > 1.0e-18) {
                            applyDeltaVelocityAsImpulse(wheelSub, wheelHandle, wheelDv);
                        }
                    }
                }
            }
        }
    }

    private static void applyDeltaVelocityAsImpulse(
            ServerSubLevel targetSub,
            RigidBodyHandle targetHandle,
            Vector3d dvWorld
    ) {
        double mass = resolveMass(targetSub);
        Vector3d impulseWorld = new Vector3d(dvWorld).mul(mass);
        if (impulseWorld.lengthSquared() <= 1.0e-18) {
            return;
        }
        Vector3d impulseLocal = new Quaterniond(targetSub.logicalPose().orientation())
                .conjugate()
                .transform(impulseWorld, new Vector3d());
        ForceTotal forceTotal = new ForceTotal();
        forceTotal.applyLinearImpulse(impulseLocal);
        targetHandle.applyForcesAndReset(forceTotal);
    }

    private void recordTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            double speedBps,
            double appliedTraction,
            double appliedBrake
    ) {
        PhysicsCommand cmd = plan.command();
        ObservationContext obs = plan.obs();

        long obsTick = obs != null ? obs.obsTick() : -1L;
        long cmdId = cmd != null ? cmd.cmdId() : -1L;
        long cmdGen = cmd != null ? cmd.carriageGeneration() : -1L;

        double tipS = 0.0;
        double permitEndS = 0.0;
        double dReady = 0.0;
        double envV = 0.0;
        int effectiveLoadedChunks = 0;

        if (obs != null) {
            tipS = obs.obsTipS();
            if (obs.hasObsBodyPos()) {
                Vector3d currPos = subLevel.logicalPose().position();
                double deltaProj = (currPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                        + (currPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                        + (currPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
                if (Double.isFinite(deltaProj)) {
                    tipS = obs.obsTipS() + deltaProj;
                }
            }
            permitEndS = obs.permitEndS();
            dReady = Math.max(0.0, permitEndS - tipS);
            envV = obs.envV();
            effectiveLoadedChunks = obs.effectiveLoadedChunks();
        }

        telemetryLogger.recordSubstep(
                obsTick,
                cmdId,
                cmdGen,
                plan.applyTick(),
                plan.substepIdx(),
                plan.substepCount(),
                plan.status(),
                speedBps,
                tipS,
                permitEndS,
                dReady,
                envV,
                appliedTraction,
                appliedBrake,
                effectiveLoadedChunks
        );
    }

    private void recordPhase0bTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase0bTelemetryLogger == null) {
            return;
        }
        PhysicsCommand cmd = plan.command();
        ObservationContext obs = plan.obs();
        Phase0bTickContext p0b = obs != null ? obs.phase0b() : null;

        long obsTick = obs != null ? obs.obsTick() : (plan.applyTick() - 1L);
        long cmdGen = cmd != null ? cmd.carriageGeneration() : -1L;

        double tipS = 0.0;
        double permitEndS = 0.0;
        int effectiveLoadedChunks = 0;
        if (obs != null) {
            tipS = obs.obsTipS();
            if (obs.hasObsBodyPos()) {
                Vector3d currPos = subLevel.logicalPose().position();
                double deltaProj = (currPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                        + (currPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                        + (currPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
                if (Double.isFinite(deltaProj)) {
                    tipS = obs.obsTipS() + deltaProj;
                }
            }
            permitEndS = obs.permitEndS();
            effectiveLoadedChunks = obs.effectiveLoadedChunks();
        }

        if (p0b != null) {
            phase0bTelemetryLogger.recordTick(
                    obsTick,
                    cmdGen,
                    p0b.circuitGen(),
                    p0b.resultGen(),
                    p0b.resultAgeTicks(),
                    p0b.resultValid(),
                    p0b.feederId(),
                    p0b.pantoConnected(),
                    p0b.bridgingDetected(),
                    p0b.mainThreadWaitNs(),
                    p0b.solverLatencyTicks(),
                    p0b.wireVoltageV(),
                    p0b.drawnCurrentA(),
                    p0b.regenInjectedW(),
                    p0b.regenAcceptedW(),
                    speedBps,
                    tipS,
                    permitEndS,
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    effectiveLoadedChunks,
                    p0b.baselineLoadedChunks(),
                    p0b.hsrAddedChunks(),
                    p0b.tier1EffectiveChunks(),
                    p0b.tier2EffectiveChunks(),
                    p0b.ceeSolveMs(),
                    p0b.tickMs(),
                    p0b.drawnPowerW(),
                    p0b.pantoState(),
                    p0b.benchTag()
            );
        } else {
            phase0bTelemetryLogger.recordTick(
                    obsTick,
                    cmdGen,
                    0L,
                    -1L,
                    -1,
                    false,
                    "NONE",
                    false,
                    false,
                    0L,
                    -1,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    speedBps,
                    tipS,
                    permitEndS,
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    effectiveLoadedChunks,
                    0,
                    0,
                    0,
                    0,
                    0.0,
                    0.0,
                    0.0,
                    CeeCircuitBridge.PantoState.DISCONNECTED,
                    "none"
            );
        }
    }

    private void recordPhase1aTelemetryRow(
            ServerSubLevel leadSubLevel,
            SubstepPlan plan,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase1aTelemetryLogger == null) {
            return;
        }
        PhysicsCommand cmd = plan.command();
        ObservationContext obs = plan.obs();
        Phase1aTickContext p1a = obs != null ? obs.phase1a() : null;

        long obsTick = obs != null ? obs.obsTick() : (plan.applyTick() - 1L);
        long cmdGen = cmd != null ? cmd.carriageGeneration() : -1L;

        double tipS = 0.0;
        double permitEndS = 0.0;
        int effectiveLoadedChunks = 0;
        if (obs != null) {
            tipS = obs.obsTipS();
            if (obs.hasObsBodyPos()) {
                Vector3d currPos = leadSubLevel.logicalPose().position();
                double deltaProj = (currPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                        + (currPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                        + (currPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
                if (Double.isFinite(deltaProj)) {
                    tipS = obs.obsTipS() + deltaProj;
                }
            }
            permitEndS = obs.permitEndS();
            effectiveLoadedChunks = obs.effectiveLoadedChunks();
        }

        if (p1a != null) {
            double tailS = tipS - p1a.consistLengthBlocks();
            phase1aTelemetryLogger.recordTick(
                    obsTick,
                    p1a.consistCars(),
                    cmdGen,
                    p1a.circuitGen(),
                    p1a.resultGen(),
                    p1a.resultAgeTicks(),
                    p1a.resultValid(),
                    p1a.panto1Feeder(),
                    p1a.panto1State(),
                    p1a.panto1Connected(),
                    p1a.panto2Feeder(),
                    p1a.panto2State(),
                    p1a.panto2Connected(),
                    p1a.breakerMode(),
                    p1a.tieBreakerClosed(),
                    p1a.hvEnergizedUnits(),
                    p1a.controlLinkActive(),
                    p1a.bridgingDetected(),
                    p1a.mainThreadWaitNs(),
                    p1a.solverLatencyTicks(),
                    p1a.wireVoltageV(),
                    p1a.drawnCurrentA(),
                    p1a.maxPantoCurrentA(),
                    p1a.drawnPowerW(),
                    speedBps,
                    tipS,
                    tailS,
                    permitEndS,
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    effectiveLoadedChunks,
                    p1a.baselineLoadedChunks(),
                    p1a.hsrAddedChunks(),
                    p1a.tier1EffectiveChunks(),
                    p1a.tier2EffectiveChunks(),
                    p1a.allCarsTier1Covered(),
                    p1a.stickyPermitRevoked(),
                    p1a.ceeSolveMs(),
                    p1a.tickMs(),
                    p1a.benchTag()
            );
        } else {
            phase1aTelemetryLogger.recordTick(
                    obsTick,
                    1,
                    cmdGen,
                    0L,
                    -1L,
                    -1,
                    false,
                    "NONE",
                    CeeCircuitBridge.PantoState.DISCONNECTED,
                    false,
                    "NONE",
                    CeeCircuitBridge.PantoState.DISCONNECTED,
                    false,
                    HvBusCoupler.BreakerMode.AUTO,
                    true,
                    0,
                    true,
                    false,
                    0L,
                    -1,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    speedBps,
                    tipS,
                    tipS,
                    permitEndS,
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    effectiveLoadedChunks,
                    0,
                    0,
                    0,
                    0,
                    true,
                    0,
                    0.0,
                    0.0,
                    "none"
            );
        }
    }

    private void recordPhase1bTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase1bTelemetryLogger == null) {
            return;
        }
        ObservationContext obs = plan.obs();
        long obsTick = obs != null ? obs.obsTick() : -1L;
        long cmdId = plan.command() != null ? plan.command().cmdId() : -1L;
        long cmdGen = plan.command() != null ? plan.command().carriageGeneration() : -1L;

        double tipS = obs != null ? obs.obsTipS() : 0.0;
        double permitEndS = obs != null ? obs.permitEndS() : 0.0;
        double envV = obs != null ? obs.envV() : 0.0;
        int effectiveLoadedChunks = obs != null ? obs.effectiveLoadedChunks() : 0;

        if (obs != null && obs.hasObsBodyPos()) {
            Vector3d nowPos = subLevel.logicalPose().position();
            double deltaAlong = (nowPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                    + (nowPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                    + (nowPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
            tipS = obs.obsTipS() + deltaAlong;
        }
        double dReady = Math.max(0.0, permitEndS - tipS);

        Phase1bTickContext p1b = obs != null ? obs.phase1b() : null;
        if (p1b != null) {
            phase1bTelemetryLogger.recordTick(
                    obsTick,
                    plan.applyTick(),
                    cmdId,
                    cmdGen,
                    plan.status(),
                    p1b.consistCars(),
                    speedBps,
                    tipS,
                    permitEndS,
                    dReady,
                    envV,
                    p1b.effectiveSpeedLimitBps(),
                    p1b.speedLimitReason(),
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    p1b.bogeyTier(),
                    p1b.onHighSpeedSlab(),
                    p1b.signedCurvature(),
                    p1b.effectiveRadiusB(),
                    p1b.cantRad(),
                    p1b.cantSlopeRadPerB(),
                    p1b.transitionLengthB(),
                    p1b.boundaryCantJumpRad(),
                    p1b.edgeBoundaryCrossed(),
                    p1b.onTurnoutZone(),
                    p1b.onIntersection(),
                    p1b.turnoutSpeedLimitBps(),
                    p1b.rollRateSpeedLimitBps(),
                    p1b.curveSpeedLimitBps(),
                    p1b.tiltTargetRad(),
                    p1b.tiltActualRad(),
                    p1b.tiltLagRad(),
                    p1b.comfortLatAccel(),
                    p1b.huntingWarning(),
                    p1b.huntingAmplitudeRad(),
                    p1b.huntingSpeedCapBps(),
                    p1b.oneHopRecalcCount(),
                    effectiveLoadedChunks,
                    p1b.tickMs(),
                    p1b.benchTag()
            );
        } else {
            phase1bTelemetryLogger.recordTick(
                    obsTick,
                    plan.applyTick(),
                    cmdId,
                    cmdGen,
                    plan.status(),
                    1,
                    speedBps,
                    tipS,
                    permitEndS,
                    dReady,
                    envV,
                    9999.0,
                    "none",
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    BogeyTier.STANDARD,
                    false,
                    0.0,
                    9999.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    false,
                    false,
                    false,
                    9999.0,
                    9999.0,
                    9999.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    false,
                    0.0,
                    9999.0,
                    0L,
                    effectiveLoadedChunks,
                    0.0,
                    "none"
            );
        }
    }

    private void recordPhase2aTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            int substepsApplied,
            int duplicateSubsteps,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase2aTelemetryLogger == null) {
            return;
        }
        ObservationContext obs = plan.obs();
        long obsTick = obs != null ? obs.obsTick() : -1L;
        long cmdId = plan.command() != null ? plan.command().cmdId() : -1L;
        long cmdGen = plan.command() != null ? plan.command().carriageGeneration() : -1L;

        double tipS = obs != null ? obs.obsTipS() : 0.0;
        double permitEndS = obs != null ? obs.permitEndS() : 0.0;
        double envV = obs != null ? obs.envV() : 0.0;
        int effectiveLoadedChunks = obs != null ? obs.effectiveLoadedChunks() : 0;

        if (obs != null && obs.hasObsBodyPos()) {
            Vector3d nowPos = subLevel.logicalPose().position();
            double deltaAlong = (nowPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                    + (nowPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                    + (nowPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
            if (Double.isFinite(deltaAlong)) {
                tipS = obs.obsTipS() + deltaAlong;
            }
        }
        double dReady = Math.max(0.0, permitEndS - tipS);

        Phase2aTickContext p2a = obs != null ? obs.phase2a() : null;
        if (p2a != null) {
            double tailS = tipS - p2a.consistLengthBlocks();
            double liveStationDist = Double.isFinite(p2a.stationTargetS())
                    ? (p2a.stationTargetS() - tipS)
                    : p2a.stationDistanceB();
            double liveStopErr = Double.isFinite(p2a.stationTargetS())
                    ? (tipS - p2a.stationTargetS())
                    : p2a.stationStopErrorB();
            phase2aTelemetryLogger.recordTick(
                    obsTick,
                    plan.applyTick(),
                    cmdId,
                    cmdGen,
                    plan.status(),
                    plan.substepCount(),
                    substepsApplied,
                    duplicateSubsteps,
                    p2a.consistCars(),
                    p2a.playersOnline(),
                    p2a.unmannedRun(),
                    speedBps,
                    tipS,
                    tailS,
                    permitEndS,
                    dReady,
                    envV,
                    p2a.allCarsTier1Covered(),
                    p2a.stickyPermitRevoked(),
                    p2a.activeControlLayer(),
                    p2a.engineLimitBps(),
                    p2a.atcLimitBps(),
                    p2a.atoTargetBps(),
                    p2a.effectiveLimitBps(),
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    p2a.hasComputer(),
                    p2a.computerRpm(),
                    p2a.computerSuOk(),
                    p2a.backupSource(),
                    p2a.backupRemainingS(),
                    p2a.suLost(),
                    p2a.commLost(),
                    p2a.ebLatched(),
                    p2a.ebLatchReason(),
                    p2a.ebStableRecoveryTicks(),
                    p2a.ebResetCount(),
                    p2a.atcOperational(),
                    p2a.atoOperational(),
                    p2a.atoEnabled(),
                    p2a.atoPhase(),
                    p2a.stationTargetS(),
                    liveStationDist,
                    liveStopErr,
                    p2a.atoStoppedAtTarget(),
                    p2a.leadTrainDistB(),
                    p2a.activeTsrBps(),
                    p2a.deadSectionNotice(),
                    p2a.atoPassMode(),
                    p2a.gradeWarningPct(),
                    p2a.transponderPassCount(),
                    p2a.lastTransponderMode(),
                    p2a.lastTransponderRedstone(),
                    effectiveLoadedChunks,
                    p2a.tickMs(),
                    p2a.benchTag()
            );
        }
    }

    private void recordPhase2bTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            int substepsApplied,
            int duplicateSubsteps,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase2bTelemetryLogger == null) {
            return;
        }
        ObservationContext obs = plan.obs();
        long obsTick = obs != null ? obs.obsTick() : -1L;
        long cmdId = plan.command() != null ? plan.command().cmdId() : -1L;
        long cmdGen = plan.command() != null ? plan.command().carriageGeneration() : -1L;

        double tipS = obs != null ? obs.obsTipS() : 0.0;
        double permitEndS = obs != null ? obs.permitEndS() : 0.0;
        double envV = obs != null ? obs.envV() : 0.0;
        int effectiveLoadedChunks = obs != null ? obs.effectiveLoadedChunks() : 0;

        if (obs != null && obs.hasObsBodyPos()) {
            Vector3d nowPos = subLevel.logicalPose().position();
            double deltaAlong = (nowPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                    + (nowPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                    + (nowPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
            if (Double.isFinite(deltaAlong)) {
                tipS = obs.obsTipS() + deltaAlong;
            }
        }
        double dReady = Math.max(0.0, permitEndS - tipS);

        Phase2bTickContext p2b = obs != null ? obs.phase2b() : null;
        if (p2b != null) {
            double tailS = tipS - p2b.consistLengthBlocks();
            phase2bTelemetryLogger.recordTick(
                    obsTick,
                    plan.applyTick(),
                    cmdId,
                    cmdGen,
                    plan.status(),
                    plan.substepCount(),
                    substepsApplied,
                    duplicateSubsteps,
                    p2b.consistCars(),
                    p2b.playersOnline(),
                    p2b.unmannedRun(),
                    speedBps,
                    tipS,
                    tailS,
                    permitEndS,
                    dReady,
                    envV,
                    p2b.allCarsTier1Covered(),
                    p2b.stickyPermitRevoked(),
                    p2b.activeControlLayer(),
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    p2b.brakeDemandBps2(),
                    p2b.regenBrakeBps2(),
                    p2b.eddyBrakeBps2(),
                    p2b.airBrakeBps2(),
                    p2b.emergencyBrakeBps2(),
                    p2b.eddyTempC(),
                    p2b.eddyOverheated(),
                    p2b.airTempC(),
                    p2b.airEfficiency(),
                    p2b.regenFadeFactor(),
                    p2b.regenFailedHandoff(),
                    p2b.handoffLatencyTicks(),
                    p2b.circuitGen(),
                    p2b.resultGen(),
                    p2b.resultAgeTicks(),
                    p2b.resultValid(),
                    p2b.bridgingDetected(),
                    p2b.pantoConnected(),
                    p2b.wireVoltageV(),
                    p2b.drawnPowerW(),
                    p2b.regenInjectedW(),
                    p2b.regenAcceptedW(),
                    p2b.absorberPowerW(),
                    p2b.absorberVoltageV(),
                    p2b.ceeSolveMs(),
                    p2b.mainThreadWaitNs(),
                    p2b.solverLatencyTicks(),
                    p2b.cAeroCached(),
                    p2b.cAeroRecalcCount(),
                    p2b.rhoEff(),
                    p2b.davisResistAccelBps2(),
                    p2b.aeroDragAccelBps2(),
                    p2b.inTunnel(),
                    p2b.tunnelBlockageRatio(),
                    p2b.tunnelHoodDetected(),
                    p2b.tunnelPressurePeakPa(),
                    p2b.activeConsistCount(),
                    effectiveLoadedChunks,
                    p2b.baselineLoadedChunks(),
                    p2b.hsrAddedChunks(),
                    p2b.tier1EffectiveChunks(),
                    p2b.tier2EffectiveChunks(),
                    p2b.pendingNewGenChunks(),
                    p2b.newGenRequestsThisTick(),
                    p2b.tickMs(),
                    p2b.benchTag()
            );
        }
    }

    private void recordPhase3aTelemetryRow(
            ServerSubLevel subLevel,
            SubstepPlan plan,
            int substepsApplied,
            int duplicateSubsteps,
            double speedBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2
    ) {
        if (phase3aTelemetryLogger == null) {
            return;
        }
        ObservationContext obs = plan.obs();
        long obsTick = obs != null ? obs.obsTick() : -1L;
        long cmdId = plan.command() != null ? plan.command().cmdId() : -1L;
        long cmdGen = plan.command() != null ? plan.command().carriageGeneration() : -1L;

        double tipS = obs != null ? obs.obsTipS() : 0.0;
        double permitEndS = obs != null ? obs.permitEndS() : 0.0;
        double envV = obs != null ? obs.envV() : 0.0;
        int effectiveLoadedChunks = obs != null ? obs.effectiveLoadedChunks() : 0;

        if (obs != null && obs.hasObsBodyPos()) {
            Vector3d nowPos = subLevel.logicalPose().position();
            double deltaAlong = (nowPos.x - obs.obsBodyPos().x) * obs.travelDir().x
                    + (nowPos.y - obs.obsBodyPos().y) * obs.travelDir().y
                    + (nowPos.z - obs.obsBodyPos().z) * obs.travelDir().z;
            if (Double.isFinite(deltaAlong)) {
                tipS = obs.obsTipS() + deltaAlong;
            }
        }
        double dReady = Math.max(0.0, permitEndS - tipS);

        Phase3aTickContext p3a = obs != null ? obs.phase3a() : null;
        if (p3a != null) {
            double tailS = tipS - p3a.consistLengthBlocks();
            phase3aTelemetryLogger.recordTick(
                    obsTick,
                    plan.applyTick(),
                    cmdId,
                    cmdGen,
                    plan.status(),
                    plan.substepCount(),
                    substepsApplied,
                    duplicateSubsteps,
                    p3a.consistCars(),
                    p3a.playersOnline(),
                    p3a.unmannedRun(),
                    speedBps,
                    tipS,
                    tailS,
                    permitEndS,
                    dReady,
                    envV,
                    p3a.allCarsTier1Covered(),
                    p3a.stickyPermitRevoked(),
                    p3a.activeControlLayer(),
                    appliedTraction,
                    appliedBrake,
                    effectiveDecelBps2,
                    p3a.propulsionMode(),
                    p3a.totalTractionMotors(),
                    p3a.activeEnergizedMotors(),
                    p3a.motorCars(),
                    p3a.trailerCars(),
                    p3a.totalPantographs(),
                    p3a.virtualEquipmentActive(),
                    p3a.equipmentScanCount(),
                    plan.highBypassActive(),
                    plan.wasLoconauticsPowered(),
                    plan.nonElectrifiedClamped(),
                    p3a.circuitGen(),
                    p3a.resultGen(),
                    p3a.resultAgeTicks(),
                    p3a.resultValid(),
                    p3a.bridgingDetected(),
                    p3a.pantoConnected(),
                    p3a.tieBreakerClosed(),
                    p3a.hvEnergizedUnits(),
                    p3a.injectedVirtualNodes(),
                    p3a.panto1Feeder(),
                    p3a.panto1State(),
                    p3a.panto2Feeder(),
                    p3a.panto2State(),
                    p3a.wireVoltageV(),
                    p3a.drawnPowerW(),
                    p3a.regenBrakeBps2(),
                    p3a.regenInjectedW(),
                    p3a.regenAcceptedW(),
                    p3a.ceeSolveMs(),
                    p3a.mainThreadWaitNs(),
                    p3a.solverLatencyTicks(),
                    p3a.bogeyTier(),
                    p3a.curveSpeedLimitBps(),
                    p3a.huntingSpeedCapBps(),
                    p3a.effectiveSpeedLimitBps(),
                    p3a.tiltActualRad(),
                    p3a.huntingWarning(),
                    p3a.atoPhase(),
                    p3a.stationStopErrorB(),
                    p3a.atoStoppedAtTarget(),
                    p3a.activeConsistCount(),
                    effectiveLoadedChunks,
                    p3a.tickMs(),
                    p3a.benchTag()
            );
        }
    }

    private static void applyConsistInitialSpeedSafely(
            ServerSubLevelContainer container,
            List<CarPhysicsEntry> members,
            CarPhysicsEntry lead,
            double targetSpeedBps,
            @Nullable ObservationContext obs
    ) {
        Vector3d refDir = resolveReferenceTravelDir(lead, obs);
        if (refDir == null || refDir.lengthSquared() < 1.0e-9) {
            return;
        }
        Vector3d chainRefDir = new Vector3d(refDir);
        for (CarPhysicsEntry entry : members) {
            if (entry.handle() == null) {
                continue;
            }
            Vector3d carAxis = resolveAlignedCarAxis(entry.train(), chainRefDir, new Vector3d());
            if (carAxis == null || carAxis.lengthSquared() < 1.0e-9) {
                continue;
            }
            chainRefDir = carAxis;
            Vector3d currentVel = entry.handle().getLinearVelocity(new Vector3d());
            Vector3d railVel = hasLiveCarriage(entry.train())
                    ? SableTrainDriver.railVelocityUnder(entry.subLevel(), entry.train().car())
                    : new Vector3d();
            double currentAlong = new Vector3d(currentVel).sub(railVel).dot(carAxis);
            Vector3d deltaVel = new Vector3d(carAxis).mul(targetSpeedBps - currentAlong);

            entry.handle().addLinearAndAngularVelocity(deltaVel, new Vector3d());
            for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(entry.subLevel().getUniqueId())) {
                SubLevel wheelRaw = container.getSubLevel(wheelId);
                if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                    RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                    if (wheelHandle != null) {
                        Vector3d wVel = wheelHandle.getLinearVelocity(new Vector3d());
                        double wAlong = new Vector3d(wVel).sub(railVel).dot(carAxis);
                        Vector3d wDelta = new Vector3d(carAxis).mul(targetSpeedBps - wAlong);
                        wheelHandle.addLinearAndAngularVelocity(wDelta, new Vector3d());
                    }
                }
            }
            double tanSign = computeTangentSignAlongDir(entry.train(), carAxis, null);
            entry.train().setSpeed((targetSpeedBps * tanSign) / 20.0);
        }
    }

    @Nullable
    private static Vector3d resolveReferenceTravelDir(CarPhysicsEntry lead, @Nullable ObservationContext obs) {
        if (obs != null && obs.travelDir() != null && obs.travelDir().lengthSquared() > 1.0e-9) {
            return new Vector3d(obs.travelDir()).normalize();
        }
        if (hasLiveCarriage(lead.train())) {
            Vector3d tan = SableTrainDriver.railTangent(lead.train().car());
            if (tan != null && tan.lengthSquared() > 1.0e-9) {
                int sign = obs != null ? obs.travelSign() : 1;
                return tan.normalize().mul(sign >= 0 ? 1.0 : -1.0);
            }
        }
        return null;
    }

    @Nullable
    private static Vector3d resolveAlignedCarAxis(
            SableTrain train,
            @Nullable Vector3d refTravelDir,
            Vector3d relVel
    ) {
        if (!train.isDerailed() && hasLiveCarriage(train)) {
            Vector3d tangent = SableTrainDriver.railTangent(train.car());
            if (tangent != null && tangent.lengthSquared() > 1.0e-9) {
                tangent.normalize();
                if (refTravelDir != null && refTravelDir.lengthSquared() > 1.0e-9 && tangent.dot(refTravelDir) < 0.0) {
                    tangent.negate();
                }
                return tangent;
            }
        }
        if (refTravelDir != null && refTravelDir.lengthSquared() > 1.0e-9) {
            return new Vector3d(refTravelDir).normalize();
        }
        if (relVel.lengthSquared() > 1.0e-12) {
            return new Vector3d(relVel).normalize();
        }
        return null;
    }

    private static double computeTangentSignAlongDir(
            SableTrain train,
            @Nullable Vector3d dir,
            @Nullable ObservationContext obs
    ) {
        if (dir != null && dir.lengthSquared() > 1.0e-9 && hasLiveCarriage(train)) {
            Vector3d rawTan = SableTrainDriver.railTangent(train.car());
            if (rawTan != null && rawTan.lengthSquared() > 1.0e-9) {
                return rawTan.dot(dir) >= 0.0 ? 1.0 : -1.0;
            }
        }
        return obs != null && obs.travelSign() < 0 ? -1.0 : 1.0;
    }

    private void verifyConsistFingerprintsInPhysicsBoundary(
            UUID consistId,
            List<CarPhysicsEntry> members,
            TrainSlot slot
    ) {
        if (slot.carFingerprints.isEmpty()) {
            if (members.size() == 1) {
                CarPhysicsEntry single = members.get(0);
                verifyFingerprintInPhysicsBoundary(single.train(), single.subLevel(), slot);
            } else {
                for (CarPhysicsEntry entry : members) {
                    UUID subId = entry.train().car() != null ? entry.train().car().subLevelId() : null;
                    slot.carFingerprints.put(
                            entry.train().id(),
                            new StructuralFingerprint(entry.train().id(), entry.train().level().dimension(), subId, entry.subLevel().getRuntimeId())
                    );
                }
            }
            return;
        }

        boolean changed = members.size() != slot.carFingerprints.size();
        if (!changed) {
            for (CarPhysicsEntry entry : members) {
                UUID subId = entry.train().car() != null ? entry.train().car().subLevelId() : null;
                StructuralFingerprint curr = new StructuralFingerprint(
                        entry.train().id(),
                        entry.train().level().dimension(),
                        subId,
                        entry.subLevel().getRuntimeId()
                );
                StructuralFingerprint prev = slot.carFingerprints.get(entry.train().id());
                if (prev == null || !prev.equals(curr)) {
                    changed = true;
                    break;
                }
            }
        }

        if (changed) {
            slot.carFingerprints.clear();
            for (CarPhysicsEntry entry : members) {
                UUID subId = entry.train().car() != null ? entry.train().car().subLevelId() : null;
                slot.carFingerprints.put(
                        entry.train().id(),
                        new StructuralFingerprint(entry.train().id(), entry.train().level().dimension(), subId, entry.subLevel().getRuntimeId())
                );
            }
            slot.liveGeneration++;
            slot.generationReestablishRequired = true;
            slot.genMismatchObservedSinceBump = false;
            envelopeController.latchGenerationLockout(consistId);
        }
    }

    private static CommandStatus classifyCommand(
            @Nullable PhysicsCommand cmd,
            long applyTick,
            long liveGeneration
    ) {
        if (cmd == null) {
            return CommandStatus.MISS;
        }
        if (cmd.carriageGeneration() != liveGeneration) {
            return CommandStatus.GEN_MISMATCH;
        }
        if (cmd.targetTick() != applyTick) {
            return CommandStatus.EXPIRED;
        }
        return CommandStatus.OK;
    }

    private void verifyFingerprintInPhysicsBoundary(
            SableTrain train,
            ServerSubLevel subLevel,
            TrainSlot slot
    ) {
        UUID subLevelId = train.car() != null ? train.car().subLevelId() : null;
        StructuralFingerprint current = new StructuralFingerprint(
                train.id(),
                train.level().dimension(),
                subLevelId,
                subLevel.getRuntimeId()
        );
        if (slot.fingerprint == null) {
            slot.fingerprint = current;
        } else if (!slot.fingerprint.equals(current)) {
            slot.fingerprint = current;
            slot.liveGeneration++;
            slot.generationReestablishRequired = true;
            slot.genMismatchObservedSinceBump = false;
            envelopeController.latchGenerationLockout(train.id());
        }
    }

    @Nullable
    public static ServerSubLevel resolveSubLevel(ServerSubLevelContainer container, SableTrain train) {
        SableTrain.Car car = train.car();
        if (car == null || car.subLevelId() == null) {
            return null;
        }
        SubLevel sub = container.getSubLevel(car.subLevelId());
        if (sub instanceof ServerSubLevel serverSub && !serverSub.isRemoved()) {
            return serverSub;
        }
        return null;
    }

    public static boolean hasLiveCarriage(@Nullable SableTrain train) {
        return train != null && !train.isTrackless() && train.car() != null && train.car().carriage() != null;
    }

    @Nullable
    private static Vector3d resolveBrakingAxis(SableTrain train, Vector3d relVel) {
        if (!train.isDerailed() && hasLiveCarriage(train)) {
            Vector3d tangent = SableTrainDriver.railTangent(train.car());
            if (tangent != null && tangent.lengthSquared() > 1.0e-9) {
                return tangent.normalize();
            }
        }
        if (relVel.lengthSquared() > 1.0e-12) {
            return new Vector3d(relVel).normalize();
        }
        return null;
    }

    /**
     * Returns the combined inertial mass of the carriage {@link ServerSubLevel} plus all attached
     * Loconautics {@link GhostWheelBodies} (used for Phase 0B electrical-to-mechanical power calculation).
     */
    public static double resolveTotalTrainMass(
            @Nullable ServerSubLevelContainer container,
            @Nullable ServerSubLevel subLevel
    ) {
        if (subLevel == null) {
            return 1.0;
        }
        double total = resolveMass(subLevel);
        if (container != null) {
            for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(subLevel.getUniqueId())) {
                SubLevel wheelRaw = container.getSubLevel(wheelId);
                if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                    total += resolveMass(wheelSub);
                }
            }
        }
        return Math.max(1.0, total);
    }

    private static double resolveMass(ServerSubLevel subLevel) {
        MassData massData = subLevel.getMassTracker();
        if (massData != null && !massData.isInvalid()) {
            double mass = massData.getMass();
            if (Double.isFinite(mass) && mass > 0.0) {
                return mass;
            }
        }
        return 1.0;
    }

    private void recordPhase3cTelemetryRow(
            List<CarPhysicsEntry> members,
            ServerSubLevel leadSub,
            SubstepPlan plan,
            int substepsApplied,
            int duplicateSubsteps,
            double speedBps,
            double appliedTraction,
            double appliedBrake
    ) {
        Phase3cTelemetryLogger logger = this.phase3cTelemetryLogger;
        if (logger == null) {
            return;
        }
        ObservationContext obs = plan.obs();
        Phase0bTickContext p0b = obs != null ? obs.phase0b() : null;
        Phase1aTickContext p1a = obs != null ? obs.phase1a() : null;
        Phase2aTickContext p2a = obs != null ? obs.phase2a() : null;
        Phase3aTickContext p3a = obs != null ? obs.phase3a() : null;
        Phase3cTickContext p3c = obs != null ? obs.phase3c() : null;

        long obsTick = obs != null ? obs.obsTick() : (plan.applyTick() - 1L);
        int consistCars = p1a != null ? p1a.consistCars() : Math.max(1, members.size());
        int playersOnline = p2a != null ? p2a.playersOnline() : 0;
        String propMode = p3a != null
                ? p3a.propulsionMode().wireName()
                : (plan.command() != null && plan.command().nonElectrifiedMode() ? "NON_ELECTRIFIED" : "ELECTRIFIED_EMU");
        int totalMotors = p3a != null ? p3a.totalTractionMotors() : 0;
        int totalPantos = p3a != null ? p3a.totalPantographs() : 0;
        boolean virtualEquip = p3a != null && p3a.virtualEquipmentActive();

        String profileId = p3c != null ? p3c.profileId() : "bullet_train:hsr_emu_default";
        long profileReloadGen = p3c != null ? p3c.profileReloadGen() : 0L;
        double profMotorW = p3c != null ? p3c.profileMotorPowerW() : Phase3Config.motorRatedPowerW();
        double profMaxConsistW = p3c != null ? p3c.profileMaxConsistPowerW() : Phase3Config.maxConsistTractionPowerW();
        double profOpSpeed = p3c != null ? p3c.profileOpMaxSpeedBps() : Phase2Config.operationalMaxSpeedBps();
        double profMaxTilt = p3c != null ? p3c.profileMaxTiltDeg() : 0.0;
        double profCAeroMult = p3c != null ? p3c.profileCAeroMult() : 1.0;
        String profVvvf = p3c != null ? p3c.profileVvvfId() : "bullet_train:vvvf_sic_hsr";
        double cAeroCached = p3c != null ? p3c.cAeroCached() : 0.0;
        int cAeroRecalcMotion = p3c != null ? p3c.cAeroRecalcMotion() : 0;
        int cAeroRecalcReload = p3c != null ? p3c.cAeroRecalcReload() : 0;
        double cantDeg = p3c != null ? p3c.cantDeg() : 0.0;
        double tiltDeg = p3c != null ? p3c.tiltDeg() : 0.0;

        double drawnPowerW = p0b != null ? p0b.drawnPowerW() : 0.0;
        double wireVoltageV = p0b != null ? p0b.wireVoltageV() : 0.0;
        boolean pantoConn = p0b != null && p0b.pantoConnected();
        boolean bridging = p0b != null && p0b.bridgingDetected();
        int solverLat = p0b != null ? p0b.solverLatencyTicks() : -1;
        long waitNs = p0b != null ? p0b.mainThreadWaitNs() : 0L;
        int vnodes = p3a != null ? p3a.injectedVirtualNodes() : 0;
        boolean atoStopped = p2a != null && p2a.atoStoppedAtTarget();
        double stopErr = p2a != null ? p2a.stationStopErrorB() : 9999.0;
        boolean allT1 = p1a == null || p1a.allCarsTier1Covered();
        double tickMs = p0b != null ? p0b.tickMs() : 0.0;

        ExperimentalPhysicalRollController rollCtrl = this.physicalRollController;
        boolean physRollOn = rollCtrl != null && rollCtrl.isEnabled();
        ExperimentalPhysicalRollController.RollObservation leadObs = rollCtrl != null
                ? rollCtrl.getObservation(leadSub.getUniqueId())
                : ExperimentalPhysicalRollController.RollObservation.INACTIVE;

        double maxStress = leadObs.couplingStress();
        double maxErrDeg = leadObs.rollErrorDeg();
        double maxDeltaStepDeg = leadObs.rollDeltaStepDeg();
        boolean anyDerailed = false;
        boolean allGlueAligned = physRollOn;
        for (CarPhysicsEntry m : members) {
            if (m.train().isDerailed()) {
                anyDerailed = true;
            }
            if (rollCtrl != null) {
                ExperimentalPhysicalRollController.RollObservation mo = rollCtrl.getObservation(m.subLevel().getUniqueId());
                if (mo.couplingStress() > maxStress) {
                    maxStress = mo.couplingStress();
                }
                if (mo.rollErrorDeg() > maxErrDeg) {
                    maxErrDeg = mo.rollErrorDeg();
                }
                if (mo.rollDeltaStepDeg() > maxDeltaStepDeg) {
                    maxDeltaStepDeg = mo.rollDeltaStepDeg();
                }
                if (physRollOn && !mo.glueFrameAligned()) {
                    allGlueAligned = false;
                }
            }
        }

        logger.recordDriveRow(
                obsTick,
                plan.applyTick(),
                plan.substepCount(),
                substepsApplied,
                duplicateSubsteps,
                consistCars,
                playersOnline,
                propMode,
                totalMotors,
                totalPantos,
                virtualEquip,
                profileId,
                profileReloadGen,
                profMotorW,
                profMaxConsistW,
                profOpSpeed,
                profMaxTilt,
                profCAeroMult,
                profVvvf,
                cAeroCached,
                cAeroRecalcMotion,
                cAeroRecalcReload,
                speedBps,
                drawnPowerW,
                wireVoltageV,
                appliedTraction,
                appliedBrake,
                pantoConn,
                bridging,
                solverLat,
                waitNs,
                vnodes,
                physRollOn,
                leadObs.targetRollDeg(),
                leadObs.actualPhysicalRollDeg(),
                maxErrDeg,
                maxDeltaStepDeg,
                maxStress,
                anyDerailed,
                allGlueAligned,
                cantDeg,
                tiltDeg,
                atoStopped,
                stopErr,
                allT1,
                tickMs
        );
    }
}
