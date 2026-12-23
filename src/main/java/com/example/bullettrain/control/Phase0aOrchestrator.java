package com.example.bullettrain.control;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CatenaryTapStrategy;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.bridge.cee.FeederTopologyIndex;
import com.example.bullettrain.bridge.cee.NeoForgeCeeCircuitBridge;
import com.example.bullettrain.bridge.cee.RegenAbsorberDevice;
import com.example.bullettrain.bridge.loconautics.ExperimentalPhysicalRollController;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.datapack.RollingStockProfile;
import com.example.bullettrain.datapack.RollingStockProfileManager;
import com.example.bullettrain.debug.Phase0aTelemetryLogger;
import com.example.bullettrain.debug.Phase0bTelemetryLogger;
import com.example.bullettrain.debug.Phase1aTelemetryLogger;
import com.example.bullettrain.debug.Phase1bTelemetryLogger;
import com.example.bullettrain.debug.Phase2aTelemetryLogger;
import com.example.bullettrain.debug.Phase2bTelemetryLogger;
import com.example.bullettrain.catenary.CatenaryStringerManager;
import com.example.bullettrain.debug.Phase3aTelemetryLogger;
import com.example.bullettrain.debug.Phase3cTelemetryLogger;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.network.SyncCarriageVisualPayload;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import com.example.bullettrain.rollingstock.TiltingBogieController;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import com.simibubi.create.api.stress.BlockStressValues;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.lycoris.loconautics.content.analogcontroller.AnalogControllerBlockEntity;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.drive.ConsistPower;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.drive.TrainPropulsion;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.joml.Vector3d;

