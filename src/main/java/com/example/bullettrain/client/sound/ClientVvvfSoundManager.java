package com.example.bullettrain.client.sound;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.registry.ModSounds;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.SoundManager;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.joml.Vector3d;

/**
 * Client-only M-car-gated 3D VVVF sound coordinator (ZERO server audio overhead, ZERO {@code BlockState} writes;
 * Phase 2 {@code 2B-T3}, Phase 3 Stage 3A §1.4 {@code 3A-T3}).
 *
 * <p>Per-carriage instantiation policy:
 * <ul>
 *   <li><b>M-car ({@code hasTractionMotor == true}):</b> instantiates all 8 looping layers — 3 inverter bands
 *       ({@code async}, {@code sync}, {@code onepulse}), 2 gear bands ({@code gear_low}, {@code gear_high}),
 *       1 underfloor motor blower ({@code blower}) tracked in 3D at {@code renderPose() + motorLocalOffset},
 *       plus 2 ambient layers ({@code aero_wind}, {@code tunnel_rumble}) at {@code renderPose().position()}.</li>
 *   <li><b>T-car ({@code hasTractionMotor == false}) &amp; {@code NON_ELECTRIFIED} car:</b> NEVER creates or
 *       plays any of the 6 motor/inverter/gear/blower {@link VvvfLayerSoundInstance} channels (strictly {@code 0.0}
 *       volume &amp; saves 6 OpenAL channels per trailer car); instantiates ONLY {@code aero_wind} and
 *       {@code tunnel_rumble}.</li>
 * </ul>
 */
public final class ClientVvvfSoundManager {

    public static final String CSV_HEADER =
            "client_tick,sublevel_id,sound_profile,speed_bps,traction_ratio,regen_ratio,hv_energized,in_tunnel,"
                    + "phase_tag,inverter_mode,inverter_vol,inverter_pitch,gear_vol,gear_pitch,"
                    + "blower_aero_vol,tunnel_vol,disconnect_transient,re_energize_ramp,server_overhead_ms";

    public static final String STAGE3A_CSV_HEADER =
            "client_tick,sublevel_id,car_role,propulsion_mode,has_traction_motor,unit_energized,"
                    + "sound_profile,speed_bps,traction_ratio,regen_ratio,in_tunnel,phase_tag,"
                    + "motor_layers_instantiated,motor_offset_x,motor_offset_y,motor_offset_z,"
                    + "sound_pos_x,sound_pos_y,sound_pos_z,"
                    + "inverter_mode,inverter_vol,inverter_pitch,gear_vol,gear_pitch,"
                    + "blower_vol,aero_vol,tunnel_vol,disconnect_transient,re_energize_ramp,server_overhead_ms";

    private static final double MAX_AUDIBLE_DIST_SQ = 72.0 * 72.0;

    private static final class CarriageAudioRig {
        final UUID subLevelId;
        final boolean motorLayersInstantiated;
        final VvvfSoundState state = new VvvfSoundState();
        @Nullable final VvvfLayerSoundInstance asyncLayer;
        @Nullable final VvvfLayerSoundInstance syncLayer;
        @Nullable final VvvfLayerSoundInstance onePulseLayer;
        @Nullable final VvvfLayerSoundInstance gearLowLayer;
        @Nullable final VvvfLayerSoundInstance gearHighLayer;
        @Nullable final VvvfLayerSoundInstance blowerLayer;
        final VvvfLayerSoundInstance aeroLayer;
        final VvvfLayerSoundInstance tunnelLayer;

