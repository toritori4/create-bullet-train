package com.example.bullettrain.control;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.debug.Phase0aTelemetryLogger;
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
    private final SplineChunkPreloader preloader;
    private final ProtectionEnvelopeController envelopeController;
    private final Phase0aTelemetryLogger telemetryLogger;
    private final TrainPhysicsBridge physicsBridge;

    private final Map<UUID, TrackCursor> cursors = new HashMap<>();
    private final Map<UUID, SplineChunkPreloader.PreloadSnapshot> lastPreloadSnapshots = new HashMap<>();
    private final Map<UUID, ProtectionEnvelopeController.EnvelopeDecision> lastDecisions = new HashMap<>();

    private boolean registered;

    public Phase0aOrchestrator() {
        this.preloader = new SplineChunkPreloader();
        this.envelopeController = new ProtectionEnvelopeController();
        this.telemetryLogger = new Phase0aTelemetryLogger();
        this.physicsBridge = new TrainPhysicsBridge(this.envelopeController, this.telemetryLogger);
    }

    public void registerEvents() {
        if (registered) {
            return;
        }
        this.physicsBridge.registerEventListeners();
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
                preloader.removeTrain(level, id);
                envelopeController.removeTrain(id);
                physicsBridge.removeTrain(id);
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

        // 1. Observe tangential speed (READ-ONLY; never writes to RigidBodyHandle here)
        double signedSpeedBps = observeSignedSpeedBps(train, subLevel);
        double speedBps = Math.abs(signedSpeedBps);
        boolean isStopped = speedBps <= Phase0aConfig.stopSpeedThresholdBps();

        // 2. Update TrackCursor (derailment preserves last occupancy without re-projection)
        TrackCursor cursor = cursors.computeIfAbsent(trainId, id -> new TrackCursor());
        double rawDriverTargetBps = physicsBridge.getRawDriverTargetSpeedBps(trainId);
        boolean allowStandstillSwitch = !preloader.isPermitFrozen(trainId) && !telemetryLogger.isRecording();
        cursor.update(train, subLevel, signedSpeedBps, rawDriverTargetBps, allowStandstillSwitch);

        // 3. Update SplineChunkPreloader (Tier 1 kept after stop, Sticky Permit Tier 2, propagated effective chunks, d_ready)
        SplineChunkPreloader.PreloadSnapshot preload = preloader.update(level, trainId, cursor, obsTick, isStopped);
        lastPreloadSnapshots.put(trainId, preload);

        // 4. Verify structural identity / generation continuity
        boolean forwardPermitValid = !preload.permitFrozen()
                && !cursor.isDerailed()
                && preload.dReady() > Phase0aConfig.marginM() + 1.0;
        physicsBridge.verifyStructuralIdentity(train, subLevel, isStopped, cursor.isDerailed(), forwardPermitValid);

        // 5. Evaluate ProtectionEnvelopeController stopping equation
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

        // 6. Emit versioned PhysicsCommand for next tick (targetTick = obsTick + 1)
        long cmdGen = physicsBridge.getControllerGeneration(trainId);
        TrainPhysicsBridge.PhysicsCommand command = new TrainPhysicsBridge.PhysicsCommand(
                physicsBridge.nextCommandId(),
                targetTick,
                cmdGen,
                decision.allowedTraction(),
                decision.brakeAccel()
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
                cursor.lastTravelSign()
        );
        physicsBridge.submitCommand(trainId, command, obs);
    }

    private void onServerStopping(ServerStoppingEvent event) {
        CreateBulletTrain.LOGGER.info("[Phase0A] Server stopping — closing telemetry and releasing HSR chunk tickets");
        telemetryLogger.stop();
        preloader.clearAll(event.getServer());
        envelopeController.clearAll();
        physicsBridge.clearAll();
        cursors.clear();
        lastPreloadSnapshots.clear();
        lastDecisions.clear();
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
}
