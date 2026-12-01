package com.example.bullettrain.bridge.loconautics;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.control.ProtectionEnvelopeController;
import com.example.bullettrain.debug.Phase0aTelemetryLogger;
import com.example.bullettrain.debug.Phase0bTelemetryLogger;
import com.lycoris.loconautics.trainphysics.SableTrain;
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
            double ceeTractionAccelBps2
    ) {
        public PhysicsCommand(
                long cmdId,
                long targetTick,
                long carriageGeneration,
                double allowedTraction,
                double brakeAccel
        ) {
            this(cmdId, targetTick, carriageGeneration, allowedTraction, brakeAccel, false, 0.0);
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
            @Nullable Phase0bTickContext phase0b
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
            this(obsTick, obsTipS, permitEndS, envV, effectiveLoadedChunks, obsBodyPos, travelDir, hasObsBodyPos, travelSign, null);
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
            boolean wasLoconauticsPowered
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

        long lastAppliedTick = Long.MIN_VALUE;
        int lastAppliedSubstepIdx = -1;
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
    private final Map<UUID, TrainSlot> slots = new ConcurrentHashMap<>();
    private final AtomicLong cmdIdGenerator = new AtomicLong(1L);

    private volatile ControlMode controlMode = ControlMode.HSR_PROTECTION;
    @Nullable
    private volatile UUID telemetryTargetTrainId;
    private boolean registered;

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger
    ) {
        this(envelopeController, telemetryLogger, null);
    }

    public TrainPhysicsBridge(
            ProtectionEnvelopeController envelopeController,
            Phase0aTelemetryLogger telemetryLogger,
            @Nullable Phase0bTelemetryLogger phase0bTelemetryLogger
    ) {
        this.envelopeController = Objects.requireNonNull(envelopeController, "envelopeController");
        this.telemetryLogger = Objects.requireNonNull(telemetryLogger, "telemetryLogger");
        this.phase0bTelemetryLogger = phase0bTelemetryLogger;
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
                prev.phase0b()
        );
    }

    public void removeTrain(UUID trainId) {
        slots.remove(trainId);
    }

    public void clearAll() {
        slots.clear();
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
        if (event == CartEvent.REMOVED) {
            slots.remove(trainId);
            envelopeController.removeTrain(trainId);
            return;
        }
        TrainSlot slot = slots.computeIfAbsent(trainId, TrainSlot::new);
        slot.liveGeneration++;
        slot.generationReestablishRequired = true;
        slot.genMismatchObservedSinceBump = false;
        envelopeController.latchGenerationLockout(trainId);
        CreateBulletTrain.LOGGER.info(
                "[Phase0A] CartLifecycle event {} for train {} -> liveGeneration={}",
                event,
                trainId,
                slot.liveGeneration
        );
    }

    @Override
    public void retain(Set<UUID> trainIds, Set<UUID> subLevelIds) {
        slots.keySet().removeIf(id -> !trainIds.contains(id));
    }

    @Override
    public String describe(UUID trainId, UUID subLevelId) {
        TrainSlot slot = trainId != null ? slots.get(trainId) : null;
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

        for (SableTrain train : SableTrainRegistry.all()) {
            if (train.level() != level || train.isGhost()) {
                continue;
            }
            ServerSubLevel subLevel = resolveSubLevel(container, train);
            if (subLevel == null) {
                continue;
            }

            TrainSlot slot = slots.computeIfAbsent(train.id(), TrainSlot::new);
            verifyFingerprintInPhysicsBoundary(train, subLevel, slot);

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
                slot.rawDriverPowered = train.isPowered();
                slot.rawDriverTargetSpeedBps = train.isPowered() ? (train.targetSpeed() * 20.0) : 0.0;
            }

            // Optional test-bench virtual throttle (only in HSR_PROTECTION; strictly overridden by HIGH bypass below)
            if (mode == ControlMode.HSR_PROTECTION && slot.testDriveSpeedBps != null) {
                double driveBps = slot.testDriveSpeedBps;
                int sign = slot.latestObs != null ? slot.latestObs.travelSign() : 1;
                train.setPowered(true);
                train.setBraked(false);
                train.setServoBrake(false);
                train.setTargetSpeed((driveBps * sign) / 20.0);
                if (substepIdx == 0) {
                    slot.rawDriverPowered = true;
                    slot.rawDriverTargetSpeedBps = driveBps * sign;
                }
            }

            // Handle one-shot test launch speed injection cleanly before Loconautics readBackSpeed
            if (substepIdx == 0 && slot.pendingLaunchSpeedBps != null) {
                double launchBps = slot.pendingLaunchSpeedBps;
                slot.pendingLaunchSpeedBps = null;
                if (mode == ControlMode.HSR_PROTECTION && hsrIntervening) {
                    CreateBulletTrain.LOGGER.info(
                            "[Phase0A] Blocked set_speed({}) for train {} (status={}, hsrIntervening=true)",
                            launchBps,
                            train.id(),
                            status
                    );
                } else {
                    applyInitialSpeedSafely(container, train, subLevel, launchBps, slot.latestObs);
                }
            }

            boolean loconauticsPoweredBeforeBypass = train.isPowered();

            // Strict mode isolation (0A-T1):
            //   UNCONTROLLED / VANILLA_BRAKE -> NO HIGH bypass, NO LOW impulse.
            //   HSR_PROTECTION -> HIGH bypass when HSR suppresses traction / applies brake / fail-safe,
            //                     OR when Phase 0B CEE electric propulsion owns traction (suppresses Loconautics double-drive).
            if (mode == ControlMode.HSR_PROTECTION && hsrIntervening) {
                train.setPowered(false);
                train.setServoBrake(false);
                train.setTargetSpeed(0.0);
                train.setBraked(true);
                train.setBrakeScale(0.0);
            } else if (mode == ControlMode.HSR_PROTECTION && !failSafe && cmd != null && cmd.ceePropulsionActive()) {
                train.setPowered(false);
                train.setServoBrake(false);
                train.setTargetSpeed(0.0);
                train.setBraked(false);
                train.setBrakeScale(0.0);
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
                    loconauticsPoweredBeforeBypass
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

        for (SableTrain train : SableTrainRegistry.all()) {
            if (train.level() != level || train.isGhost()) {
                continue;
            }
            ServerSubLevel subLevel = resolveSubLevel(container, train);
            if (subLevel == null) {
                continue;
            }
            RigidBodyHandle handle = RigidBodyHandle.of(subLevel);
            if (handle == null) {
                continue;
            }

            TrainSlot slot = slots.get(train.id());
            if (slot == null) {
                continue;
            }
            SubstepPlan plan = slot.activeSubstepPlan;
            if (plan == null || plan.applyTick() != applyTick || plan.substepIdx() != substepIdx) {
                continue;
            }

            // Duplicate-application guard: never apply impulse more than once per (applyTick, substepIdx)
            if (slot.lastAppliedTick == applyTick && slot.lastAppliedSubstepIdx == substepIdx) {
                continue;
            }
            slot.lastAppliedTick = applyTick;
            slot.lastAppliedSubstepIdx = substepIdx;

            Vector3d bodyVel = handle.getLinearVelocity(new Vector3d());
            Vector3d railVel = SableTrainDriver.railVelocityUnder(subLevel, train.car());
            Vector3d relVel = new Vector3d(bodyVel).sub(railVel);

            Vector3d axis = resolveBrakingAxis(train, relVel);
            double vAlongAxis = axis != null ? relVel.dot(axis) : relVel.length();
            double speedBps = Math.abs(vAlongAxis);
            slot.lastMeasuredSpeedBps = speedBps;

            double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
            boolean isStopped = speedBps <= stopThreshold;

            double appliedTraction = 0.0;
            double appliedBrake = 0.0;

            if (mode == ControlMode.HSR_PROTECTION) {
                if (plan.failSafe()) {
                    envelopeController.notifyFailSafeEvent(train.id(), isStopped);
                }

                if (plan.hsrIntervening()) {
                    appliedTraction = 0.0;
                    double targetBrake = plan.effectiveBrakeAccel();
                    if (targetBrake > 0.0) {
                        appliedBrake = targetBrake;
                        applyBrakingOrHoldingImpulse(container, train, subLevel, handle, axis, relVel, vAlongAxis, speedBps, targetBrake, dt, isStopped);
                    }
                } else if (plan.command() != null && plan.command().ceePropulsionActive()) {
                    // Phase 0B CEE electric propulsion: apply uniform dv_world across carriage + all GhostWheelBodies
                    double cmdAccel = Math.max(0.0, plan.command().ceeTractionAccelBps2());
                    int travelSign = plan.obs() != null ? plan.obs().travelSign() : 1;
                    appliedTraction = applyTractionImpulse(
                            container, train, subLevel, handle, axis, vAlongAxis, cmdAccel, dt, travelSign
                    );
                    appliedBrake = 0.0;
                } else if (plan.command() != null) {
                    // Normal HSR_PROTECTION cruise (Loconautics driving; zero extra HSR impulse)
                    appliedTraction = plan.wasLoconauticsPowered() ? plan.command().allowedTraction() : 0.0;
                    appliedBrake = 0.0;
                }
            }
            // In UNCONTROLLED and VANILLA_BRAKE: zero impulse applied, appliedTraction = 0.0, appliedBrake = 0.0

            // Compute realized deceleration across full 1-tick (0.05 s) step on final substep (separating universal drag from applied_brake)
            double effectiveDecelBps2 = 0.0;
            boolean isFinalSubstep = substepIdx >= substepCount - 1;
            if (isFinalSubstep) {
                if (slot.lastTickEndTick == applyTick - 1L) {
                    effectiveDecelBps2 = (slot.lastTickEndSpeedBps - speedBps) / 0.05;
                }
                slot.lastTickEndSpeedBps = speedBps;
                slot.lastTickEndTick = applyTick;
            }

            // Record Phase 0A substep telemetry if active
            UUID target = this.telemetryTargetTrainId;
            boolean matchesTarget = target == null || target.equals(train.id());
            if (matchesTarget && telemetryLogger.isRecording()) {
                recordTelemetryRow(subLevel, plan, speedBps, appliedTraction, appliedBrake);
            }
            // Record Phase 0B per-tick telemetry on final substep aligned 1:1 with the applied PhysicsCommand
            if (matchesTarget && isFinalSubstep && phase0bTelemetryLogger != null && phase0bTelemetryLogger.isRecording()) {
                recordPhase0bTelemetryRow(subLevel, plan, speedBps, appliedTraction, appliedBrake, effectiveDecelBps2);
            }
        }
    }

    private double applyTractionImpulse(
            ServerSubLevelContainer container,
            SableTrain train,
            ServerSubLevel subLevel,
            RigidBodyHandle handle,
            @Nullable Vector3d axis,
            double vAlongAxis,
            double accelBps2,
            double dt,
            int travelSign
    ) {
        if (axis == null || accelBps2 <= 1.0e-9 || dt <= 1.0e-9) {
            return 0.0;
        }
        double dirSign = travelSign >= 0 ? 1.0 : -1.0;
        double maxSpeedCap = Phase0bConfig.maxSpeedCapBps();
        double desiredDv = accelBps2 * dt * dirSign;
        double nextAlong = vAlongAxis + desiredDv;
        if (Math.abs(nextAlong) > maxSpeedCap) {
            double clampedNext = Math.copySign(maxSpeedCap, nextAlong);
            desiredDv = clampedNext - vAlongAxis;
            if (desiredDv * dirSign <= 0.0) {
                return 0.0;
            }
        }
        Vector3d dvWorld = new Vector3d(axis).mul(desiredDv);
        if (dvWorld.lengthSquared() <= 1.0e-18) {
            return 0.0;
        }
        applyDeltaVelocityAsImpulse(subLevel, handle, dvWorld);
        for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(subLevel.getUniqueId())) {
            SubLevel wheelRaw = container.getSubLevel(wheelId);
            if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                if (wheelHandle != null) {
                    applyDeltaVelocityAsImpulse(wheelSub, wheelHandle, dvWorld);
                }
            }
        }
        train.setSpeed((vAlongAxis + desiredDv) / 20.0);
        return Math.abs(desiredDv) / dt;
    }

    private void applyBrakingOrHoldingImpulse(
            ServerSubLevelContainer container,
            SableTrain train,
            ServerSubLevel subLevel,
            RigidBodyHandle handle,
            @Nullable Vector3d axis,
            Vector3d relVel,
            double vAlongAxis,
            double speedBps,
            double brakeAccel,
            double dt,
            boolean isStopped
    ) {
        // Compute uniform world-space velocity change dv_world to apply across BOTH the carriage SubLevel
        // and all rigidly-jointed Loconautics GhostWheelBodies (preventing wheel inertia from absorbing ~23% of b_min).
        Vector3d dvWorld = null;
        if (!isStopped) {
            double actualDecel = Math.min(brakeAccel, speedBps / dt);
            if (axis != null) {
                double sign = Math.signum(vAlongAxis);
                dvWorld = new Vector3d(axis).mul(-actualDecel * dt * sign);
            } else if (relVel.lengthSquared() > 1.0e-12) {
                dvWorld = new Vector3d(relVel).normalize().mul(-actualDecel * dt);
            }
        } else {
            // Holding brake at standstill: cancel residual velocity without reversing direction
            if (axis != null && Math.abs(vAlongAxis) > 1.0e-6) {
                dvWorld = new Vector3d(axis).mul(-vAlongAxis);
            } else if (relVel.lengthSquared() > 1.0e-12) {
                dvWorld = new Vector3d(relVel).mul(-1.0);
            }
            if (Math.abs(train.speed()) > 1.0e-6) {
                train.setSpeed(0.0);
            }
        }

        if (dvWorld == null || dvWorld.lengthSquared() <= 1.0e-18) {
            return;
        }

        applyDeltaVelocityAsImpulse(subLevel, handle, dvWorld);

        // Apply matching per-body mass * dvWorld impulse to every attached GhostWheelBody rigid body
        for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(subLevel.getUniqueId())) {
            SubLevel wheelRaw = container.getSubLevel(wheelId);
            if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                if (wheelHandle != null) {
                    applyDeltaVelocityAsImpulse(wheelSub, wheelHandle, dvWorld);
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

    private static void applyInitialSpeedSafely(
            ServerSubLevelContainer container,
            SableTrain train,
            ServerSubLevel subLevel,
            double targetSpeedBps,
            @Nullable ObservationContext obs
    ) {
        RigidBodyHandle handle = RigidBodyHandle.of(subLevel);
        if (handle == null) {
            return;
        }
        Vector3d tangent = SableTrainDriver.railTangent(train.car());
        if (tangent == null || tangent.lengthSquared() < 1.0e-9) {
            return;
        }
        tangent.normalize();
        int sign = obs != null ? obs.travelSign() : 1;
        double signedTargetBps = targetSpeedBps * sign;

        Vector3d currentVel = handle.getLinearVelocity(new Vector3d());
        Vector3d railVel = SableTrainDriver.railVelocityUnder(subLevel, train.car());
        double currentAlong = new Vector3d(currentVel).sub(railVel).dot(tangent);
        Vector3d deltaVel = new Vector3d(tangent).mul(signedTargetBps - currentAlong);

        handle.addLinearAndAngularVelocity(deltaVel, new Vector3d());
        // Match linear velocity on all attached GhostWheelBodies so hinge constraints do not absorb launch momentum
        for (UUID wheelId : GhostWheelBodies.wheelBodiesOf(subLevel.getUniqueId())) {
            SubLevel wheelRaw = container.getSubLevel(wheelId);
            if (wheelRaw instanceof ServerSubLevel wheelSub && !wheelSub.isRemoved()) {
                RigidBodyHandle wheelHandle = RigidBodyHandle.of(wheelSub);
                if (wheelHandle != null) {
                    Vector3d wVel = wheelHandle.getLinearVelocity(new Vector3d());
                    double wAlong = new Vector3d(wVel).sub(railVel).dot(tangent);
                    Vector3d wDelta = new Vector3d(tangent).mul(signedTargetBps - wAlong);
                    wheelHandle.addLinearAndAngularVelocity(wDelta, new Vector3d());
                }
            }
        }
        // Synchronize SableTrain#speed (blocks/tick) so Loconautics READBACK_CAP does not oppose the launch
        train.setSpeed(signedTargetBps / 20.0);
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

    @Nullable
    private static Vector3d resolveBrakingAxis(SableTrain train, Vector3d relVel) {
        if (!train.isDerailed() && !train.isTrackless() && train.car() != null) {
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
}