        CarriageAudioRig(
                UUID subLevelId,
                boolean hasTractionMotor,
                double baseX,
                double baseY,
                double baseZ,
                double motorWorldX,
                double motorWorldY,
                double motorWorldZ,
                float motorOffX,
                float motorOffY,
                float motorOffZ,
                SoundManager sm
        ) {
            this.subLevelId = subLevelId;
            this.motorLayersInstantiated = hasTractionMotor;
            if (hasTractionMotor) {
                this.asyncLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_ASYNC.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                this.syncLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_SYNC.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                this.onePulseLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_ONEPULSE.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                this.gearLowLayer = new VvvfLayerSoundInstance(ModSounds.GEAR_LOW.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                this.gearHighLayer = new VvvfLayerSoundInstance(ModSounds.GEAR_HIGH.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                this.blowerLayer = new VvvfLayerSoundInstance(ModSounds.BLOWER.get(), subLevelId, motorWorldX, motorWorldY, motorWorldZ, true, motorOffX, motorOffY, motorOffZ);
                sm.play(asyncLayer);
                sm.play(syncLayer);
                sm.play(onePulseLayer);
                sm.play(gearLowLayer);
                sm.play(gearHighLayer);
                sm.play(blowerLayer);
            } else {
                // T-cars and NON_ELECTRIFIED cars NEVER instantiate or play motor/VVVF/gear/blower channels!
                this.asyncLayer = null;
                this.syncLayer = null;
                this.onePulseLayer = null;
                this.gearLowLayer = null;
                this.gearHighLayer = null;
                this.blowerLayer = null;
            }
            this.aeroLayer = new VvvfLayerSoundInstance(ModSounds.AERO_WIND.get(), subLevelId, baseX, baseY, baseZ);
            this.tunnelLayer = new VvvfLayerSoundInstance(ModSounds.TUNNEL_RUMBLE.get(), subLevelId, baseX, baseY, baseZ);
            sm.play(aeroLayer);
            sm.play(tunnelLayer);
        }

        void apply(VvvfSoundState.FrameOutput frame, float motorOffX, float motorOffY, float motorOffZ) {
            if (motorLayersInstantiated) {
                if (asyncLayer != null) {
                    asyncLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    asyncLayer.updateTargets(frame.asyncVol(), frame.asyncPitch());
                }
                if (syncLayer != null) {
                    syncLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    syncLayer.updateTargets(frame.syncVol(), frame.syncPitch());
                }
                if (onePulseLayer != null) {
                    onePulseLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    onePulseLayer.updateTargets(frame.onePulseVol(), frame.onePulsePitch());
                }
                if (gearLowLayer != null) {
                    gearLowLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    gearLowLayer.updateTargets(frame.gearLowVol(), frame.gearLowPitch());
                }
                if (gearHighLayer != null) {
                    gearHighLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    gearHighLayer.updateTargets(frame.gearHighVol(), frame.gearHighPitch());
                }
                if (blowerLayer != null) {
                    blowerLayer.updateLocalOffset(motorOffX, motorOffY, motorOffZ);
                    blowerLayer.updateTargets(frame.blowerVol(), frame.blowerPitch());
                }
            }
            aeroLayer.updateTargets(frame.aeroVol(), frame.aeroPitch());
            tunnelLayer.updateTargets(frame.tunnelVol(), frame.tunnelPitch());
        }

        void stopAll(SoundManager sm) {
            stopOne(sm, asyncLayer);
            stopOne(sm, syncLayer);
            stopOne(sm, onePulseLayer);
            stopOne(sm, gearLowLayer);
            stopOne(sm, gearHighLayer);
            stopOne(sm, blowerLayer);
            stopOne(sm, aeroLayer);
            stopOne(sm, tunnelLayer);
        }

        private static void stopOne(SoundManager sm, @Nullable VvvfLayerSoundInstance inst) {
            if (inst != null) {
                inst.requestStop();
                sm.stop(inst);
            }
        }
    }

    private static final Map<UUID, CarriageAudioRig> RIGS = new HashMap<>();
    private static boolean registered;
    private static long clientTickCounter;

    @Nullable
    private static BufferedWriter csvWriter;
    private static int activeRecordRunNo;
    @Nullable
    private static UUID activeRecordSubLevelId;

    private ClientVvvfSoundManager() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(ClientVvvfSoundManager::onClientTickPost);
        NeoForge.EVENT_BUS.addListener(ClientVvvfSoundManager::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(ClientVvvfSoundManager::onClientLogout);
        registered = true;
    }

    private static void onClientTickPost(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        clientTickCounter++;
        SubLevelContainer container = SubLevelContainer.getContainer(mc.level);
        if (container == null) {
            stopAllRigs(mc.getSoundManager());
            closeRecorder();
            return;
        }

        SoundManager sm = mc.getSoundManager();
        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();

        int desiredRecordRun = 0;
        UUID closestRecordSub = null;
        double closestRecordDistSq = Double.MAX_VALUE;

        for (Map.Entry<UUID, ClientCarriageVisualCache.CarriageVisualState> entry : ClientCarriageVisualCache.allEntries().entrySet()) {
            UUID subId = entry.getKey();
            ClientCarriageVisualCache.CarriageVisualState vis = entry.getValue();
            SubLevel sub = container.getSubLevel(subId);
            if (!(sub instanceof ClientSubLevel csl) || csl.isRemoved()) {
                CarriageAudioRig old = RIGS.remove(subId);
                if (old != null) {
                    old.stopAll(sm);
                }
                continue;
            }
            var pose = csl.renderPose();
            var pos = pose.position();
            double dx = pos.x() - px;
            double dy = pos.y() - py;
            double dz = pos.z() - pz;
            double distSq = dx * dx + dy * dy + dz * dz;

            if (vis.vvvfRecordRunNo > 0 && distSq < closestRecordDistSq) {
                closestRecordDistSq = distSq;
                desiredRecordRun = vis.vvvfRecordRunNo;
                closestRecordSub = subId;
            }

            if (distSq > MAX_AUDIBLE_DIST_SQ && vis.vvvfRecordRunNo <= 0) {
                CarriageAudioRig old = RIGS.remove(subId);
                if (old != null) {
                    old.stopAll(sm);
                }
                continue;
            }

            CarriageAudioRig existing = RIGS.get(subId);
            if (existing != null && existing.motorLayersInstantiated != vis.hasTractionMotor) {
                existing.stopAll(sm);
                RIGS.remove(subId);
                existing = null;
            }

            Vector3d worldOff = pose.orientation().transform(new Vector3d(vis.motorOffsetX, vis.motorOffsetY, vis.motorOffsetZ));
            double motorWorldX = pos.x() + worldOff.x;
            double motorWorldY = pos.y() + worldOff.y;
            double motorWorldZ = pos.z() + worldOff.z;

            CarriageAudioRig rig = existing;
            if (rig == null) {
                rig = new CarriageAudioRig(
                        subId,
                        vis.hasTractionMotor,
                        pos.x(),
                        pos.y(),
                        pos.z(),
                        motorWorldX,
                        motorWorldY,
                        motorWorldZ,
                        vis.motorOffsetX,
                        vis.motorOffsetY,
                        vis.motorOffsetZ,
                        sm
                );
                RIGS.put(subId, rig);
            }

            VvvfSoundProfile profile = VvvfSoundProfile.resolve(vis.soundProfile);
            VvvfSoundState.FrameOutput frame = rig.state.tick(
                    profile,
                    vis.speedBps,
                    vis.tractionRatio,
                    vis.regenRatio,
                    vis.hasTractionMotor,
                    vis.unitEnergized,
                    vis.inTunnel,
                    vis.tunnelPressureNorm
            );
            rig.apply(frame, vis.motorOffsetX, vis.motorOffsetY, vis.motorOffsetZ);

            if (vis.vvvfRecordRunNo > 0 && subId.equals(closestRecordSub)) {
                ensureRecorderOpen(vis.vvvfRecordRunNo, subId);
                writeCsvRow(subId, vis, frame);
            }
        }

        if (desiredRecordRun <= 0 && activeRecordRunNo > 0) {
            closeRecorder();
        }

        Iterator<Map.Entry<UUID, CarriageAudioRig>> it = RIGS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, CarriageAudioRig> e = it.next();
            if (ClientCarriageVisualCache.get(e.getKey()) == null) {
                e.getValue().stopAll(sm);
                it.remove();
            }
        }
    }