/**
 * Main-thread Phase 0A / 0B / 1A coordinator running strictly inside {@link LevelTickEvent.Post}.
 *
 * <p>NEVER writes forces or velocities to Sable rigid bodies; only observes consists, updates
 * {@link TrackCursor}, {@link SplineChunkPreloader}, {@link ProtectionEnvelopeController}, and
 * {@link CeeCircuitBridge}, and emits versioned {@link TrainPhysicsBridge.PhysicsCommand}s with
 * {@code targetTick = obs_tick + 1}.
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
    private final Phase1aTelemetryLogger phase1aTelemetryLogger;
    private final Phase1bTelemetryLogger phase1bTelemetryLogger;
    private final Phase2aTelemetryLogger phase2aTelemetryLogger;
    private final Phase2bTelemetryLogger phase2bTelemetryLogger;
    private final Phase3aTelemetryLogger phase3aTelemetryLogger;
    private final Phase3cTelemetryLogger phase3cTelemetryLogger;
    private final ExperimentalPhysicalRollController physicalRollController;
    private final TiltingBogieController tiltingController;
    private final TrainComputerMonitor computerMonitor;
    private final AtcController atcController;
    private final AtoController atoController;
    private final BlendedBrakeController blendedBrakeController;
    private final AerodynamicsModel aerodynamicsModel;
    private final EmuManualDriveController manualDriveController;
    private final CeeCircuitBridge ceeBridge;
    private final TrainPhysicsBridge physicsBridge;

    private final Map<UUID, TrackCursor> cursors = new HashMap<>();
    private final Map<UUID, Vector3d> preferredTravelDirs = new HashMap<>();
    private final Map<UUID, UUID> previousLeadTrainIds = new HashMap<>();
    private final Map<UUID, ResourceKey<Level>> consistDimensions = new HashMap<>();
    private final Map<UUID, TrainConsistSnapshot> lastConsists = new HashMap<>();
    private final Map<UUID, SplineChunkPreloader.PreloadSnapshot> lastPreloadSnapshots = new HashMap<>();
    private final Map<UUID, ProtectionEnvelopeController.EnvelopeDecision> lastDecisions = new HashMap<>();
    private final Map<UUID, CeeCircuitBridge.Step15Observation> lastStep15 = new HashMap<>();
    private final Map<UUID, CeeCircuitBridge.ConsistStep15Observation> lastConsistStep15 = new HashMap<>();
    private final Map<UUID, CeeCircuitBridge.Phase4aEvaluation> lastPhase4a = new HashMap<>();
    private final Map<UUID, TiltingBogieController.ConsistDynamicsSnapshot> lastStage1bDynamics = new HashMap<>();
    private final Map<UUID, TrainComputerMonitor.ComputerSnapshot> lastComputerSnapshots = new HashMap<>();
    private final Map<UUID, AtcController.AtcSnapshot> lastAtcSnapshots = new HashMap<>();
    private final Map<UUID, AtoController.AtoCommand> lastAtoCommands = new HashMap<>();
    private final Map<UUID, BlendedBrakeController.BlendedBrakeSnapshot> lastBlendedBrakes = new HashMap<>();
    private final Map<UUID, AerodynamicsModel.AeroSnapshot> lastAeroSnapshots = new HashMap<>();
    private final Map<UUID, EmuManualDriveController.ManualDriveCommand> lastManualCommands = new HashMap<>();
    private final Map<UUID, RollingStockProfile> lastRollingStockProfiles = new HashMap<>();
    private final Map<UUID, SyncCarriageVisualPayload> lastSentCarVisuals = new HashMap<>();
    @Nullable
    private UUID selectedCommandConsistId;

    // Phase 0B / 1A / 2B per-consist test bench states
    private final Map<UUID, Double> benchLoadTargetsBps = new HashMap<>();
    private final Map<UUID, Double> regenInjectTargetsW = new HashMap<>();
    private final Map<UUID, Double> serviceBrakeDemands = new HashMap<>();
    private final Map<UUID, String> consistSoundProfiles = new HashMap<>();
    private volatile int vvvfClientRecordRunNo = 0;
    private final Map<UUID, Double> lastValidSignedVoltageV = new HashMap<>();
    private final Map<UUID, Double> lastTotalMass = new HashMap<>();
    private final Map<UUID, Double> launchHintSpeedsBps = new HashMap<>();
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
        this.phase1aTelemetryLogger = new Phase1aTelemetryLogger();
        this.phase1bTelemetryLogger = new Phase1bTelemetryLogger();
        this.phase2aTelemetryLogger = new Phase2aTelemetryLogger();
        this.phase2bTelemetryLogger = new Phase2bTelemetryLogger();
        this.phase3aTelemetryLogger = new Phase3aTelemetryLogger();
        this.phase3cTelemetryLogger = new Phase3cTelemetryLogger();
        this.physicalRollController = new ExperimentalPhysicalRollController();
        this.tiltingController = new TiltingBogieController();
        this.computerMonitor = new TrainComputerMonitor();
        this.atcController = new AtcController();
        this.atoController = new AtoController();
        this.blendedBrakeController = new BlendedBrakeController();
        this.aerodynamicsModel = new AerodynamicsModel();
        this.manualDriveController = new EmuManualDriveController();
        this.ceeBridge = new NeoForgeCeeCircuitBridge();
        this.physicsBridge = new TrainPhysicsBridge(
                this.envelopeController,
                this.telemetryLogger,
                this.phase0bTelemetryLogger,
                this.phase1aTelemetryLogger,
                this.phase1bTelemetryLogger,
                this.phase2aTelemetryLogger,
                this.phase2bTelemetryLogger,
                this.phase3aTelemetryLogger
        );
        this.physicsBridge.attachPhase3cComponents(this.phase3cTelemetryLogger, this.physicalRollController);
    }

    public void registerEvents() {
        if (registered) {
            return;
        }
        this.physicsBridge.registerEventListeners();
        this.ceeBridge.registerEvents();
        CatenaryStringerManager.bindCeeBridge(this.ceeBridge);
        NeoForge.EVENT_BUS.addListener(this::onLevelTickPost);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onPlayerChangedDimension);
        registered = true;
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp && sp.level() instanceof ServerLevel sl) {
            HighSpeedTrackSavedData.get(sl).syncFullToPlayer(sl, sp);
        }
    }

    private void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp && sp.level() instanceof ServerLevel sl) {
            HighSpeedTrackSavedData.get(sl).syncFullToPlayer(sl, sp);
        }
    }

    public void onCommonSetup() {
        this.physicsBridge.registerCartLifecycleListener();
        BlockStressValues.IMPACTS.register(ModBlocks.TRAIN_COMPUTER.get(), Phase2Config::computerStressImpactPerRpm);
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

    public Phase1aTelemetryLogger phase1aTelemetryLogger() {
        return phase1aTelemetryLogger;
    }

    public Phase1bTelemetryLogger phase1bTelemetryLogger() {
        return phase1bTelemetryLogger;
    }

    public Phase2aTelemetryLogger phase2aTelemetryLogger() {
        return phase2aTelemetryLogger;
    }

    public Phase2bTelemetryLogger phase2bTelemetryLogger() {
        return phase2bTelemetryLogger;
    }

    public Phase3aTelemetryLogger phase3aTelemetryLogger() {
        return phase3aTelemetryLogger;
    }

    public Phase3cTelemetryLogger phase3cTelemetryLogger() {
        return phase3cTelemetryLogger;
    }

    public ExperimentalPhysicalRollController physicalRollController() {
        return physicalRollController;
    }

    @Nullable
    public RollingStockProfile getLastRollingStockProfile(UUID consistId) {
        return lastRollingStockProfiles.get(consistId);
    }

    public BlendedBrakeController blendedBrakeController() {
        return blendedBrakeController;
    }

    public AerodynamicsModel aerodynamicsModel() {
        return aerodynamicsModel;
    }

    public TrainComputerMonitor computerMonitor() {
        return computerMonitor;
    }

    public AtcController atcController() {
        return atcController;
    }

    public AtoController atoController() {
        return atoController;
    }

    public TiltingBogieController tiltingController() {
        return tiltingController;
    }

    public CeeCircuitBridge ceeBridge() {
        return ceeBridge;
    }

    public TrainPhysicsBridge physicsBridge() {
        return physicsBridge;
    }

    public boolean isAnyRecordingActive() {
        return telemetryLogger.isRecording()
                || phase0bTelemetryLogger.isRecording()
                || phase1aTelemetryLogger.isRecording()
                || phase1bTelemetryLogger.isRecording()
                || phase2aTelemetryLogger.isRecording()
                || phase2bTelemetryLogger.isRecording()
                || phase3aTelemetryLogger.isRecording()
                || phase3cTelemetryLogger.isRecording();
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

        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        ResourceKey<Level> dim = level.dimension();

        List<TrainConsistSnapshot> consists = TrainConsistSnapshot.discoverConsists(
                level, container, preferredTravelDirs, previousLeadTrainIds
        );

        Set<UUID> liveConsistsInThisLevel = new HashSet<>();
        for (TrainConsistSnapshot consist : consists) {
            UUID consistId = consist.consistId();
            liveConsistsInThisLevel.add(consistId);
            consistDimensions.put(consistId, dim);
            lastConsists.put(consistId, consist);
            previousLeadTrainIds.put(consistId, consist.leadCar().trainId());
        }
        preloader.syncMultiConsistBudget(lastConsists.size());
        for (TrainConsistSnapshot consist : consists) {
            tickConsist(level, consist, consists.size(), obsTick, targetTick);
        }

        // Prune consists in this dimension that no longer exist (removed or merged into another consistId)
        Set<UUID> allLiveTrainIds = new HashSet<>();
        for (SableTrain t : SableTrainRegistry.all()) {
            if (!t.isGhost()) {
                allLiveTrainIds.add(t.id());
            }
        }
        if (!cursors.isEmpty()) {
            List<UUID> removed = new ArrayList<>();
            for (UUID id : cursors.keySet()) {
                ResourceKey<Level> trackedDim = consistDimensions.get(id);
                boolean staleInThisLevel = dim.equals(trackedDim) && !liveConsistsInThisLevel.contains(id);
                boolean goneGlobally = !allLiveTrainIds.contains(id);
                if (staleInThisLevel || goneGlobally) {
                    removed.add(id);
                }
            }
            List<TrainConsistSnapshot> removedSnapshots = new ArrayList<>();
            for (UUID id : removed) {
                cursors.remove(id);
                preferredTravelDirs.remove(id);
                previousLeadTrainIds.remove(id);
                consistDimensions.remove(id);
                TrainConsistSnapshot removedSnap = lastConsists.remove(id);
                if (removedSnap != null) {
                    removedSnapshots.add(removedSnap);
                }
                lastPreloadSnapshots.remove(id);
                lastDecisions.remove(id);
                lastStep15.remove(id);
                lastConsistStep15.remove(id);
                lastPhase4a.remove(id);
                lastStage1bDynamics.remove(id);
                lastComputerSnapshots.remove(id);
                lastAtcSnapshots.remove(id);
                lastAtoCommands.remove(id);
                lastBlendedBrakes.remove(id);
                lastAeroSnapshots.remove(id);
                lastManualCommands.remove(id);
                lastRollingStockProfiles.remove(id);
                benchLoadTargetsBps.remove(id);
                regenInjectTargetsW.remove(id);
                serviceBrakeDemands.remove(id);
                consistSoundProfiles.remove(id);
                lastValidSignedVoltageV.remove(id);
                lastTotalMass.remove(id);
                launchHintSpeedsBps.remove(id);
                if (id.equals(selectedCommandConsistId)) {
                    selectedCommandConsistId = null;
                }
                manualDriveController.removeConsist(id);
                RollingStockProfileManager.clearConsistProfile(id);
                TrainConsistSnapshot.setVirtualEquipmentOverride(id, null);
                tiltingController.setBogeyOverride(id, null);
                preloader.removeTrain(level, id);
                envelopeController.removeTrain(id);
                computerMonitor.removeTrain(id);
                atcController.removeTrain(id);
                atoController.removeTrain(id);
                blendedBrakeController.removeTrain(id);
                aerodynamicsModel.removeTrain(id);
                physicsBridge.removeTrain(id);
                ceeBridge.removeTrain(id);
            }
            if (!removedSnapshots.isEmpty()) {
                Set<UUID> liveSubLevelIds = new HashSet<>();
                for (TrainConsistSnapshot liveSnap : lastConsists.values()) {
                    for (TrainConsistSnapshot.CarSnapshot car : liveSnap.canonicalCars()) {
                        if (car.subLevelId() != null) {
                            liveSubLevelIds.add(car.subLevelId());
                        }
                    }
                }
                for (TrainConsistSnapshot removedSnap : removedSnapshots) {
                    for (TrainConsistSnapshot.CarSnapshot car : removedSnap.canonicalCars()) {
                        UUID subId = car.subLevelId();
                        if (subId != null && !liveSubLevelIds.contains(subId)) {
                            TrainConsistSnapshot.invalidateCarEquipmentCache(subId);
                            tiltingController.removeCar(subId);
                            physicalRollController.removeCar(subId);
                            lastSentCarVisuals.remove(subId);
                        }
                    }
                }
            }
        }
    }

    private void tickConsist(
            ServerLevel level,
            TrainConsistSnapshot consist,
            int activeConsistCount,
            long obsTick,
            long targetTick
    ) {
        UUID consistId = consist.consistId();

        // =====================================================================
        // Step 1: Observe mass-weighted consist velocity, total mass, TrackCursor
        //         (READ-ONLY; never writes to RigidBodyHandle here)
        // =====================================================================
        Vector3d consistRelVelWorld = observeConsistRelVelWorld(consist);
        double speedBps = observeConsistSpeedMagBps(consist, consistRelVelWorld);
        boolean isStopped = speedBps <= Phase0aConfig.stopSpeedThresholdBps();
        double totalMass = consist.totalMass();
        lastTotalMass.put(consistId, totalMass);

        TrackCursor cursor = cursors.computeIfAbsent(consistId, id -> new TrackCursor());
        double manualDirHintBps = manualDriveController.computeStandstillDirectionHintBps(consist, consistRelVelWorld, speedBps);
        double rawDriverTargetBps = Math.abs(manualDirHintBps) > 0.05
                ? manualDirHintBps
                : physicsBridge.getRawDriverTargetSpeedBps(consistId);
        boolean allowStandstillSwitch = !preloader.isPermitFrozen(consistId) && !isAnyRecordingActive();
        cursor.updateConsist(consist, consistRelVelWorld, rawDriverTargetBps, allowStandstillSwitch);
        preferredTravelDirs.put(consistId, cursor.travelDirCopy());

        // =====================================================================
        // Step 1.5: Propulsion Mode Branch (Stage 3A §1.3) + Multi-Car CEE Sensing
        //           NON_ELECTRIFIED (totalTractionMotors == 0) completely skips CEE.
        // =====================================================================
        boolean isElectrifiedEmu = consist.isElectrifiedEmu();
        boolean ceeEnabled = Phase0bConfig.enabled() && isElectrifiedEmu;
        CeeCircuitBridge.ConsistStep15Observation consistStep15 = null;
        CeeCircuitBridge.Step15Observation primaryStep15 = null;
        if (ceeEnabled) {
            consistStep15 = ceeBridge.step15ObserveConsist(level, consist, obsTick);
            primaryStep15 = consistStep15.primaryStep15();
            lastConsistStep15.put(consistId, consistStep15);
            lastStep15.put(consistId, primaryStep15);
        } else if (Phase0bConfig.enabled() && !isElectrifiedEmu) {
            ceeBridge.bypassNonElectrifiedConsist(level, consistId);
            lastConsistStep15.remove(consistId);
            lastStep15.remove(consistId);
            lastPhase4a.remove(consistId);
        }

        // =====================================================================
        // Step 2: Multi-car dynamic chunk preloader (all cars Tier 1 + 3-point
        //         compression) & Phase 0A stopping protection envelope
        // =====================================================================
        Double benchTargetBps = benchLoadTargetsBps.get(consistId);
        Double testDriveBps = physicsBridge.getTestDriveSpeedBps(consistId);
        Double rawExternalDriveBps = physicsBridge.getRawExternalDriveSpeedBps(consistId);
        double atoHintBps = atoController.isEnabled(consistId) ? Phase2Config.operationalMaxSpeedBps() : 0.0;
        double launchHintBps = Math.max(
                Math.max(benchTargetBps != null ? benchTargetBps : 0.0, atoHintBps),
                Math.max(
                        Math.max(testDriveBps != null ? testDriveBps : 0.0, rawExternalDriveBps != null ? rawExternalDriveBps : 0.0),
                        launchHintSpeedsBps.getOrDefault(consistId, 0.0)
                )
        );
        if (isStopped && benchTargetBps == null && testDriveBps == null && rawExternalDriveBps == null && !atoController.isEnabled(consistId)) {
            launchHintSpeedsBps.remove(consistId);
        }

        SplineChunkPreloader.PreloadSnapshot preload = preloader.update(
                level,
                consistId,
                cursor,
                consist.allCarWorldBoxes(),
                obsTick,
                isStopped,
                speedBps,
                launchHintBps
        );
        lastPreloadSnapshots.put(consistId, preload);

        boolean derailed = cursor.isDerailed() || consist.anyDerailed();
        boolean forwardPermitValid = !preload.permitFrozen()
                && !derailed
                && preload.dReady() > Phase0aConfig.marginM() + 1.0;
        physicsBridge.verifyConsistIdentity(consist, isStopped, forwardPermitValid);

        boolean genPending = physicsBridge.isGenerationReestablishRequired(consistId);
        ProtectionEnvelopeController.EnvelopeDecision decision = envelopeController.evaluate(
                consistId,
                speedBps,
                preload.dReady(),
                preload.permitFrozen(),
                derailed,
                genPending
        );
        lastDecisions.put(consistId, decision);

        // =====================================================================
        // Step 2B-pre (Stage 2A): Evaluate TrainComputer 3-axis status & EB latch BEFORE tilting
        //                         so Active Tilting strictly requires 128 RPM (atoOperational) and
        //                         falls back safely to Passive Tilting when offline/unequipped.
        // =====================================================================
        boolean phase2Enabled = Phase2Config.enabled();
        boolean controlLinkActive = consistStep15 == null || consistStep15.controlLinkActive();
        TrainComputerMonitor.ComputerSnapshot computer = phase2Enabled
                ? computerMonitor.evaluate(consist, speedBps, controlLinkActive, atoController.isEnabled(consistId))
                : TrainComputerMonitor.ComputerSnapshot.unequipped();
        // B-02: Survival driver cab EB reset — holding Space for 1.0 s (20 ticks) at standstill after
        // restoring SU/comm releases the TrainComputer EB latch and notifies the seated driver.
        if (phase2Enabled && computer.ebLatched()) {
            ServerPlayer spaceDriver = findSpaceHoldingDriver(level, consist);
            boolean healthyStandstillHold = spaceDriver != null
                    && isStopped
                    && !computer.suLost()
                    && !computer.commLost();
            if (computerMonitor.tickSpaceHoldReset(consistId, healthyStandstillHold)) {
                TrainComputerMonitor.ResetResult rr = computerMonitor.tryResetEmergencyBrake(consistId, speedBps);
                sendComputerResetFeedback(spaceDriver, rr);
                if (rr.released()) {
                    computer = computerMonitor.evaluate(consist, speedBps, controlLinkActive, atoController.isEnabled(consistId));
                }
            }
        } else if (phase2Enabled) {
            computerMonitor.tickSpaceHoldReset(consistId, false);
        }
        lastComputerSnapshots.put(consistId, computer);
        boolean activeTiltAllowed = !phase2Enabled || computer.atoOperational();

        // =====================================================================
        // Step 2B (Stage 1B + Stage 3C): RollingStockProfile resolution + Continuous cant,
        //         turnout, roll-rate, tilting bogey & hunting
        // =====================================================================
        String persistedProfileId = computerMonitor.findPersistedProfileId(consist);
        TiltingBogieController.ConsistDynamicsSnapshot prevStage1b = lastStage1bDynamics.get(consistId);
        BogeyTier priorBogeyTier = prevStage1b != null ? prevStage1b.dominantBogeyTier() : BogeyTier.HIGH_SPEED;
        RollingStockProfile profile = RollingStockProfileManager.resolveForConsist(
                consistId,
                consist.propulsionMode(),
                priorBogeyTier,
                persistedProfileId
        );
        long profileReloadGen = RollingStockProfileManager.reloadGeneration();

        TiltingBogieController.ConsistDynamicsSnapshot stage1b =
                tiltingController.evaluateConsist(level, consist, cursor, speedBps, profile, activeTiltAllowed);
        if (stage1b.dominantBogeyTier() != priorBogeyTier) {
            RollingStockProfile refined = RollingStockProfileManager.resolveForConsist(
                    consistId,
                    consist.propulsionMode(),
                    stage1b.dominantBogeyTier(),
                    persistedProfileId
            );
            if (!refined.id().equals(profile.id())) {
                profile = refined;
                stage1b = tiltingController.evaluateConsist(level, consist, cursor, speedBps, profile, activeTiltAllowed);
            }
        }
        lastStage1bDynamics.put(consistId, stage1b);
        lastRollingStockProfiles.put(consistId, profile);

        // Publish read-only per-carriage roll targets for Path A experimental physical roll evaluator
        // (actual PoseTweak / RailGlue.CONSTRAINTS mutations occur strictly in ForgeSablePrePhysicsTickEvent LOW).
        for (TiltingBogieController.CarDynamics cd : stage1b.perCar()) {
            physicalRollController.publishTarget(
                    cd.subLevelId(),
                    cd.cantRad() + cd.tiltActualRad(),
                    cd.innerRailLiftBlocks(),
                    cd.worldFwdX(),
                    cd.worldFwdZ()
            );
        }

        // =====================================================================
        // Step 2C (Stage 2A): Digital ATC & ATO
        //                     Strict Priority: [1] Server Engine Protection > [2] Digital ATC > [3] ATO / Manual
        // =====================================================================

        AtcController.AtcSnapshot atc = phase2Enabled
                ? atcController.evaluate(
                        level,
                        consist,
                        cursor,
                        speedBps,
                        computer,
                        lastConsists,
                        cursors,
                        obsTick,
                        stage1b.dominantBogeyTier(),
                        profile)
                : AtcController.AtcSnapshot.inactive();
        lastAtcSnapshots.put(consistId, atc);

        double profileOpMaxBps = Math.min(
                Math.min(Phase0bConfig.maxSpeedCapBps(), Phase2Config.operationalMaxSpeedBps()),
                profile.propulsion().operationalMaxSpeedBps()
        );
        double engineCeilingBps = Math.min(
                decision.envSpeedBps(),
                Math.min(
                        Double.isFinite(stage1b.effectiveSpeedLimitBps()) ? stage1b.effectiveSpeedLimitBps() : Double.POSITIVE_INFINITY,
                        profileOpMaxBps
                )
        );
        AtoController.AtoCommand ato = phase2Enabled
                ? atoController.evaluate(consistId, cursor, speedBps, computer, atc, engineCeilingBps)
                : AtoController.AtoCommand.off();
        lastAtoCommands.put(consistId, ato);

        // =====================================================================
        // Step 2D (Stage 2B + Stage 3C): Davis aerodynamic resistance cache & tunnel/hood sensing
        // =====================================================================
        AerodynamicsModel.AeroSnapshot aero = phase2Enabled
                ? aerodynamicsModel.evaluate(level, consist, cursor, speedBps, totalMass, profile, profileReloadGen)
                : AerodynamicsModel.AeroSnapshot.disabled(speedBps);
        lastAeroSnapshots.put(consistId, aero);

        // =====================================================================
        // Step 3 (Phase 4A): Non-blocking CEE snapshot consumption & TTL check
        // =====================================================================
        CeeCircuitBridge.Phase4aEvaluation p4a = null;
        if (ceeEnabled && consistStep15 != null) {
            p4a = ceeBridge.phase4aConsumeConsistNonBlocking(consistId, consistStep15, obsTick);
            lastPhase4a.put(consistId, p4a);
            if (p4a.resultValid() && p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV()) {
                lastValidSignedVoltageV.put(consistId, p4a.signedWireVoltageV());
            }
        }

        // =====================================================================
        // Step 4: Protection-prioritized arbitration & real-scale power model
        // =====================================================================
        double regenTargetW = regenInjectTargetsW.getOrDefault(consistId, 0.0);
        Double manualServiceBrake = serviceBrakeDemands.get(consistId);
        boolean benchActive = benchTargetBps != null && benchTargetBps > 0.0;

        boolean usePhase1PowerModel = Phase1Config.enabled() && !phase0bTelemetryLogger.isRecording();
        double powerScale = usePhase1PowerModel
                ? Phase1Config.mechanicalPowerScale()
                : Phase0bConfig.mechanicalPowerScale();

        double finalAllowedTraction = decision.allowedTraction();
        double finalBrakeAccel = decision.brakeAccel();
        boolean ceePropulsionActive = false;
        double ceeTractionAccel = 0.0;
        boolean atoFinalApproachActive = false;
        boolean engineProtectionOrEb = false;
        String activeControlLayer = "manual";
        double effectiveControlLimitBps = engineCeilingBps;

        // [1] Server Engine Protection (ProtectionEnvelopeController + EB Latch + Stage 1B dynamic limits)
        if (decision.allowedTraction() <= 0.0 || decision.brakeAccel() > 0.0) {
            activeControlLayer = "engine_protection";
            engineProtectionOrEb = true;
        }
        if (computer.ebLatched()) {
            // Server-side EB latch (Spec §3.3): unconditional guaranteed braking >= b_min, traction = 0
            finalAllowedTraction = 0.0;
            finalBrakeAccel = Math.max(finalBrakeAccel, Phase0aConfig.bMin());
            activeControlLayer = "engine_eb_latch";
            effectiveControlLimitBps = 0.0;
            engineProtectionOrEb = true;
        }

        // Stage 1B dynamic speed limit enforcement (roll-rate, turnout, curve derailment, hunting cap):
        // Protection hierarchy guarantees speed never exceeds dynamic track/bogey ceilings.
        // Mild overspeed (+0.25..+3.0 b/s) on curves/turnouts uses proportional service braking (1.5..3.5 b/s^2),
        // while severe overspeed (> +3.0 b/s) or hunting ceiling immediately enforces b_min (6.0 b/s^2).
        double stage1bLimitBps = stage1b.effectiveSpeedLimitBps();
        double effectiveBenchTargetBps = benchTargetBps != null ? benchTargetBps : 0.0;
        if (Double.isFinite(stage1bLimitBps)) {
            if (benchTargetBps != null) {
                effectiveBenchTargetBps = Math.min(benchTargetBps, stage1bLimitBps);
            }
            double stage1bOverspeed = speedBps - stage1bLimitBps;
            boolean huntingLimited = "hunting".equals(stage1b.activeSpeedLimitReason());
            if (stage1bOverspeed > 3.0 || (huntingLimited && stage1bOverspeed > 0.25)) {
                finalAllowedTraction = 0.0;
                finalBrakeAccel = Math.max(finalBrakeAccel, Phase0aConfig.bMin());
                engineProtectionOrEb = true;
                if ("manual".equals(activeControlLayer)) {
                    activeControlLayer = "engine_track_limit";
                }
            } else if (stage1bOverspeed > 0.25) {
                finalAllowedTraction = 0.0;
                double frac = Mth.clamp((stage1bOverspeed - 0.25) / (3.0 - 0.25), 0.0, 1.0);
                double stagedBrake = 1.5 + 2.0 * frac;
                finalBrakeAccel = Math.max(finalBrakeAccel, stagedBrake);
                if ("manual".equals(activeControlLayer)) {
                    activeControlLayer = "engine_track_limit";
                }
            } else if (stage1bOverspeed > 0.0) {
                finalAllowedTraction = 0.0;
                if ("manual".equals(activeControlLayer)) {
                    activeControlLayer = "engine_track_limit";
                }
            }
        }

        // [2] Digital ATC (strictly subordinate to [1] Server Engine Protection)
        if (atc.atcActive()) {
            effectiveControlLimitBps = Math.min(effectiveControlLimitBps, atc.atcSpeedLimitBps());
            if (benchTargetBps != null) {
                effectiveBenchTargetBps = Math.min(effectiveBenchTargetBps, atc.atcSpeedLimitBps());
            }
            // B-06: Apply Digital ATC braking via Math.max even when Stage 1B mild overspeed or
            // ProtectionEnvelopeController hysteresis already zeroed traction (never skip block-occupancy / TSR braking).
            if (atc.recommendedBrakeAccelBps2() > 0.0 || speedBps > atc.atcSpeedLimitBps() + 0.05) {
                double atcBrake = Math.max(0.5, atc.recommendedBrakeAccelBps2());
                finalAllowedTraction = 0.0;
                boolean atcDominant = !engineProtectionOrEb && atcBrake >= finalBrakeAccel;
                finalBrakeAccel = Math.max(finalBrakeAccel, atcBrake);
                if (atcDominant) {
                    activeControlLayer = "digital_atc";
                }
            } else if (atc.deadSectionNotice() && finalAllowedTraction > 0.0 && finalBrakeAccel <= 0.0) {
                // Dead-section advance notice: cut traction for coasting through neutral zone
                finalAllowedTraction = 0.0;
                activeControlLayer = "digital_atc_dead_section";
            }
        }

        // [3] ATO (strictly subordinate to [1] Server Engine Protection and [2] Digital ATC)
        boolean atoDrivingTraction = false;
        if (ato.atoActive() && finalBrakeAccel <= 0.0) {
            if (ato.commandedBrakeAccelBps2() > 0.0) {
                // ATO braking is always safer than coasting (allowed even during dead-section traction cutout)
                finalAllowedTraction = 0.0;
                finalBrakeAccel = ato.commandedBrakeAccelBps2();
                atoFinalApproachActive = ato.finalApproachClampRelax();
                activeControlLayer = "ato_" + ato.phase().wireName();
            } else if (finalAllowedTraction > 0.0) {
                activeControlLayer = "ato_" + ato.phase().wireName();
                if (ato.commandedTractionAccelBps2() > 0.0) {
                    atoDrivingTraction = true;
                }
            }
        }

        // Optional Stage 2B direct service-brake bench demand (subordinate to [1] Engine Protection / EB)
        if (!engineProtectionOrEb && manualServiceBrake != null && manualServiceBrake > 0.0) {
            finalAllowedTraction = 0.0;
            finalBrakeAccel = Math.max(finalBrakeAccel, manualServiceBrake);
            atoDrivingTraction = false;
            if ("manual".equals(activeControlLayer) || activeControlLayer.startsWith("ato_")) {
                activeControlLayer = "blended_service_brake";
            }
        }

        // Stage 3D-2 Pre-Polish §4: ELECTRIFIED_EMU manual AnalogController bridge (subordinate to [1] Protection & [2] ATC).
        // Fixes Loconautics S-key forward acceleration by driving CEE traction + 3-stage blended braking directly.
        EmuManualDriveController.ManualDriveCommand manualCmd = manualDriveController.evaluate(
                consist,
                consistRelVelWorld,
                speedBps,
                effectiveControlLimitBps,
                ato.atoActive(),
                benchActive
        );
        lastManualCommands.put(consistId, manualCmd);
        if (!engineProtectionOrEb && manualCmd.requestsBrake()) {
            finalAllowedTraction = 0.0;
            finalBrakeAccel = Math.max(finalBrakeAccel, manualCmd.serviceBrakeBps2());
            atoDrivingTraction = false;
            if ("manual".equals(activeControlLayer)) {
                activeControlLayer = "manual_analog_" + manualCmd.intent().name().toLowerCase(Locale.ROOT);
            }
        }
        boolean manualAnalogActive = isElectrifiedEmu && manualCmd.active();
        boolean manualAnalogTraction = manualAnalogActive
                && manualCmd.requestsTraction()
                && finalAllowedTraction > 0.0
                && finalBrakeAccel <= 0.0;

        double extraAeroDrag = aero.extraAeroDragAccelBps2();
        boolean nonElectrifiedMode = !isElectrifiedEmu;
        double nonElectrifiedClampLimitBps = Double.POSITIVE_INFINITY;
        double nonElectrifiedCurveLiftBps = 0.0;
        int activeEnergizedMotors = (isElectrifiedEmu && p4a != null) ? p4a.activeEnergizedMotors() : 0;

        if (nonElectrifiedMode) {
            // Stage 3A NON_ELECTRIFIED external-drive mode:
            // Normal drive leaves Loconautics HIGH un-bypassed (with optional Stage 1 targetSpeed ceiling clamp);
            // Stage 2 hard hsrIntervening (powered=false + b_min=6.0) engages immediately on any protection /
            // hunting / curve / turnout / permit / EB / ATC trigger.
            ceePropulsionActive = false;
            ceeTractionAccel = 0.0;
            nonElectrifiedClampLimitBps = effectiveControlLimitBps;
            nonElectrifiedCurveLiftBps = resolveNonElectrifiedCurveLiftBps(
                    consist,
                    stage1b,
                    effectiveControlLimitBps
            );
            if (Double.isFinite(effectiveControlLimitBps)) {
                double hardMargin = Phase3Config.nonElectrifiedOverspeedBrakeMarginBps();
                double nonElecOverspeed = speedBps - effectiveControlLimitBps;
                boolean huntingLimited = "hunting".equals(stage1b.activeSpeedLimitReason());
                if (nonElecOverspeed > 3.0 || (huntingLimited && nonElecOverspeed > hardMargin)) {
                    finalAllowedTraction = 0.0;
                    finalBrakeAccel = Math.max(finalBrakeAccel, Phase0aConfig.bMin());
                    engineProtectionOrEb = true;
                    if ("manual".equals(activeControlLayer)) {
                        activeControlLayer = "engine_non_elec_overspeed";
                    }
                } else if (nonElecOverspeed > hardMargin) {
                    finalAllowedTraction = 0.0;
                    double frac = Mth.clamp((nonElecOverspeed - hardMargin) / Math.max(0.25, 3.0 - hardMargin), 0.0, 1.0);
                    double stagedBrake = 1.5 + 2.0 * frac;
                    finalBrakeAccel = Math.max(finalBrakeAccel, stagedBrake);
                    if ("manual".equals(activeControlLayer)) {
                        activeControlLayer = "engine_non_elec_overspeed";
                    }
                } else if (nonElecOverspeed > 0.0) {
                    finalAllowedTraction = 0.0;
                    if ("manual".equals(activeControlLayer)) {
                        activeControlLayer = "engine_non_elec_limit";
                    }
                }
            }
        } else if (ceeEnabled && consistStep15 != null && p4a != null) {
            boolean hvBreakerOpen = consistStep15.breakerMode() == HvBusCoupler.BreakerMode.OPEN;
            boolean hasAnyPantograph = consist.totalPantographs() > 0;
            boolean hasEnergizedMotors = !Phase3Config.enabled() || activeEnergizedMotors > 0;
            boolean ceeControlEnforced = benchActive
                    || manualAnalogActive
                    || !hasAnyPantograph
                    || phase0bTelemetryLogger.isRecording()
                    || phase1aTelemetryLogger.isRecording()
                    || phase3aTelemetryLogger.isRecording()
                    || phase3cTelemetryLogger.isRecording()
                    || hvBreakerOpen
                    || consistStep15.forceDisconnectActive()
                    || consistStep15.delayFaultActive()
                    || p4a.bridgingDetected();

            if (finalAllowedTraction <= 0.0 || finalBrakeAccel > 0.0) {
                // Phase 0A protection envelope / EB latch / ATC / ATO / service brake wins unconditionally
                ceePropulsionActive = false;
                ceeTractionAccel = 0.0;
            } else if (!hasAnyPantograph) {
                // Stage 3A-T4: Electrified EMU with traction_motor >= 1 and pantograph == 0 -> strictly unpowered (0 traction, 0 regen)
                finalAllowedTraction = 0.0;
                ceePropulsionActive = false;
                ceeTractionAccel = 0.0;
                if ("manual".equals(activeControlLayer) || activeControlLayer.startsWith("ato_")) {
                    activeControlLayer = "emu_no_pantograph";
                }
            } else if (atoDrivingTraction) {
                // ATO traction: draw real power through CEE from energized M-cars
                double atoCmdWithAero = ato.commandedTractionAccelBps2() + extraAeroDrag;
                if (p4a.resultValid() && !hvBreakerOpen && hasEnergizedMotors
                        && p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV()
                        && p4a.wireVoltageV() <= Phase1Config.busOvervoltageTripV()) {
                    double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
                    double mechPowerW = p4a.drawnPowerW() * Phase0bConfig.motorEfficiency();
                    double powerLimitedAccel = mechPowerW / Math.max(1.0e-6, totalMass * vEff * powerScale);
                    ceePropulsionActive = true;
                    ceeTractionAccel = Mth.clamp(
                            Math.min(atoCmdWithAero, powerLimitedAccel),
                            0.0,
                            Phase0bConfig.maxTractionAccelBps2()
                    );
                } else if (!Phase3Config.enabled()
                        && !consistStep15.anyPantoConnected()
                        && !consistStep15.wasEnergizedRecently()
                        && !hvBreakerOpen
                        && !consistStep15.forceDisconnectActive()
                        && !consistStep15.delayFaultActive()
                        && !p4a.bridgingDetected()) {
                    ceePropulsionActive = true;
                    ceeTractionAccel = Mth.clamp(atoCmdWithAero, 0.0, Phase0bConfig.maxTractionAccelBps2());
                } else {
                    finalAllowedTraction = 0.0;
                    ceePropulsionActive = false;
                    ceeTractionAccel = 0.0;
                }
            } else if (ceeControlEnforced) {
                if (p4a.resultValid() && !hvBreakerOpen && hasEnergizedMotors && p4a.wireVoltageV() <= Phase1Config.busOvervoltageTripV()) {
                    if ((benchActive || manualAnalogTraction) && regenTargetW <= 0.0) {
                        double targetSpeedBps = benchActive ? effectiveBenchTargetBps : manualCmd.targetSpeedBps();
                        double aDrag = Phase0bConfig.universalDragCoeff() * speedBps + extraAeroDrag;
                        double aReq = Mth.clamp(
                                aDrag + Phase0bConfig.cruiseSpeedKp() * (targetSpeedBps - speedBps),
                                0.0,
                                Phase0bConfig.maxTractionAccelBps2()
                        );
                        double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
                        double mechPowerW = p4a.drawnPowerW() * Phase0bConfig.motorEfficiency();
                        double powerLimitedAccel = mechPowerW / Math.max(1.0e-6, totalMass * vEff * powerScale);
                        ceePropulsionActive = true;
                        ceeTractionAccel = Mth.clamp(
                                Math.min(aReq, powerLimitedAccel),
                                0.0,
                                Phase0bConfig.maxTractionAccelBps2()
                        );
                    } else if (manualAnalogActive) {
                        // Mounted AnalogController coasting: keep HIGH bypass active with 0 traction so
                        // Loconautics Transmission/BearingAxle cannot inject stray acceleration.
                        ceePropulsionActive = true;
                        ceeTractionAccel = 0.0;
                    }
                } else {
                    // Invalid / HV breaker OPEN / disconnected / no energized motors / TTL-expired / gen-mismatched / bridging -> ZERO traction guaranteed
                    finalAllowedTraction = 0.0;
                    // B-01: During normal manual driving (!benchActive), keep HIGH bypass active with 0 traction
                    // so P-key pantograph lower, 1-panto air-section gaps, dead sections, and non-electrified track
                    // coast cleanly without Loconautics stray thrust or an unwanted b_min=6.0 EB slam.
                    ceePropulsionActive = manualAnalogActive && !benchActive;
                    ceeTractionAccel = 0.0;

                    if (!hvBreakerOpen) {
                        boolean plannedBbmBreak = consistStep15.anySwitchingBreak()
                                && !consistStep15.forceDisconnectActive()
                                && !consistStep15.delayFaultActive()
                                && !p4a.bridgingDetected();
                        boolean normalConnectHandshake = consistStep15.anyConnecting()
                                && consistStep15.maxConnectingTicks() <= (Phase0bConfig.maxResultAgeTicks() + 2)
                                && !consistStep15.forceDisconnectActive()
                                && !consistStep15.delayFaultActive()
                                && !p4a.bridgingDetected()
                                && !p4a.ttlExpired()
                                && !(p4a.resultGen() == consistStep15.circuitGen() && p4a.underVoltage());

                        if (!plannedBbmBreak && !normalConnectHandshake) {
                            boolean faultRecordingActive = benchActive
                                    || phase0bTelemetryLogger.isRecording()
                                    || phase1aTelemetryLogger.isRecording()
                                    || phase3aTelemetryLogger.isRecording()
                                    || phase3cTelemetryLogger.isRecording();
                            boolean hardFault = consistStep15.forceDisconnectActive()
                                    || consistStep15.delayFaultActive()
                                    || p4a.ttlExpired()
                                    || p4a.bridgingDetected();
                            boolean benchOrRecordingLostSupply = faultRecordingActive
                                    && ((consistStep15.wasEnergizedRecently() && !consistStep15.anyPantoConnected())
                                    || (benchActive && (!p4a.resultValid() || !hasEnergizedMotors)));
                            if (hardFault || benchOrRecordingLostSupply) {
                                ceePropulsionActive = false;
                                finalBrakeAccel = Math.max(finalBrakeAccel, Phase0aConfig.bMin());
                                engineProtectionOrEb = true;
                            }
                        }
                    }
                }
            }
        } else if (atoDrivingTraction && finalAllowedTraction > 0.0 && finalBrakeAccel <= 0.0 && !Phase3Config.enabled()) {
            ceePropulsionActive = true;
            ceeTractionAccel = Mth.clamp(
                    ato.commandedTractionAccelBps2() + extraAeroDrag,
                    0.0,
                    Phase0bConfig.maxTractionAccelBps2()
            );
        }

        // =====================================================================
        // Step 4B (Stage 2B + Stage 3A): 3-Stage Blended Service Brake + Layer [4] Invariant Guarantee
        // =====================================================================
        boolean serviceBrakingNow = !engineProtectionOrEb && finalBrakeAccel > 0.0;
        BlendedBrakeController.BlendedBrakeSnapshot blended = phase2Enabled
                ? blendedBrakeController.evaluate(
                        consistId,
                        finalBrakeAccel,
                        engineProtectionOrEb,
                        speedBps,
                        totalMass,
                        powerScale,
                        ceeEnabled,
                        isElectrifiedEmu,
                        activeEnergizedMotors,
                        profile.propulsion().motorRatedRegenPowerW(),
                        profile.propulsion().maxConsistTractionPowerW(),
                        consistStep15,
                        p4a,
                        obsTick
                )
                : BlendedBrakeController.BlendedBrakeSnapshot.idle(25.0, false, 25.0, 1.0);
        lastBlendedBrakes.put(consistId, blended);
        if (phase2Enabled && (engineProtectionOrEb || serviceBrakingNow)) {
            finalBrakeAccel = blended.totalAppliedBrakeBps2();
        }

        String activeBenchTag = resolveBenchTag(benchActive, benchTargetBps, regenTargetW, speedBps);

        TrainPhysicsBridge.Phase0bTickContext phase0bCtx = null;
        TrainPhysicsBridge.Phase1aTickContext phase1aCtx = null;
        if (ceeEnabled && consistStep15 != null && primaryStep15 != null && p4a != null) {
            phase0bCtx = new TrainPhysicsBridge.Phase0bTickContext(
                    consistStep15.circuitGen(),
                    p4a.resultGen(),
                    p4a.resultAgeTicks(),
                    p4a.resultValid(),
                    primaryStep15.feederId(),
                    consistStep15.anyPantoConnected(),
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
                    primaryStep15.pantoState(),
                    activeBenchTag
            );

            CeeCircuitBridge.PantoSnapshot p1 = consistStep15.panto1();
            CeeCircuitBridge.PantoSnapshot p2 = consistStep15.panto2();
            phase1aCtx = new TrainPhysicsBridge.Phase1aTickContext(
                    consist.carCount(),
                    consistStep15.circuitGen(),
                    p4a.resultGen(),
                    p4a.resultAgeTicks(),
                    p4a.resultValid(),
                    p1.feederId(),
                    p1.state(),
                    p1.connected(),
                    p2.feederId(),
                    p2.state(),
                    p2.connected(),
                    consistStep15.breakerMode(),
                    consistStep15.tieBreakerClosed(),
                    p4a.hvEnergizedUnits(),
                    consistStep15.controlLinkActive(),
                    p4a.bridgingDetected(),
                    p4a.mainThreadWaitNs(),
                    p4a.solverLatencyTicks(),
                    p4a.wireVoltageV(),
                    p4a.drawnCurrentA(),
                    p4a.maxPantoCurrentA(),
                    p4a.drawnPowerW(),
                    consist.consistLengthBlocks(),
                    preload.baselineLoadedChunks(),
                    preload.hsrAddedChunks(),
                    preload.tier1EffectiveChunks(),
                    preload.tier2EffectiveChunks(),
                    preload.allCarsTier1Covered(),
                    preload.stickyPermitRevokedCount(),
                    p4a.ceeSolveMs(),
                    this.lastServerTickMs,
                    activeBenchTag
            );
        }

        TrainPhysicsBridge.Phase1bTickContext phase1bCtx = new TrainPhysicsBridge.Phase1bTickContext(
                consist.carCount(),
                stage1b.effectiveSpeedLimitBps(),
                stage1b.activeSpeedLimitReason(),
                stage1b.dominantBogeyTier(),
                stage1b.leadOnHighSpeedSlab(),
                stage1b.leadSignedCurvature(),
                stage1b.leadEffectiveRadiusBlocks(),
                stage1b.leadCantRad(),
                stage1b.leadCantSlopeRadPerBlock(),
                stage1b.leadTransitionLength(),
                stage1b.boundaryCantJumpRad(),
                stage1b.edgeBoundaryCrossed(),
                stage1b.onTurnoutZone(),
                stage1b.onIntersection(),
                stage1b.turnoutSpeedLimitBps(),
                stage1b.rollRateSpeedLimitBps(),
                stage1b.curveSpeedLimitBps(),
                stage1b.leadTiltTargetRad(),
                stage1b.leadTiltActualRad(),
                stage1b.leadTiltLagRad(),
                stage1b.leadComfortLatAccel(),
                stage1b.huntingWarning(),
                stage1b.huntingAmplitudeRad(),
                stage1b.huntingSpeedCapBps(),
                stage1b.oneHopRecalcCount(),
                this.lastServerTickMs,
                activeBenchTag
        );

        int playersOnline = level.getServer().getPlayerCount();
        TrainPhysicsBridge.Phase2aTickContext phase2aCtx = new TrainPhysicsBridge.Phase2aTickContext(
                consist.carCount(),
                playersOnline,
                playersOnline == 0,
                consist.consistLengthBlocks(),
                preload.allCarsTier1Covered(),
                preload.stickyPermitRevokedCount(),
                activeControlLayer,
                engineCeilingBps,
                atc.atcSpeedLimitBps(),
                ato.targetSpeedBps(),
                effectiveControlLimitBps,
                computer.hasComputer(),
                computer.computerRpm(),
                computer.computerSuOk(),
                computer.backupSource(),
                computer.backupRemainingSeconds(),
                computer.suLost(),
                computer.commLost(),
                computer.ebLatched(),
                computer.ebLatchReason(),
                computer.ebStableRecoveryTicks(),
                computer.ebResetCount(),
                computer.atcOperational(),
                computer.atoOperational(),
                atoController.isEnabled(consistId),
                ato.phase().wireName(),
                ato.stationTargetTipS(),
                ato.stationDistanceB(),
                ato.stopErrorB(),
                ato.stoppedAtTarget(),
                atc.leadTrainDistB(),
                atc.activeTsrBps(),
                atc.deadSectionNotice(),
                atc.atoPassNextStation(),
                atc.gradeWarningPct(),
                atc.transponderPassCount(),
                atc.lastTransponderMode(),
                atc.lastTransponderRedstone(),
                this.lastServerTickMs,
                activeBenchTag
        );

        RegenAbsorberDevice.AbsorberSummary absorberSummary = RegenAbsorberDevice.summarizeDimension(level.dimension());
        int totalPendingNewGen = 0;
        int totalNewGenReqs = 0;
        for (SplineChunkPreloader.PreloadSnapshot snap : lastPreloadSnapshots.values()) {
            totalPendingNewGen += snap.pendingNewGenChunks();
            totalNewGenReqs += snap.newGenRequestsThisTick();
        }
        TrainPhysicsBridge.Phase2bTickContext phase2bCtx = new TrainPhysicsBridge.Phase2bTickContext(
                consist.carCount(),
                playersOnline,
                playersOnline == 0,
                consist.consistLengthBlocks(),
                preload.allCarsTier1Covered(),
                preload.stickyPermitRevokedCount(),
                activeControlLayer,
                blended.brakeDemandBps2(),
                blended.regenBrakeBps2(),
                blended.eddyBrakeBps2(),
                blended.airBrakeBps2(),
                blended.emergencyBrakeBps2(),
                blended.eddyTempC(),
                blended.eddyOverheated(),
                blended.airTempC(),
                blended.airEfficiency(),
                blended.regenFadeFactor(),
                blended.lowerBrakeHandoffActive(),
                blended.handoffLatencyTicks(),
                consistStep15 != null ? consistStep15.circuitGen() : 0L,
                p4a != null ? p4a.resultGen() : -1L,
                p4a != null ? p4a.resultAgeTicks() : -1,
                p4a != null && p4a.resultValid(),
                p4a != null && p4a.bridgingDetected(),
                consistStep15 != null && consistStep15.anyPantoConnected(),
                p4a != null ? p4a.wireVoltageV() : 0.0,
                p4a != null ? p4a.drawnPowerW() : 0.0,
                p4a != null ? p4a.regenInjectedW() : 0.0,
                p4a != null ? p4a.regenAcceptedW() : 0.0,
                absorberSummary.totalAbsorbedPowerW(),
                absorberSummary.maxTerminalVoltageV(),
                p4a != null ? p4a.ceeSolveMs() : 0.0,
                p4a != null ? p4a.mainThreadWaitNs() : 0L,
                p4a != null ? p4a.solverLatencyTicks() : -1,
                aero.cAeroCached(),
                aero.cAeroRecalcCountDuringMotion(),
                aero.rhoEff(),
                aero.davisResistAccelBps2(),
                aero.extraAeroDragAccelBps2(),
                aero.inTunnel(),
                aero.tunnelBlockageRatio(),
                aero.tunnelHoodDetected(),
                aero.tunnelPressurePeakPa(),
                activeConsistCount,
                preload.baselineLoadedChunks(),
                preload.hsrAddedChunks(),
                preload.tier1EffectiveChunks(),
                preload.tier2EffectiveChunks(),
                totalPendingNewGen,
                totalNewGenReqs,
                this.lastServerTickMs,
                activeBenchTag
        );

        CeeCircuitBridge.PantoSnapshot p3aP1 = consistStep15 != null ? consistStep15.panto1() : CeeCircuitBridge.PantoSnapshot.ABSENT;
        CeeCircuitBridge.PantoSnapshot p3aP2 = consistStep15 != null ? consistStep15.panto2() : CeeCircuitBridge.PantoSnapshot.ABSENT;
        TrainPhysicsBridge.Phase3aTickContext phase3aCtx = new TrainPhysicsBridge.Phase3aTickContext(
                consist.carCount(),
                playersOnline,
                playersOnline == 0,
                consist.consistLengthBlocks(),
                preload.allCarsTier1Covered(),
                preload.stickyPermitRevokedCount(),
                activeControlLayer,
                consist.propulsionMode(),
                consist.totalTractionMotors(),
                activeEnergizedMotors,
                consist.motorCarCount(),
                consist.trailerCarCount(),
                consist.totalPantographs(),
                consist.virtualEquipmentActive(),
                TrainConsistSnapshot.getEquipmentScanCount(),
                consistStep15 != null ? consistStep15.circuitGen() : 0L,
                p4a != null ? p4a.resultGen() : -1L,
                p4a != null ? p4a.resultAgeTicks() : -1,
                p4a != null && p4a.resultValid(),
                p4a != null && p4a.bridgingDetected(),
                consistStep15 != null && consistStep15.anyPantoConnected(),
                consistStep15 != null && consistStep15.tieBreakerClosed(),
                p4a != null ? p4a.hvEnergizedUnits() : 0,
                p4a != null ? p4a.injectedVirtualNodes() : 0,
                p3aP1.feederId(),
                p3aP1.state(),
                p3aP2.feederId(),
                p3aP2.state(),
                p4a != null ? p4a.wireVoltageV() : 0.0,
                p4a != null ? p4a.drawnPowerW() : 0.0,
                blended.regenBrakeBps2(),
                p4a != null ? p4a.regenInjectedW() : 0.0,
                p4a != null ? p4a.regenAcceptedW() : 0.0,
                p4a != null ? p4a.ceeSolveMs() : 0.0,
                p4a != null ? p4a.mainThreadWaitNs() : 0L,
                p4a != null ? p4a.solverLatencyTicks() : -1,
                stage1b.dominantBogeyTier(),
                stage1b.curveSpeedLimitBps(),
                stage1b.huntingSpeedCapBps(),
                stage1b.effectiveSpeedLimitBps(),
                stage1b.leadTiltActualRad(),
                stage1b.huntingWarning(),
                ato.phase().wireName(),
                ato.stopErrorB(),
                ato.stoppedAtTarget(),
                activeConsistCount,
                this.lastServerTickMs,
                activeBenchTag
        );

        TrainPhysicsBridge.Phase3cTickContext phase3cCtx = new TrainPhysicsBridge.Phase3cTickContext(
                profile.id().toString(),
                profileReloadGen,
                profile.propulsion().motorRatedPowerW(),
                profile.propulsion().maxConsistTractionPowerW(),
                profile.propulsion().operationalMaxSpeedBps(),
                profile.bogie().maxTiltDeg(),
                profile.aerodynamics().cAeroMultiplier(),
                profile.audio().defaultVvvfProfile(),
                aero.cAeroCached(),
                aero.cAeroRecalcCountDuringMotion(),
                aerodynamicsModel.getProfileReloadRecalcCount(consistId),
                Math.toDegrees(stage1b.leadCantRad()),
                Math.toDegrees(stage1b.leadTiltActualRad())
        );

        long cmdGen = physicsBridge.getControllerGeneration(consistId);
        TrainPhysicsBridge.PhysicsCommand command = new TrainPhysicsBridge.PhysicsCommand(
                physicsBridge.nextCommandId(),
                targetTick,
                cmdGen,
                finalAllowedTraction,
                finalBrakeAccel,
                ceePropulsionActive,
                ceeTractionAccel,
                atoFinalApproachActive,
                extraAeroDrag,
                nonElectrifiedMode,
                nonElectrifiedClampLimitBps,
                nonElectrifiedCurveLiftBps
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
                phase0bCtx,
                phase1aCtx,
                phase1bCtx,
                phase2aCtx,
                phase2bCtx,
                phase3aCtx,
                phase3cCtx
        );
        physicsBridge.submitCommand(consistId, command, obs);

        // =====================================================================
        // Step 5A (Stage 1B + Stage 2B + Stage 3A + Stage 3C): Differential SyncCarriageVisualPayload broadcast
        //           (carries visual roll + per-car M/T 3D VVVF audio metadata + physicalRollApplied guard; ZERO BlockState writes)
        // =====================================================================
        boolean anyHvEnergized = isElectrifiedEmu && p4a != null && p4a.hvEnergizedUnits() > 0;
        float pantoExtension = isElectrifiedEmu && consistStep15 != null ? consistStep15.pantoExtension() : 0.0f;
        boolean pantoRaised = isElectrifiedEmu && (consistStep15 == null || pantoExtension > 0.05f);
        float tractionRatio = isElectrifiedEmu
                ? (float) Mth.clamp(ceeTractionAccel / Math.max(0.5, Phase0bConfig.maxTractionAccelBps2()), 0.0, 1.0)
                : 0.0f;
        float regenRatio = isElectrifiedEmu ? blended.regenAudioRatio() : 0.0f;
        float vvvfNotch = Math.max(tractionRatio, regenRatio);
        String soundProfile = consistSoundProfiles.getOrDefault(consistId, profile.audio().defaultVvvfProfile());
        broadcastCarriageVisualsDiff(
                level,
                consist,
                stage1b,
                consistStep15,
                p4a,
                obsTick,
                (float) speedBps,
                pantoRaised,
                pantoExtension,
                anyHvEnergized,
                vvvfNotch,
                tractionRatio,
                regenRatio,
                aero.inTunnel(),
                aero.tunnelPressureNorm(),
                soundProfile,
                this.vvvfClientRecordRunNo,
                physicalRollController.isEnabled()
        );

        // =====================================================================
        // Step 5 (Phase 4B): Non-blocking CEE circuit intent enqueue
        // =====================================================================
        if (ceeEnabled && consistStep15 != null && p4a != null) {
            double targetLoadR = Phase0bConfig.idleAuxResistanceOhm();
            double effectiveRegenW = 0.0;
            boolean forceTopoRecreate = false;
            boolean hvAllowsLoad = consistStep15.anyPantoConnected()
                    && consistStep15.breakerMode() != HvBusCoupler.BreakerMode.OPEN;
            double desiredRegenW = regenTargetW > 0.0
                    ? regenTargetW
                    : (phase2Enabled ? blended.regenRequestedPowerW() : 0.0);

            if (benchUpdateMode == BenchUpdateMode.RESIST && hvAllowsLoad) {
                targetLoadR = 200.0 + 100.0 * Math.sin(obsTick * 0.2);
                forceTopoRecreate = false;
            } else if (benchUpdateMode == BenchUpdateMode.TOPO && hvAllowsLoad) {
                targetLoadR = 250.0;
                forceTopoRecreate = true;
            } else if (desiredRegenW > 0.0
                    && hvAllowsLoad
                    && !consistStep15.forceDisconnectActive()
                    && !consistStep15.delayFaultActive()
                    && !p4a.bridgingDetected()
                    && !p4a.ttlExpired()) {
                effectiveRegenW = desiredRegenW;
            } else if ((benchActive || atoDrivingTraction || manualAnalogTraction)
                    && finalAllowedTraction > 0.0
                    && finalBrakeAccel <= 0.0
                    && hvAllowsLoad
                    && !consistStep15.forceDisconnectActive()
                    && !consistStep15.delayFaultActive()
                    && !p4a.bridgingDetected()
                    && !p4a.ttlExpired()
                    && !(p4a.resultGen() == consistStep15.circuitGen() && p4a.underVoltage())) {
                double aDrag = Phase0bConfig.universalDragCoeff() * speedBps + extraAeroDrag;
                double cmdTargetBps = benchActive ? effectiveBenchTargetBps : manualCmd.targetSpeedBps();
                double aReq = atoDrivingTraction
                        ? Mth.clamp(ato.commandedTractionAccelBps2() + extraAeroDrag, 0.0, Phase0bConfig.maxTractionAccelBps2())
                        : Mth.clamp(
                                aDrag + Phase0bConfig.cruiseSpeedKp() * (cmdTargetBps - speedBps),
                                0.0,
                                Phase0bConfig.maxTractionAccelBps2()
                        );
                double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
                double pMechReq = totalMass * aReq * vEff * powerScale;
                double vMinOp = Phase0bConfig.minOperatingVoltageV();
                double vRef = p4a.wireVoltageV() >= vMinOp
                        ? p4a.wireVoltageV()
                        : Math.max(
                                vMinOp,
                                Math.abs(lastValidSignedVoltageV.getOrDefault(consistId, Phase0bConfig.nominalBusVoltageV()))
                        );

                double maxPowerCapW;
                if (Phase3Config.enabled()) {
                    int activeConnMotors = consistStep15.activeConnectedMotors();
                    double motorCapW = activeConnMotors * profile.propulsion().motorRatedPowerW();
                    maxPowerCapW = Math.min(profile.propulsion().maxConsistTractionPowerW(), motorCapW);
                    int connectedPantos = 0;
                    for (CeeCircuitBridge.PantoSnapshot ps : consistStep15.pantographs()) {
                        if (ps.connected()) {
                            connectedPantos++;
                        }
                    }
                    double currentCapW = Math.max(1, connectedPantos) * Phase1Config.busOvercurrentTripA() * vRef;
                    maxPowerCapW = Math.min(maxPowerCapW, currentCapW);
                } else if (usePhase1PowerModel) {
                    int units = Math.max(1, consistStep15.connectedUnitCount());
                    maxPowerCapW = Math.min(Phase1Config.maxTractionPowerW(), units * Phase1Config.maxUnitPowerW());
                    int connectedPantos = 0;
                    for (CeeCircuitBridge.PantoSnapshot ps : consistStep15.pantographs()) {
                        if (ps.connected()) {
                            connectedPantos++;
                        }
                    }
                    // Overcurrent protection clamp (stays strictly below 199.8 A CEE copper catenary thermal break limit)
                    double currentCapW = Math.max(1, connectedPantos) * Phase1Config.busOvercurrentTripA() * vRef;
                    maxPowerCapW = Math.min(maxPowerCapW, currentCapW);
                } else {
                    maxPowerCapW = Phase0bConfig.maxTractionPowerW();
                }

                double pElecReq = Math.min(
                        maxPowerCapW,
                        pMechReq / Math.max(0.1, Phase0bConfig.motorEfficiency())
                );

                // Under-voltage power droop (UV Droop): below 75% nominal bus voltage, quadratically curtail
                // traction power so constant-power load never triggers runaway voltage collapse on weak feeders.
                double vDroopStart = Math.max(vMinOp * 1.5, 0.75 * Phase0bConfig.nominalBusVoltageV());
                if (p4a.resultValid() && p4a.wireVoltageV() < vDroopStart) {
                    double droop = Mth.clamp((p4a.wireVoltageV() - vMinOp) / Math.max(1.0, vDroopStart - vMinOp), 0.0, 1.0);
                    pElecReq *= (droop * droop);
                }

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
                    : lastValidSignedVoltageV.getOrDefault(consistId, Phase0bConfig.nominalBusVoltageV());

            ceeBridge.phase4bEnqueueConsistIntent(
                    level,
                    consist,
                    consistStep15,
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
        CreateBulletTrain.LOGGER.info("[Phase0A/0B/1A] Server stopping — closing telemetry, cleaning CEE cuts, and releasing HSR chunk tickets");
        telemetryLogger.stop();
        phase0bTelemetryLogger.stop();
        phase1aTelemetryLogger.stop();
        phase1bTelemetryLogger.stop();
        phase2aTelemetryLogger.stop();
        phase2bTelemetryLogger.stop();
        phase3aTelemetryLogger.stop();
        phase3cTelemetryLogger.stop();
        physicalRollController.clearAll();
        RollingStockProfileManager.clearAssignments();
        lastRollingStockProfiles.clear();
        CatenaryStringerManager.clearAll();
        TrainConsistSnapshot.clearEquipmentCaches();
        Phase1Config.clearRuntimeOverrides();
        tiltingController.clearAll();
        computerMonitor.clearAll();
        atcController.clearAll();
        atoController.clearAll();
        blendedBrakeController.clearAll();
        aerodynamicsModel.clearAll();
        manualDriveController.clearAll();
        RegenAbsorberDevice.clearAllReadings();
        ceeBridge.clearAll();
        preloader.clearAll(event.getServer());
        envelopeController.clearAll();
        physicsBridge.clearAll();
        cursors.clear();
        preferredTravelDirs.clear();
        previousLeadTrainIds.clear();
        consistDimensions.clear();
        lastConsists.clear();
        lastPreloadSnapshots.clear();
        lastDecisions.clear();
        lastStep15.clear();
        lastConsistStep15.clear();
        lastPhase4a.clear();
        lastStage1bDynamics.clear();
        lastComputerSnapshots.clear();
        lastAtcSnapshots.clear();
        lastAtoCommands.clear();
        lastBlendedBrakes.clear();
        lastAeroSnapshots.clear();
        lastManualCommands.clear();
        lastSentCarVisuals.clear();
        benchLoadTargetsBps.clear();
        regenInjectTargetsW.clear();
        serviceBrakeDemands.clear();
        consistSoundProfiles.clear();
        vvvfClientRecordRunNo = 0;
        lastValidSignedVoltageV.clear();
        lastTotalMass.clear();
        launchHintSpeedsBps.clear();
        benchUpdateMode = BenchUpdateMode.OFF;
        manualBenchTag = null;
    }

    private static Vector3d observeConsistRelVelWorld(TrainConsistSnapshot consist) {
        TrainConsistSnapshot.CarSnapshot lead = consist.leadCar();
        Vector3d leadAxis = null;
        if (!lead.train().isDerailed() && TrainPhysicsBridge.hasLiveCarriage(lead.train())) {
            Vector3d rawLeadTan = SableTrainDriver.railTangent(lead.train().car());
            if (rawLeadTan != null && rawLeadTan.lengthSquared() > 1.0e-9) {
                leadAxis = new Vector3d(rawLeadTan).normalize();
            }
        }

        // B-03: Project each car's relative velocity onto its own chain-aligned rail tangent
        // before mass-weighting so 90-180 deg curves never cancel front/rear velocity vectors.
        Vector3d chainRefDir = leadAxis != null ? new Vector3d(leadAxis) : null;
        double sumMassVel = 0.0;
        double massSum = 0.0;
        Vector3d fallbackWeightedVec = new Vector3d();
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null) {
                continue;
            }
            RigidBodyHandle handle = RigidBodyHandle.of(sub);
            if (handle == null) {
                continue;
            }
            Vector3d bodyVel = handle.getLinearVelocity(new Vector3d());
            Vector3d railVel = TrainPhysicsBridge.hasLiveCarriage(car.train())
                    ? SableTrainDriver.railVelocityUnder(sub, car.train().car())
                    : new Vector3d();
            Vector3d relVel = bodyVel.sub(railVel);
            double w = Math.max(1.0, car.totalCarMass());
            fallbackWeightedVec.fma(w, relVel);

            Vector3d carAxis = null;
            if (!car.train().isDerailed() && TrainPhysicsBridge.hasLiveCarriage(car.train())) {
                Vector3d tan = SableTrainDriver.railTangent(car.train().car());
                if (tan != null && tan.lengthSquared() > 1.0e-9) {
                    carAxis = new Vector3d(tan).normalize();
                }
            }
            if (carAxis == null && chainRefDir != null) {
                carAxis = new Vector3d(chainRefDir);
            } else if (carAxis == null && relVel.lengthSquared() > 1.0e-6) {
                carAxis = new Vector3d(relVel).normalize();
            }
            if (carAxis != null) {
                if (chainRefDir != null && carAxis.dot(chainRefDir) < 0.0) {
                    carAxis.negate();
                }
                chainRefDir = carAxis;
                if (leadAxis == null) {
                    leadAxis = new Vector3d(carAxis);
                }
                sumMassVel += w * relVel.dot(carAxis);
            } else {
                sumMassVel += w * relVel.length();
            }
            massSum += w;
        }
        if (massSum > 0.0) {
            if (leadAxis != null) {
                return new Vector3d(leadAxis).mul(sumMassVel / massSum);
            }
            return fallbackWeightedVec.div(massSum);
        }
        if (leadAxis != null) {
            return new Vector3d(leadAxis).mul(lead.train().speed() * 20.0);
        }
        return new Vector3d();
    }

    private static double observeConsistSpeedMagBps(TrainConsistSnapshot consist, Vector3d consistRelVelWorld) {
        TrainConsistSnapshot.CarSnapshot lead = consist.leadCar();
        if (!lead.train().isDerailed() && TrainPhysicsBridge.hasLiveCarriage(lead.train())) {
            Vector3d tan = SableTrainDriver.railTangent(lead.train().car());
            if (tan != null && tan.lengthSquared() > 1.0e-9) {
                return Math.abs(consistRelVelWorld.dot(tan.normalize()));
            }
        }
        return consistRelVelWorld.length();
    }

    // -------------------------------------------------------------------------
    // Consist Enumeration & Shared Command Facade (Phase 0A / 0B / 1A)
    // -------------------------------------------------------------------------

    /**
     * Returns canonical active consist IDs (equals {@code train.id()} for single-car trains,
     * and the single canonical {@code consistId} for a coupled 6-car EMU).
     */
    public List<UUID> activeTrainIds() {
        if (!lastConsists.isEmpty()) {
            List<UUID> ids = new ArrayList<>(lastConsists.keySet());
            ids.sort(Comparator.naturalOrder());
            return ids;
        }
        List<UUID> ids = new ArrayList<>();
        for (SableTrain train : SableTrainRegistry.all()) {
            if (!train.isGhost()) {
                ids.add(train.id());
            }
        }
        ids.sort(Comparator.naturalOrder());
        return ids;
    }

    /**
     * Returns the subset of {@link #activeTrainIds()} targeted by debug drive/recording commands
     * (either the single consist chosen via {@code /btdebug phase1b select <prefix>}, or all active consists).
     */
    public List<UUID> commandTargetTrainIds() {
        List<UUID> all = activeTrainIds();
        UUID selected = selectedCommandConsistId;
        if (selected != null && all.contains(selected)) {
            return List.of(selected);
        }
        return all;
    }

    @Nullable
    public UUID selectedCommandConsistId() {
        return selectedCommandConsistId;
    }

    public String selectTargetConsist(@Nullable String prefix) {
        if (prefix == null || prefix.isBlank() || "all".equalsIgnoreCase(prefix) || "clear".equalsIgnoreCase(prefix)) {
            this.selectedCommandConsistId = null;
            return "Cleared target consist filter (targeting all consists).";
        }
        String lower = prefix.trim().toLowerCase(Locale.ROOT);
        for (UUID id : activeTrainIds()) {
            if (id.toString().toLowerCase(Locale.ROOT).startsWith(lower)) {
                this.selectedCommandConsistId = id;
                return "Selected target consist " + shortId(id) + " (" + id + ").";
            }
        }
        return "No active consist matched prefix '" + prefix + "'. Active: "
                + activeTrainIds().stream().map(Phase0aOrchestrator::shortId).toList();
    }

    public int totalActiveCarCount() {
        if (!lastConsists.isEmpty()) {
            int cars = 0;
            for (TrainConsistSnapshot c : lastConsists.values()) {
                cars += c.carCount();
            }
            return cars;
        }
        return activeTrainIds().size();
    }

    private void resetAllOriginsForRecording(List<UUID> ids) {
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            if (cursor != null) {
                double shift = cursor.resetOriginToZero();
                preloader.shiftCoordinateOrigin(id, shift);
                physicsBridge.shiftObservationOrigin(id, shift);
                atcController.shiftOrigin(id, shift);
                atoController.shiftOrigin(id, shift);
            }
        }
        physicsBridge.setTelemetryTargetTrain(ids.size() == 1 ? ids.get(0) : null);
    }

    public Path startRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = activeTrainIds();
        resetAllOriginsForRecording(ids);
        return telemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopRecording() {
        Path closed = telemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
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
            TrainConsistSnapshot consist = lastConsists.get(id);
            boolean derailed = cursor == null || cursor.isDerailed() || (consist != null && consist.anyDerailed());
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
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            launchHintSpeedsBps.put(id, Math.abs(speedBps));
            physicsBridge.queueInitialSpeedBps(id, speedBps);
        }
        return ids.size();
    }

    public int setTestDriveAll(@Nullable Double speedBps) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            if (speedBps != null && speedBps > 0.0) {
                launchHintSpeedsBps.put(id, speedBps);
            }
            physicsBridge.setTestDriveSpeedBps(id, speedBps);
        }
        return ids.size();
    }

    public int flipDirectionAll() {
        List<UUID> ids = commandTargetTrainIds();
        int flipped = 0;
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : ids) {
            TrackCursor cursor = cursors.get(id);
            if (cursor != null && physicsBridge.getLastMeasuredSpeedBps(id) <= stopThreshold) {
                cursor.flipTravelSign();
                preferredTravelDirs.put(id, cursor.travelDirCopy());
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
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        if (ids.isEmpty()) {
            appendGhostTrainSummary(sb);
        }
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            TrackCursor c = cursors.get(id);
            SplineChunkPreloader.PreloadSnapshot p = lastPreloadSnapshots.get(id);
            ProtectionEnvelopeController.EnvelopeDecision d = lastDecisions.get(id);
            sb.append("\n  [")
                    .append(shortId(id))
                    .append(consist != null ? ":" + consist.carCount() + "car" : "")
                    .append("] status=").append(physicsBridge.getLastCommandStatus(id))
                    .append(" gen=").append(physicsBridge.getControllerGeneration(id))
                    .append("/").append(physicsBridge.getLiveGeneration(id))
                    .append(String.format(Locale.ROOT, " v=%.2fb/s", physicsBridge.getLastMeasuredSpeedBps(id)));
            if (c != null) {
                Vector3d td = c.travelDirCopy();
                sb.append(String.format(
                        Locale.ROOT,
                        " dir=(%.1f,%.1f) sign=%+d tip_s=%.2f tail_s=%.2f derailed=%s",
                        td.x,
                        td.z,
                        c.lastTravelSign(),
                        c.tipS(),
                        c.tailS(),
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

    private static void appendGhostTrainSummary(StringBuilder sb) {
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

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    // -------------------------------------------------------------------------
    // Phase 0B Command Facade (used by /btdebug phase0b ...)
    // -------------------------------------------------------------------------

    public Path startPhase0bRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = activeTrainIds();
        resetAllOriginsForRecording(ids);
        return phase0bTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase0bRecording() {
        Path closed = phase0bTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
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
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            if (targetBps == null || targetBps <= 0.0) {
                benchLoadTargetsBps.remove(id);
            } else {
                benchLoadTargetsBps.put(id, targetBps);
                launchHintSpeedsBps.put(id, targetBps);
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

        appendCatenarySummary(sb, level);

        List<UUID> ids = activeTrainIds();
        sb.append(" trains=").append(ids.size());
        if (ids.isEmpty()) {
            appendGhostTrainSummary(sb);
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

    // -------------------------------------------------------------------------
    // Phase 1 Stage 1A Command Facade (used by /btdebug phase1a ...)
    // -------------------------------------------------------------------------

    public Path startPhase1aRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = activeTrainIds();
        resetAllOriginsForRecording(ids);
        return phase1aTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase1aRecording() {
        Path closed = phase1aTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
    }

    public int setBreakerModeAll(HvBusCoupler.BreakerMode mode) {
        List<UUID> ids = activeTrainIds();
        for (UUID id : ids) {
            ceeBridge.setBreakerMode(id, mode);
        }
        return ids.size();
    }

    public String formatPhase1aStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "enabled=%s recording=%s(%s) scale=%.2f maxP=%.0fkW unitP=%.0fkW chunk_opt=%s tap=%s tag=%s tick_ms=%.2f",
                Phase1Config.enabled(),
                phase1aTelemetryLogger.isRecording(),
                phase1aTelemetryLogger.isRecording()
                        ? phase1aTelemetryLogger.activeTestId() + "_run" + phase1aTelemetryLogger.activeRunNo()
                                + " rows=" + phase1aTelemetryLogger.rowsWritten()
                        : "idle",
                Phase1Config.mechanicalPowerScale(),
                Phase1Config.maxTractionPowerW() / 1000.0,
                Phase1Config.maxUnitPowerW() / 1000.0,
                Phase1Config.chunkOptimizationEnabled(),
                ceeBridge.getTapStrategyMode().wireName(),
                manualBenchTag != null ? manualBenchTag : "auto",
                this.lastServerTickMs
        ));

        appendCatenarySummary(sb, level);

        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        if (ids.isEmpty()) {
            appendGhostTrainSummary(sb);
        }
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            CeeCircuitBridge.ConsistStep15Observation cs15 = lastConsistStep15.get(id);
            CeeCircuitBridge.Phase4aEvaluation p4a = lastPhase4a.get(id);
            SplineChunkPreloader.PreloadSnapshot pl = lastPreloadSnapshots.get(id);
            Double benchTarget = benchLoadTargetsBps.get(id);

            int carCount = consist != null ? consist.carCount() : 1;
            double len = consist != null ? consist.consistLengthBlocks() : 0.0;
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s] cars=%d len=%.1fb mass=%.1f v=%.2fb/s",
                    shortId(id),
                    carCount,
                    len,
                    lastTotalMass.getOrDefault(id, 0.0),
                    physicsBridge.getLastMeasuredSpeedBps(id)
            ));
            if (cs15 != null) {
                CeeCircuitBridge.PantoSnapshot p1 = cs15.panto1();
                CeeCircuitBridge.PantoSnapshot p2 = cs15.panto2();
                sb.append(String.format(
                        Locale.ROOT,
                        " gen=%d mode=%s tie=%s ctrl=%s P1(%s/%s) P2(%s/%s) bridge=%s",
                        cs15.circuitGen(),
                        cs15.breakerMode().wireName(),
                        cs15.tieBreakerClosed() ? "CLOSED" : "OPEN",
                        cs15.controlLinkActive(),
                        p1.state().name(),
                        p1.feederId(),
                        p2.state().name(),
                        p2.feederId(),
                        cs15.bridgingDetected()
                ));
            }
            if (p4a != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " res=%d age=%dt valid=%s units=%d V=%.1fV I=%.2fA(maxPanto=%.2fA) P=%.1fkW solve=%.3fms wait=%dns",
                        p4a.resultGen(),
                        p4a.resultAgeTicks(),
                        p4a.resultValid(),
                        p4a.hvEnergizedUnits(),
                        p4a.wireVoltageV(),
                        p4a.drawnCurrentA(),
                        p4a.maxPantoCurrentA(),
                        p4a.drawnPowerW() / 1000.0,
                        p4a.ceeSolveMs(),
                        p4a.mainThreadWaitNs()
                ));
            }
            if (pl != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " chunks(eff=%d base=%d hsr+=%d t1=%d t2=%d look=%.0fb allT1=%s rev=%d)",
                        pl.effectiveLoadedChunks(),
                        pl.baselineLoadedChunks(),
                        pl.hsrAddedChunks(),
                        pl.tier1EffectiveChunks(),
                        pl.tier2EffectiveChunks(),
                        pl.effectiveLookaheadBlocks(),
                        pl.allCarsTier1Covered(),
                        pl.stickyPermitRevokedCount()
                ));
            }
            if (benchTarget != null) {
                sb.append(String.format(Locale.ROOT, " bench_load=%.1fb/s", benchTarget));
            }
        }
        return sb.toString();
    }

    private static void appendCatenarySummary(StringBuilder sb, @Nullable ServerLevel level) {
        if (level == null) {
            return;
        }
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        Set<CatenaryConnection> catenaries = sd.getAllCatenaryConnections();
        FeederTopologyIndex idx = new FeederTopologyIndex();
        idx.refresh(sd, sd.ticker.lastResults != null ? sd.ticker.lastResults.circuitBuilder : null, level.getServer().getTickCount(), true);
        Set<String> catenaryFeeders = new java.util.TreeSet<>();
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

    private void broadcastCarriageVisualsDiff(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TiltingBogieController.ConsistDynamicsSnapshot stage1b,
            @Nullable CeeCircuitBridge.ConsistStep15Observation consistStep15,
            @Nullable CeeCircuitBridge.Phase4aEvaluation p4a,
            long obsTick,
            float speedBps,
            boolean pantoRaised,
            float pantoExtension,
            boolean hvEnergized,
            float vvvfNotch,
            float tractionRatio,
            float regenRatio,
            boolean inTunnel,
            float tunnelPressureNorm,
            String soundProfile,
            int vvvfRecordRunNo,
            boolean physicalRollApplied
    ) {
        if (level.players().isEmpty()) {
            return;
        }
        String safeProfile = soundProfile != null && !soundProfile.isEmpty() ? soundProfile : "bullet_train:vvvf_sic_hsr";
        boolean isElectrifiedEmu = consist.isElectrifiedEmu();
        for (TiltingBogieController.CarDynamics cd : stage1b.perCar()) {
            TrainConsistSnapshot.CarSnapshot carSnap = consist.findCarBySubLevelId(cd.subLevelId());
            boolean hasMotor = carSnap != null && carSnap.hasTractionMotor();
            boolean carUnitEnergized = isElectrifiedEmu
                    && p4a != null
                    && carSnap != null
                    && p4a.isCarEnergized(carSnap.canonicalIndex());
            float motorOffX = carSnap != null ? carSnap.motorOffsetX() : 0.0f;
            float motorOffY = carSnap != null ? carSnap.motorOffsetY() : 0.0f;
            float motorOffZ = carSnap != null ? carSnap.motorOffsetZ() : 0.0f;
            float carWireWorldY = (isElectrifiedEmu && consistStep15 != null && carSnap != null)
                    ? consistStep15.spatialWireWorldYForCar(carSnap.canonicalIndex())
                    : Float.NaN;

            SyncCarriageVisualPayload next = new SyncCarriageVisualPayload(
                    cd.subLevelId(),
                    obsTick,
                    (float) cd.cantRad(),
                    (float) cd.tiltActualRad(),
                    (float) cd.innerRailLiftBlocks(),
                    (float) cd.worldFwdX(),
                    (float) cd.worldFwdZ(),
                    speedBps,
                    pantoRaised,
                    hvEnergized,
                    cd.huntingActive(),
                    vvvfNotch,
                    tractionRatio,
                    regenRatio,
                    inTunnel,
                    tunnelPressureNorm,
                    safeProfile,
                    vvvfRecordRunNo,
                    hasMotor,
                    carUnitEnergized,
                    motorOffX,
                    motorOffY,
                    motorOffZ,
                    physicalRollApplied,
                    pantoExtension,
                    carWireWorldY
            );
            SyncCarriageVisualPayload prev = lastSentCarVisuals.get(cd.subLevelId());
            boolean wireYChanged = prev == null
                    || (Float.isNaN(prev.pantoWireWorldY()) != Float.isNaN(next.pantoWireWorldY()))
                    || (!Float.isNaN(next.pantoWireWorldY()) && Math.abs(prev.pantoWireWorldY() - next.pantoWireWorldY()) > 0.02f);
            boolean rollHeadingChanged = prev != null
                    && (Math.abs(next.cantRad() + next.tiltRad()) > 1.0e-4f
                            || Math.abs(prev.cantRad() + prev.tiltRad()) > 1.0e-4f)
                    && (Math.abs(prev.worldFwdX() - next.worldFwdX()) > 5.0e-3f
                            || Math.abs(prev.worldFwdZ() - next.worldFwdZ()) > 5.0e-3f);
            boolean changed = prev == null
                    || Math.abs(prev.cantRad() - next.cantRad()) > 5.0e-4f
                    || Math.abs(prev.tiltRad() - next.tiltRad()) > 5.0e-4f
                    || Math.abs(prev.innerRailLift() - next.innerRailLift()) > 5.0e-4f
                    || rollHeadingChanged
                    || Math.abs(prev.speedBps() - next.speedBps()) > 0.25f
                    || Math.abs(prev.tractionRatio() - next.tractionRatio()) > 0.02f
                    || Math.abs(prev.regenRatio() - next.regenRatio()) > 0.02f
                    || prev.pantoRaised() != next.pantoRaised()
                    || Math.abs(prev.pantoExtension() - next.pantoExtension()) > 0.01f
                    || wireYChanged
                    || prev.hvEnergized() != next.hvEnergized()
                    || prev.huntingActive() != next.huntingActive()
                    || prev.inTunnel() != next.inTunnel()
                    || Math.abs(prev.tunnelPressureNorm() - next.tunnelPressureNorm()) > 0.04f
                    || !safeProfile.equals(prev.soundProfile())
                    || prev.vvvfRecordRunNo() != next.vvvfRecordRunNo()
                    || prev.hasTractionMotor() != next.hasTractionMotor()
                    || prev.unitEnergized() != next.unitEnergized()
                    || Math.abs(prev.motorOffsetX() - next.motorOffsetX()) > 0.05f
                    || Math.abs(prev.motorOffsetY() - next.motorOffsetY()) > 0.05f
                    || Math.abs(prev.motorOffsetZ() - next.motorOffsetZ()) > 0.05f
                    || prev.physicalRollApplied() != next.physicalRollApplied()
                    || (obsTick - prev.serverTick()) >= 10L;
            if (changed) {
                lastSentCarVisuals.put(cd.subLevelId(), next);
                ModNetworking.sendCarriageVisual(level, next);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Stage 3D-1 Pantograph Control Facade (P-key C2S + /btdebug panto ...)
    // -------------------------------------------------------------------------

    public void handlePlayerTogglePantograph(ServerPlayer player) {
        SubLevelAccess sub = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(player);
        UUID foundConsistId = null;
        if (sub != null) {
            UUID subId = sub.getUniqueId();
            for (TrainConsistSnapshot snap : lastConsists.values()) {
                if (snap.findCarBySubLevelId(subId) != null) {
                    foundConsistId = snap.consistId();
                    break;
                }
            }
        }
        if (foundConsistId == null) {
            player.displayClientMessage(Component.translatable("message.bullet_train.pantograph.not_aboard"), true);
            return;
        }
        CeeCircuitBridge.ConsistPantoCommand next = ceeBridge.toggleConsistPantoCommand(foundConsistId);
        String key = next == CeeCircuitBridge.ConsistPantoCommand.AUTO_RAISE
                ? "message.bullet_train.pantograph.consist_auto_raise"
                : "message.bullet_train.pantograph.consist_force_lower";
        player.displayClientMessage(Component.translatable(key), true);
    }

    /**
     * Survival driver EB-latch reset invoked when right-clicking a {@code TrainComputerBlock} (B-02).
     * Resolves the owning consist from the clicked Sable SubLevel (or the player's ridden/tracked sublevel)
     * and displays localized action-bar feedback.
     */
    public boolean handlePlayerResetComputerEb(ServerPlayer player, Level clickedLevel, net.minecraft.core.BlockPos clickedPos) {
        UUID foundConsistId = null;
        dev.ryanhcode.sable.sublevel.SubLevel containingSub = dev.ryanhcode.sable.Sable.HELPER.getContaining(clickedLevel, clickedPos);
        if (containingSub != null) {
            UUID subId = containingSub.getUniqueId();
            for (TrainConsistSnapshot snap : lastConsists.values()) {
                if (snap.findCarBySubLevelId(subId) != null) {
                    foundConsistId = snap.consistId();
                    break;
                }
            }
        }
        if (foundConsistId == null) {
            SubLevelAccess sub = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(player);
            if (sub != null) {
                UUID subId = sub.getUniqueId();
                for (TrainConsistSnapshot snap : lastConsists.values()) {
                    if (snap.findCarBySubLevelId(subId) != null) {
                        foundConsistId = snap.consistId();
                        break;
                    }
                }
            }
        }
        if (foundConsistId == null) {
            player.displayClientMessage(Component.translatable("message.bullet_train.computer.not_on_train"), true);
            return false;
        }
        double speedBps = physicsBridge.getLastMeasuredSpeedBps(foundConsistId);
        TrainComputerMonitor.ResetResult rr = computerMonitor.tryResetEmergencyBrake(foundConsistId, speedBps);
        sendComputerResetFeedback(player, rr);
        return true;
    }

    private static void sendComputerResetFeedback(@Nullable ServerPlayer player, TrainComputerMonitor.ResetResult rr) {
        if (player == null || rr == null) {
            return;
        }
        Component msg = switch (rr.status()) {
            case RELEASED -> Component.translatable("message.bullet_train.computer.eb_reset_ok");
            case NOT_LATCHED -> Component.translatable("message.bullet_train.computer.eb_not_latched");
            case FAULT_ACTIVE -> Component.translatable("message.bullet_train.computer.eb_reset_fault");
            case WAIT_RECOVERY -> Component.translatable(
                    "message.bullet_train.computer.eb_reset_wait",
                    rr.stableRecoveryTicks(),
                    rr.requiredTicks()
            );
        };
        player.displayClientMessage(msg, true);
    }

    @Nullable
    private static ServerPlayer findSpaceHoldingDriver(ServerLevel level, TrainConsistSnapshot consist) {
        MinecraftServer server = level.getServer();
        if (server == null) {
            return null;
        }
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            var plot = sub.getPlot();
            var plotBb = plot != null ? plot.getBoundingBox() : null;
            for (AnalogControllerBlockEntity ctrl : SubLevelBlocks.findAll(sub, AnalogControllerBlockEntity.class)) {
                if (ctrl == null || ctrl.isRemoved() || ctrl.isScheduleControlled() || !ctrl.isSpaceHeld()) {
                    continue;
                }
                if (plotBb != null && !plotBb.contains(
                        ctrl.getBlockPos().getX(), ctrl.getBlockPos().getY(), ctrl.getBlockPos().getZ())) {
                    continue;
                }
                UUID userId = ctrl.getCurrentUser();
                if (userId != null) {
                    ServerPlayer sp = server.getPlayerList().getPlayer(userId);
                    if (sp != null && !sp.isSpectator()) {
                        return sp;
                    }
                }
            }
        }
        return null;
    }

    public int setConsistPantoCommandAll(CeeCircuitBridge.ConsistPantoCommand command) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            ceeBridge.setConsistPantoCommand(id, command);
        }
        return ids.size();
    }

    public String toggleConsistPantoCommandAll() {
        List<UUID> ids = commandTargetTrainIds();
        if (ids.isEmpty()) {
            return "no_active_consists";
        }
        StringBuilder sb = new StringBuilder();
        for (UUID id : ids) {
            CeeCircuitBridge.ConsistPantoCommand next = ceeBridge.toggleConsistPantoCommand(id);
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(id.toString().substring(0, 8)).append("->").append(next.name());
        }
        return sb.toString();
    }

    public String formatPantographStatusSummary() {
        List<UUID> ids = commandTargetTrainIds();
        if (ids.isEmpty()) {
            return "[Panto] No tracked consists (auto_lower=" + ceeBridge.isAutoLowerEffective() + ")";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[Panto] auto_lower=").append(ceeBridge.isAutoLowerEffective());
        for (UUID id : ids) {
            TrainConsistSnapshot snap = lastConsists.get(id);
            CeeCircuitBridge.Phase4aEvaluation p4a = lastPhase4a.get(id);
            sb.append("\n  [").append(id.toString().substring(0, 8)).append("]");
            if (snap != null) {
                sb.append(" mode=").append(snap.propulsionMode().wireName())
                        .append(" (").append(snap.mtFormationLabel()).append(")");
            }
            sb.append(" ").append(ceeBridge.formatPantoStatus(id));
            if (p4a != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " | CEE V=%.1fV P=%.0fW units=%d valid=%s",
                        p4a.wireVoltageV(),
                        p4a.drawnPowerW(),
                        p4a.hvEnergizedUnits(),
                        p4a.resultValid()
                ));
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Phase 1 Stage 1B Command Facade (used by /btdebug phase1b ...)
    // -------------------------------------------------------------------------

    public Path startPhase1bRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        return phase1bTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase1bRecording() {
        Path closed = phase1bTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
    }

    public int setBogeyTierOverrideAll(@Nullable BogeyTier tier) {
        List<UUID> ids = commandTargetTrainIds();
        if (selectedCommandConsistId == null) {
            tiltingController.setBogeyOverride(null, tier);
        }
        for (UUID id : ids) {
            tiltingController.setBogeyOverride(id, tier);
        }
        return ids.size();
    }

    public String formatPhase1bStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        HighSpeedTrackSavedData cantData = level != null ? HighSpeedTrackSavedData.get(level) : null;
        sb.append(String.format(
                Locale.ROOT,
                "recording=%s(%s) target=%s bogey_override=%s max_cant=%.1fdeg max_roll_rate=%.2frad/s turnout_lim=%.1fb/s hunting_lim=%.1fb/s cant_edges=%d one_hop_recalcs=%d",
                phase1bTelemetryLogger.isRecording(),
                phase1bTelemetryLogger.isRecording()
                        ? phase1bTelemetryLogger.activeTestId() + "_run" + phase1bTelemetryLogger.activeRunNo()
                                + " rows=" + phase1bTelemetryLogger.rowsWritten()
                        : "idle",
                selectedCommandConsistId != null ? shortId(selectedCommandConsistId) : "all",
                tiltingController.getGlobalDebugBogeyOverride() != null
                        ? tiltingController.getGlobalDebugBogeyOverride().wireName()
                        : "auto",
                Math.toDegrees(Phase1Config.cantMaxRad()),
                Phase1Config.cantMaxRollRateRadPerSec(),
                Phase1Config.turnoutSpeedLimitBps(),
                Phase1Config.tiltingHuntingThresholdBps(),
                cantData != null ? cantData.allEntries().size() : 0,
                cantData != null ? cantData.totalOneHopRecalcs() : 0L
        ));
        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        for (UUID id : ids) {
            TiltingBogieController.ConsistDynamicsSnapshot s1b = lastStage1bDynamics.get(id);
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s] v=%.2fb/s",
                    shortId(id),
                    physicsBridge.getLastMeasuredSpeedBps(id)
            ));
            if (s1b != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " bogey=%s slab=%s R=%s cant=%.2fdeg slope=%.4f Lt=%.1fb tilt=%.2f/%.2fdeg(lag=%.2fdeg) comfort=%.2f turnout=%s hunt=%s lim=%.1fb/s(%s)",
                        s1b.dominantBogeyTier().wireName(),
                        s1b.leadOnHighSpeedSlab(),
                        Double.isFinite(s1b.leadEffectiveRadiusBlocks())
                                ? String.format(Locale.ROOT, "%.1fb", s1b.leadEffectiveRadiusBlocks())
                                : "inf",
                        Math.toDegrees(s1b.leadCantRad()),
                        s1b.leadCantSlopeRadPerBlock(),
                        s1b.leadTransitionLength(),
                        Math.toDegrees(s1b.leadTiltActualRad()),
                        Math.toDegrees(s1b.leadTiltTargetRad()),
                        Math.toDegrees(s1b.leadTiltLagRad()),
                        s1b.leadComfortLatAccel(),
                        s1b.onTurnoutZone(),
                        s1b.huntingWarning(),
                        Double.isFinite(s1b.effectiveSpeedLimitBps()) ? s1b.effectiveSpeedLimitBps() : 999.0,
                        s1b.activeSpeedLimitReason()
                ));
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Phase 2 Stage 2A Command Facade (used by /btdebug phase2a ...)
    // -------------------------------------------------------------------------

    public Path startPhase2aRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        return phase2aTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase2aRecording() {
        Path closed = phase2aTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
    }

    public int setAtoEnabledAll(boolean enabled) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            atoController.setEnabled(id, enabled);
            if (enabled) {
                launchHintSpeedsBps.put(id, Phase2Config.operationalMaxSpeedBps());
            }
        }
        return ids.size();
    }

    public int setStationTargetDistanceAll(double distanceBlocks) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            TrackCursor c = cursors.get(id);
            double tipS = c != null ? c.tipS() : 0.0;
            atoController.setManualStationTarget(id, tipS, distanceBlocks);
        }
        return ids.size();
    }

    public int clearStationTargetAll() {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            atoController.clearManualStationTarget(id);
        }
        return ids.size();
    }

    public int injectSuCutAll(int ticks, boolean drainBackupImmediately) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            computerMonitor.injectSuCut(id, ticks, drainBackupImmediately);
        }
        return ids.size();
    }

    public int injectSuRestoreBlipAll(int blipTicks) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            computerMonitor.injectSuRestoreBlip(id, blipTicks);
        }
        return ids.size();
    }

    public int injectCommCutAll(int ticks) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            computerMonitor.injectCommCut(id, ticks);
        }
        return ids.size();
    }

    public String resetEmergencyBrakeAll() {
        List<UUID> ids = commandTargetTrainIds();
        if (ids.isEmpty()) {
            return "No active consists.";
        }
        StringBuilder sb = new StringBuilder();
        for (UUID id : ids) {
            double v = physicsBridge.getLastMeasuredSpeedBps(id);
            TrainComputerMonitor.ResetResult res = computerMonitor.tryResetEmergencyBrake(id, v);
            if (!sb.isEmpty()) {
                sb.append(" | ");
            }
            sb.append(shortId(id)).append(": ").append(res.message());
        }
        return sb.toString();
    }

    public int setVirtualComputerAll(TrainComputerMonitor.VirtualBackupMode mode, double rpm) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            computerMonitor.setVirtualComputer(id, mode, rpm);
        }
        return ids.size();
    }

    public int clearAtcDirectivesAll() {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            atcController.clearActiveDirectives(id);
        }
        return ids.size();
    }

    public String formatPhase2aStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        int playersOnline = level != null ? level.getServer().getPlayerCount() : 0;
        sb.append(String.format(
                Locale.ROOT,
                "enabled=%s recording=%s(%s) target=%s players=%d opMax=%.1fb/s su=%.1fSU/RPM minRPM=%.0f/%.0f ebRec=%dt tick_ms=%.2f",
                Phase2Config.enabled(),
                phase2aTelemetryLogger.isRecording(),
                phase2aTelemetryLogger.isRecording()
                        ? phase2aTelemetryLogger.activeTestId() + "_run" + phase2aTelemetryLogger.activeRunNo()
                                + " rows=" + phase2aTelemetryLogger.rowsWritten()
                        : "idle",
                selectedCommandConsistId != null ? shortId(selectedCommandConsistId) : "all",
                playersOnline,
                Phase2Config.operationalMaxSpeedBps(),
                Phase2Config.computerStressImpactPerRpm(),
                Phase2Config.computerMinRpmAtc(),
                Phase2Config.computerMinRpmAto(),
                Phase2Config.ebLatchStableRecoveryTicks(),
                this.lastServerTickMs
        ));
        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            TrainComputerMonitor.ComputerSnapshot comp = lastComputerSnapshots.get(id);
            AtcController.AtcSnapshot atc = lastAtcSnapshots.get(id);
            AtoController.AtoCommand ato = lastAtoCommands.get(id);
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s:%dcar] v=%.2fb/s",
                    shortId(id),
                    consist != null ? consist.carCount() : 1,
                    physicsBridge.getLastMeasuredSpeedBps(id)
            ));
            if (comp != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " comp=%s(%.0fRPM,bk=%s:%.1fs) eb=%s(%s,rec=%dt,rst=%d)",
                        comp.hasComputer() ? (comp.physicalComputer() ? "PHYS" : "VIRT") : "NONE",
                        comp.computerRpm(),
                        comp.backupSource(),
                        comp.backupRemainingSeconds(),
                        comp.ebLatched(),
                        comp.ebLatchReason(),
                        comp.ebStableRecoveryTicks(),
                        comp.ebResetCount()
                ));
            }
            if (atc != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " atc=%s(lim=%.1f/%s,lead=%s,tsr=%s,xp=%d:%s/%d,pass=%s,dead=%s)",
                        atc.atcActive(),
                        atc.atcSpeedLimitBps(),
                        atc.atcLimitReason(),
                        Double.isFinite(atc.leadTrainDistB()) ? String.format(Locale.ROOT, "%.1fb", atc.leadTrainDistB()) : "inf",
                        Double.isFinite(atc.activeTsrBps()) ? String.format(Locale.ROOT, "%.1f", atc.activeTsrBps()) : "none",
                        atc.transponderPassCount(),
                        atc.lastTransponderMode(),
                        atc.lastTransponderRedstone(),
                        atc.atoPassNextStation(),
                        atc.deadSectionNotice()
                ));
            }
            if (ato != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " ato=%s(%s,dist=%s,err=%s,stop=%s)",
                        atoController.isEnabled(id),
                        ato.phase().wireName(),
                        Double.isFinite(ato.stationDistanceB()) ? String.format(Locale.ROOT, "%.2fb", ato.stationDistanceB()) : "none",
                        Double.isFinite(ato.stopErrorB()) ? String.format(Locale.ROOT, "%+.3fb", ato.stopErrorB()) : "n/a",
                        ato.stoppedAtTarget()
                ));
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Phase 2 Stage 2B Command Facade (used by /btdebug phase2b ...)
    // -------------------------------------------------------------------------

    public Path startPhase2bRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        aerodynamicsModel.resetAllMotionRecalcCounters();
        return phase2bTelemetryLogger.start(server, testId, runNo);
    }

    @Nullable
    public Path stopPhase2bRecording() {
        Path closed = phase2bTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
    }

    public int setServiceBrakeDemandAll(@Nullable Double bps2) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            if (bps2 == null || bps2 <= 0.0) {
                serviceBrakeDemands.remove(id);
            } else {
                serviceBrakeDemands.put(id, bps2);
            }
        }
        return ids.size();
    }

    public int setEddyTemperatureAll(double tempC) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            blendedBrakeController.setEddyTemperature(id, tempC);
        }
        return ids.size();
    }

    public int setAirTemperatureAll(double tempC) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            blendedBrakeController.setAirTemperature(id, tempC);
        }
        return ids.size();
    }

    public int setSoundProfileAll(String profileId) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            consistSoundProfiles.put(id, profileId);
        }
        return ids.size();
    }

    public void setVvvfClientRecordRunNo(int runNo) {
        this.vvvfClientRecordRunNo = Math.max(0, runNo);
    }

    public String formatPhase2bStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        RegenAbsorberDevice.AbsorberSummary abs = level != null
                ? RegenAbsorberDevice.summarizeDimension(level.dimension())
                : RegenAbsorberDevice.AbsorberSummary.EMPTY;
        sb.append(String.format(
                Locale.ROOT,
                "recording=%s(%s) target=%s scale=%.2f budget=%d/%d absorber(on=%s,cnt=%d,P=%.1fkW,V=%.0fV) vvvf_rec=%d tick_ms=%.2f",
                phase2bTelemetryLogger.isRecording(),
                phase2bTelemetryLogger.isRecording()
                        ? phase2bTelemetryLogger.activeTestId() + "_run" + phase2bTelemetryLogger.activeRunNo()
                                + " rows=" + phase2bTelemetryLogger.rowsWritten()
                        : "idle",
                selectedCommandConsistId != null ? shortId(selectedCommandConsistId) : "all",
                Phase1Config.mechanicalPowerScale(),
                preloader.getEffectiveLoadedChunks(),
                preloader.getGlobalBudgetCap(),
                RegenAbsorberDevice.isGlobalEnabled(),
                abs.deviceCount(),
                abs.totalAbsorbedPowerW() / 1000.0,
                abs.maxTerminalVoltageV(),
                this.vvvfClientRecordRunNo,
                this.lastServerTickMs
        ));
        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            BlendedBrakeController.BlendedBrakeSnapshot br = lastBlendedBrakes.get(id);
            AerodynamicsModel.AeroSnapshot ae = lastAeroSnapshots.get(id);
            CeeCircuitBridge.Phase4aEvaluation p4a = lastPhase4a.get(id);
            SplineChunkPreloader.PreloadSnapshot pl = lastPreloadSnapshots.get(id);
            double posX = Double.NaN;
            double posZ = Double.NaN;
            if (consist != null && consist.leadCar().worldBox() != null) {
                var bb = consist.leadCar().worldBox();
                posX = 0.5 * (bb.minX() + bb.maxX());
                posZ = 0.5 * (bb.minZ() + bb.maxZ());
            }
            TrackCursor c = cursors.get(id);
            double dirX = c != null ? c.travelDirCopy().x : 0.0;
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s:%dcar] pos=(%.1f,%.1f) dirX=%+.1f v=%.2fb/s prof=%s",
                    shortId(id),
                    consist != null ? consist.carCount() : 1,
                    posX,
                    posZ,
                    dirX,
                    physicsBridge.getLastMeasuredSpeedBps(id),
                    consistSoundProfiles.getOrDefault(id, Phase2Config.defaultSoundProfile())
            ));
            if (br != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " brake(dem=%.2f reg=%.2f ed=%.2f[%.0fC%s] air=%.2f[%.0fC/%.2f] emg=%.2f fade=%.2f)",
                        br.brakeDemandBps2(),
                        br.regenBrakeBps2(),
                        br.eddyBrakeBps2(),
                        br.eddyTempC(),
                        br.eddyOverheated() ? "!" : "",
                        br.airBrakeBps2(),
                        br.airTempC(),
                        br.airEfficiency(),
                        br.emergencyBrakeBps2(),
                        br.regenFadeFactor()
                ));
            }
            if (p4a != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " cee(V=%.0fV P=%.1fkW reg=%.1f/%.1fkW)",
                        p4a.wireVoltageV(),
                        p4a.drawnPowerW() / 1000.0,
                        p4a.regenAcceptedW() / 1000.0,
                        p4a.regenInjectedW() / 1000.0
                ));
            }
            if (ae != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " aero(C=%.4f recalc=%d rho=%.2f tun=%s hood=%s peak=%.0fPa)",
                        ae.cAeroCached(),
                        ae.cAeroRecalcCountDuringMotion(),
                        ae.rhoEff(),
                        ae.inTunnel(),
                        ae.tunnelHoodDetected(),
                        ae.tunnelPressurePeakPa()
                ));
            }
            if (pl != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " chunks(eff=%d t1=%d t2=%d newGen=%d/%d)",
                        pl.effectiveLoadedChunks(),
                        pl.tier1EffectiveChunks(),
                        pl.tier2EffectiveChunks(),
                        pl.newGenRequestsThisTick(),
                        pl.pendingNewGenChunks()
                ));
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Phase 3 Stage 3A Command Facade (used by /btdebug phase3a ...)
    // -------------------------------------------------------------------------

    @Nullable
    public TrainConsistSnapshot getLastConsistSnapshot(UUID consistId) {
        return lastConsists.get(consistId);
    }

    public boolean isAnyConsistMoving() {
        for (UUID id : activeTrainIds()) {
            if (physicsBridge.getLastMeasuredSpeedBps(id) > 0.05) {
                return true;
            }
        }
        return false;
    }

    public Path startPhase3aRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        TrainConsistSnapshot.resetEquipmentScanCount();
        return phase3aTelemetryLogger.start(server, "phase3a", testId, runNo);
    }

    public Path startPhase3bRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        TrainConsistSnapshot.resetEquipmentScanCount();
        return phase3aTelemetryLogger.start(server, "phase3b", testId, runNo);
    }

    public double lastServerTickMs() {
        return this.lastServerTickMs;
    }

    @Nullable
    public Path stopPhase3aRecording() {
        Path closed = phase3aTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return closed;
    }

    public int setRawExternalDriveAll(@Nullable Double speedBps) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            physicsBridge.setRawExternalDriveSpeedBps(id, speedBps);
        }
        return ids.size();
    }

    public int setSyntheticAnalogInputAll(@Nullable EmuManualDriveController.SyntheticInput input) {
        List<UUID> ids = commandTargetTrainIds();
        for (UUID id : ids) {
            manualDriveController.setSyntheticInput(id, input);
        }
        return ids.size();
    }

    public String formatManualAnalogStatus() {
        StringBuilder sb = new StringBuilder("[AnalogManual]");
        for (UUID id : commandTargetTrainIds()) {
            EmuManualDriveController.ManualDriveCommand cmd = lastManualCommands.getOrDefault(
                    id, EmuManualDriveController.ManualDriveCommand.INACTIVE
            );
            double v = physicsBridge.getLastMeasuredSpeedBps(id);
            TrackCursor c = cursors.get(id);
            Vector3d td = c != null ? c.travelDirCopy() : new Vector3d();
            sb.append(String.format(
                    Locale.ROOT,
                    " [%s] v=%.2fb/s dir=(%.1f,%.1f) active=%s intent=%s target=%.1f brake=%.2f",
                    shortId(id), v, td.x, td.z, cmd.active(), cmd.intent(), cmd.targetSpeedBps(), cmd.serviceBrakeBps2()
            ));
        }
        return sb.toString();
    }

    public String formatPhase3aStatus(@Nullable ServerLevel level) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "enabled=%s recording=%s(%s) target=%s motor_kw=%.0f regen_kw=%.0f max_kw=%.0f clamp=%s fallback=%s scans=%d tick_ms=%.2f",
                Phase3Config.enabled(),
                phase3aTelemetryLogger.isRecording(),
                phase3aTelemetryLogger.isRecording()
                        ? phase3aTelemetryLogger.activeTestId() + "_run" + phase3aTelemetryLogger.activeRunNo()
                                + " rows=" + phase3aTelemetryLogger.rowsWritten()
                        : "idle",
                selectedCommandConsistId != null ? shortId(selectedCommandConsistId) : "all",
                Phase3Config.motorRatedPowerW() / 1000.0,
                Phase3Config.motorRatedRegenPowerW() / 1000.0,
                Phase3Config.maxConsistTractionPowerW() / 1000.0,
                Phase3Config.nonElectrifiedTargetSpeedClamp(),
                Phase3Config.allowVirtualLegacyEmuFallback(),
                TrainConsistSnapshot.getEquipmentScanCount(),
                this.lastServerTickMs
        ));
        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            CeeCircuitBridge.ConsistStep15Observation cs15 = lastConsistStep15.get(id);
            CeeCircuitBridge.Phase4aEvaluation p4a = lastPhase4a.get(id);
            TiltingBogieController.ConsistDynamicsSnapshot s1b = lastStage1bDynamics.get(id);
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s:%dcar] mode=%s mt=%s motors=%d/%d pantos=%d virt=%s v=%.2fb/s",
                    shortId(id),
                    consist != null ? consist.carCount() : 1,
                    consist != null ? consist.propulsionMode().wireName() : "UNKNOWN",
                    consist != null ? consist.mtFormationLabel() : "?",
                    p4a != null ? p4a.activeEnergizedMotors() : 0,
                    consist != null ? consist.totalTractionMotors() : 0,
                    consist != null ? consist.totalPantographs() : 0,
                    consist != null && consist.virtualEquipmentActive(),
                    physicsBridge.getLastMeasuredSpeedBps(id)
            ));
            if (cs15 != null && p4a != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " cee(tie=%s units=%d vnodes=%d V=%.0fV P=%.1fkW pantoConn=%s)",
                        cs15.tieBreakerClosed() ? "CLOSED" : "OPEN",
                        p4a.hvEnergizedUnits(),
                        p4a.injectedVirtualNodes(),
                        p4a.wireVoltageV(),
                        p4a.drawnPowerW() / 1000.0,
                        cs15.anyPantoConnected()
                ));
            } else {
                sb.append(" cee(BYPASSED:0vnodes,0.0kW)");
            }
            if (s1b != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " bogey=%s lim=%.1fb/s(%s) tilt=%.1fdeg hunt=%s",
                        s1b.dominantBogeyTier().name(),
                        Double.isFinite(s1b.effectiveSpeedLimitBps()) ? s1b.effectiveSpeedLimitBps() : 999.0,
                        s1b.activeSpeedLimitReason(),
                        Math.toDegrees(s1b.leadTiltActualRad()),
                        s1b.huntingWarning()
                ));
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Phase 3 Stage 3C Command Facade (used by /btdebug phase3c ...)
    // -------------------------------------------------------------------------

    public Path startPhase3cRecording(MinecraftServer server, String testId, int runNo) throws IOException {
        List<UUID> ids = commandTargetTrainIds();
        resetAllOriginsForRecording(ids);
        aerodynamicsModel.resetAllMotionRecalcCounters();
        return phase3cTelemetryLogger.startDrive(server.getServerDirectory(), testId, runNo);
    }

    @Nullable
    public Path stopPhase3cRecording() {
        Path file = phase3cTelemetryLogger.currentFile();
        int rows = phase3cTelemetryLogger.stop();
        if (!isAnyRecordingActive()) {
            physicsBridge.setTelemetryTargetTrain(null);
        }
        return rows >= 0 ? file : null;
    }

    public int setConsistRollingStockProfileAll(@Nullable ResourceLocation profileId) {
        List<UUID> ids = commandTargetTrainIds();
        int updated = 0;
        for (UUID id : ids) {
            boolean ok = RollingStockProfileManager.setConsistProfile(id, profileId);
            if (ok) {
                TrainConsistSnapshot consist = lastConsists.get(id);
                if (consist != null) {
                    computerMonitor.writePersistedProfileId(consist, profileId != null ? profileId.toString() : null);
                }
                updated++;
            }
        }
        return updated;
    }

    public void setExperimentalPhysicalRollOverride(@Nullable Boolean enabled) {
        physicalRollController.setRuntimeOverride(enabled);
    }

    public boolean isExperimentalPhysicalRollEnabled() {
        return physicalRollController.isEnabled();
    }

    public String formatPhase3cStatus(@Nullable ServerLevel level) {
        RollingStockProfileManager.ReloadStats stats = RollingStockProfileManager.lastStats();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "recording=%s(%s) target=%s reload_gen=%d profiles=%d(loaded=%d,skip=%d,clamp=%d) phys_roll=%s(cfg=%s,ov=%s,max=%.1fdeg) tick_ms=%.2f",
                phase3cTelemetryLogger.isRecording(),
                phase3cTelemetryLogger.isRecording()
                        ? (phase3cTelemetryLogger.currentFile() != null ? phase3cTelemetryLogger.currentFile().getFileName() : "active")
                                + " rows=" + phase3cTelemetryLogger.rowsWritten()
                        : "idle",
                selectedCommandConsistId != null ? shortId(selectedCommandConsistId) : "all",
                stats.reloadGeneration(),
                stats.totalProfiles(),
                stats.loadedFromDatapack(),
                stats.skippedMalformedCount(),
                stats.clampedFieldCount(),
                physicalRollController.isEnabled(),
                Phase3Config.experimentalPhysicalRoll(),
                physicalRollController.getRuntimeOverride() != null ? physicalRollController.getRuntimeOverride() : "cfg",
                Phase3Config.experimentalPhysicalRollMaxDeg(),
                this.lastServerTickMs
        ));
        List<UUID> ids = activeTrainIds();
        sb.append(" consists=").append(ids.size()).append(" cars=").append(totalActiveCarCount());
        for (UUID id : ids) {
            TrainConsistSnapshot consist = lastConsists.get(id);
            RollingStockProfile prof = lastRollingStockProfiles.get(id);
            AerodynamicsModel.AeroSnapshot ae = lastAeroSnapshots.get(id);
            ExperimentalPhysicalRollController.RollObservation ro = consist != null
                    ? physicalRollController.getObservation(consist.leadCar().subLevelId())
                    : ExperimentalPhysicalRollController.RollObservation.INACTIVE;
            sb.append(String.format(
                    Locale.ROOT,
                    "\n  [%s:%dcar] mode=%s v=%.2fb/s prof=%s(motor=%.0fkW,maxP=%.0fkW,vMax=%.1f,tilt=%.1f,cMult=%.2f,vvvf=%s)",
                    shortId(id),
                    consist != null ? consist.carCount() : 1,
                    consist != null ? consist.propulsionMode().wireName() : "UNKNOWN",
                    physicsBridge.getLastMeasuredSpeedBps(id),
                    prof != null ? prof.id() : "none",
                    prof != null ? prof.propulsion().motorRatedPowerW() / 1000.0 : 0.0,
                    prof != null ? prof.propulsion().maxConsistTractionPowerW() / 1000.0 : 0.0,
                    prof != null ? prof.propulsion().operationalMaxSpeedBps() : 0.0,
                    prof != null ? prof.bogie().maxTiltDeg() : 0.0,
                    prof != null ? prof.aerodynamics().cAeroMultiplier() : 1.0,
                    prof != null ? prof.audio().defaultVvvfProfile() : "none"
            ));
            if (ae != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        " aero(C=%.4f,mRecalc=%d,rRecalc=%d)",
                        ae.cAeroCached(),
                        ae.cAeroRecalcCountDuringMotion(),
                        aerodynamicsModel.getProfileReloadRecalcCount(id)
                ));
            }
            sb.append(String.format(
                    Locale.ROOT,
                    " roll(phys=%s,tgt=%.2fdeg,act=%.2fdeg,err=%.2fdeg,stress=%.3f,glue=%s)",
                    ro.physicalRollActive(),
                    ro.targetRollDeg(),
                    ro.actualPhysicalRollDeg(),
                    ro.rollErrorDeg(),
                    ro.couplingStress(),
                    ro.glueFrameAligned()
            ));
        }
        return sb.toString();
    }

    /**
     * Computes the curve speed-cap lift target (b/s) for {@code NON_ELECTRIFIED} manual consists when
     * Loconautics {@code ManualDrive#curveTop} artificially crushes targetSpeed down to Create's flat
     * {@code trainTurningTopSpeed} (default 14.0 b/s) on every curve regardless of radius, cant, or
     * tilting bogeys.
     *
     * <p>Eligibility:
     * <ul>
     *   <li>Vanilla Create {@link BogeyTier#STANDARD} bogeys on uncanted standard tracks remain untouched
     *       at Loconautics' native {@code trainTurningTopSpeed} (14.0 b/s).</li>
     *   <li>{@link BogeyTier#PASSIVE_TILTING}, {@link BogeyTier#ACTIVE_TILTING}, {@link BogeyTier#HIGH_SPEED},
     *       or any consist on canted / High-Speed Slab track is eligible to lift up to
     *       {@code min(uncappedEngineBps, effectiveControlLimitBps)} while the driver holds forward
     *       throttle or cruise-lock (never while braking, reversing, or holding Space).</li>
     * </ul>
     */
    private static double resolveNonElectrifiedCurveLiftBps(
            TrainConsistSnapshot consist,
            TiltingBogieController.ConsistDynamicsSnapshot stage1b,
            double effectiveControlLimitBps
    ) {
        boolean eligible = stage1b.dominantBogeyTier() != BogeyTier.STANDARD
                || stage1b.leadOnHighSpeedSlab()
                || Math.abs(stage1b.leadCantRad()) >= 0.005;
        if (!eligible) {
            for (TiltingBogieController.CarDynamics cd : stage1b.perCar()) {
                if (cd.bogeyTier() != BogeyTier.STANDARD
                        || cd.onHighSpeedSlab()
                        || Math.abs(cd.cantRad()) >= 0.005) {
                    eligible = true;
                    break;
                }
            }
        }
        if (!eligible) {
            return 0.0;
        }

        ConsistPower.Result powerRes = null;
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ConsistPower.Result r = ConsistPower.resultFor(car.train());
            if (r != null && r.anyPowered()) {
                powerRes = r;
                break;
            }
        }
        if (powerRes == null || !powerRes.anyPowered()) {
            return 0.0;
        }

        double railSumBpt = 0.0;
        double strengthSum = 0.0;
        int poweredAxles = 0;
        for (ConsistPower.Axle axle : powerRes.axles()) {
            if (axle.powered() && axle.strength() > 1.0e-6) {
                railSumBpt += Math.abs(axle.railSpeed());
                strengthSum += Math.abs(axle.strength());
                poweredAxles++;
            }
        }
        if (poweredAxles == 0) {
            return 0.0;
        }
        double avgRailBpt = railSumBpt / poweredAxles;
        double rpmFrac = Mth.clamp((strengthSum / poweredAxles) / 256.0, 0.0, 1.0);
        double gearedScaledBpt = powerRes.gearedTopBpt() * rpmFrac;
        double ceilingBpt = Math.max(0.0, TrainPropulsion.speedCeilingMps()) / 20.0;
        double uncappedEngineBps = Math.min(ceilingBpt, Math.max(avgRailBpt, gearedScaledBpt)) * 20.0;
        if (uncappedEngineBps <= 0.05) {
            return 0.0;
        }

        boolean anyForwardHeld = false;
        boolean anyCruiseLocked = false;
        double maxCruiseBps = 0.0;
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            for (AnalogControllerBlockEntity ctrl : SubLevelBlocks.findAll(sub, AnalogControllerBlockEntity.class)) {
                if (ctrl.isScheduleControlled() || (!ctrl.hasUser() && !ctrl.isLocked())) {
                    continue;
                }
                if (ctrl.isSpaceHeld() || ctrl.heldInput() < 0) {
                    return 0.0;
                }
                if (ctrl.heldInput() > 0) {
                    anyForwardHeld = true;
                } else if (ctrl.isLocked() && Double.isFinite(ctrl.cruiseSpeed())) {
                    anyCruiseLocked = true;
                    maxCruiseBps = Math.max(maxCruiseBps, Math.abs(ctrl.cruiseSpeed()) * 20.0);
                }
            }
        }

        double desiredBps;
        if (anyForwardHeld) {
            desiredBps = uncappedEngineBps;
        } else if (anyCruiseLocked && maxCruiseBps > 0.05) {
            desiredBps = Math.min(maxCruiseBps, uncappedEngineBps);
        } else {
            return 0.0;
        }

        if (Double.isFinite(effectiveControlLimitBps)) {
            desiredBps = Math.min(desiredBps, Math.max(0.0, effectiveControlLimitBps));
        }
        return Math.max(0.0, desiredBps);
    }
}