    private static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        stopAllRigs(Minecraft.getInstance().getSoundManager());
        closeRecorder();
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            stopAllRigs(Minecraft.getInstance().getSoundManager());
            closeRecorder();
        }
    }

    private static void stopAllRigs(SoundManager sm) {
        for (CarriageAudioRig rig : RIGS.values()) {
            rig.stopAll(sm);
        }
        RIGS.clear();
    }

    private static void ensureRecorderOpen(int runNo, UUID subId) {
        if (csvWriter != null && activeRecordRunNo == runNo) {
            return;
        }
        closeRecorder();
        try {
            Path dir = Minecraft.getInstance().gameDirectory.toPath()
                    .resolve("logs")
                    .resolve("bullet_train")
                    .resolve("phase2b");
            Files.createDirectories(dir);
            Path file = dir.resolve("2b_t3_vvvf_run" + runNo + ".csv");
            csvWriter = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            csvWriter.write(CSV_HEADER);
            csvWriter.newLine();
            csvWriter.flush();
            activeRecordRunNo = runNo;
            activeRecordSubLevelId = subId;
            CreateBulletTrain.LOGGER.info("[Phase2B] Client VVVF telemetry recording started: {}", file.toAbsolutePath());
        } catch (IOException ex) {
            CreateBulletTrain.LOGGER.warn("[Phase2B] Failed opening client VVVF telemetry CSV: {}", ex.getMessage());
            closeRecorder();
        }
    }

    private static void writeCsvRow(
            UUID subId,
            ClientCarriageVisualCache.CarriageVisualState vis,
            VvvfSoundState.FrameOutput f
    ) {
        if (csvWriter == null) {
            return;
        }
        String phaseTag = classifyPhaseTag(vis);
        try {
            csvWriter.write(String.format(
                    Locale.ROOT,
                    "%d,%s,%s,%.4f,%.4f,%.4f,%s,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,0.0000",
                    clientTickCounter,
                    subId.toString().substring(0, 8),
                    f.soundProfileId(),
                    vis.speedBps,
                    vis.tractionRatio,
                    vis.regenRatio,
                    vis.unitEnergized,
                    vis.inTunnel,
                    phaseTag,
                    f.inverterMode().wireName(),
                    f.inverterTotalVol(),
                    f.inverterPrimaryPitch(),
                    f.gearTotalVol(),
                    f.gearEffectivePitch(),
                    f.blowerAeroVol(),
                    f.tunnelVol(),
                    f.disconnectTransient(),
                    f.reEnergizeRamp()
            ));
            csvWriter.newLine();
        } catch (IOException ex) {
            CreateBulletTrain.LOGGER.warn("[Phase2B] Failed writing VVVF CSV row: {}", ex.getMessage());
            closeRecorder();
        }
    }

    private static String classifyPhaseTag(ClientCarriageVisualCache.CarriageVisualState vis) {
        if (vis.inTunnel) {
            return "tunnel";
        }
        if (!vis.unitEnergized) {
            return "disconnected";
        }
        if (vis.regenRatio > 0.01f) {
            return "regen";
        }
        if (vis.tractionRatio > 0.01f) {
            return "traction";
        }
        return "coast";
    }

    private static void closeRecorder() {
        if (csvWriter != null) {
            try {
                csvWriter.flush();
                csvWriter.close();
            } catch (IOException ignored) {
            }
            csvWriter = null;
        }
        activeRecordRunNo = 0;
        activeRecordSubLevelId = null;
    }
}
