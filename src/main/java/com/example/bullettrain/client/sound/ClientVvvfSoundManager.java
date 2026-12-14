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

/**
 * Client-only 4-layer VVVF sound coordinator (ZERO server audio overhead, ZERO {@code BlockState} writes).
 *
 * <p>Reads piggybacked propulsion/regen/tunnel/profile telemetry from {@link ClientCarriageVisualCache},
 * ticks one {@link VvvfSoundState} per audible carriage {@link ClientSubLevel}, drives 7 looping
 * {@link VvvfLayerSoundInstance} channels through {@link SoundManager}, and optionally records live
 * {@code 2B-T3} client state-transition telemetry CSVs when {@code vvvfRecordRunNo > 0}.
 */
public final class ClientVvvfSoundManager {

    public static final String CSV_HEADER =
            "client_tick,sublevel_id,sound_profile,speed_bps,traction_ratio,regen_ratio,hv_energized,in_tunnel,"
                    + "phase_tag,inverter_mode,inverter_vol,inverter_pitch,gear_vol,gear_pitch,"
                    + "blower_aero_vol,tunnel_vol,disconnect_transient,re_energize_ramp,server_overhead_ms";

    private static final double MAX_AUDIBLE_DIST_SQ = 72.0 * 72.0;

    private static final class CarriageAudioRig {
        final UUID subLevelId;
        final VvvfSoundState state = new VvvfSoundState();
        final VvvfLayerSoundInstance asyncLayer;
        final VvvfLayerSoundInstance syncLayer;
        final VvvfLayerSoundInstance onePulseLayer;
        final VvvfLayerSoundInstance gearLowLayer;
        final VvvfLayerSoundInstance gearHighLayer;
        final VvvfLayerSoundInstance blowerAeroLayer;
        final VvvfLayerSoundInstance tunnelLayer;

        CarriageAudioRig(UUID subLevelId, double x, double y, double z, SoundManager sm) {
            this.subLevelId = subLevelId;
            this.asyncLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_ASYNC.get(), subLevelId, x, y, z);
            this.syncLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_SYNC.get(), subLevelId, x, y, z);
            this.onePulseLayer = new VvvfLayerSoundInstance(ModSounds.VVVF_ONEPULSE.get(), subLevelId, x, y, z);
            this.gearLowLayer = new VvvfLayerSoundInstance(ModSounds.GEAR_LOW.get(), subLevelId, x, y, z);
            this.gearHighLayer = new VvvfLayerSoundInstance(ModSounds.GEAR_HIGH.get(), subLevelId, x, y, z);
            this.blowerAeroLayer = new VvvfLayerSoundInstance(ModSounds.BLOWER_AERO.get(), subLevelId, x, y, z);
            this.tunnelLayer = new VvvfLayerSoundInstance(ModSounds.TUNNEL_RUMBLE.get(), subLevelId, x, y, z);
            sm.play(asyncLayer);
            sm.play(syncLayer);
            sm.play(onePulseLayer);
            sm.play(gearLowLayer);
            sm.play(gearHighLayer);
            sm.play(blowerAeroLayer);
            sm.play(tunnelLayer);
        }

        void apply(VvvfSoundState.FrameOutput frame) {
            asyncLayer.updateTargets(frame.asyncVol(), frame.asyncPitch());
            syncLayer.updateTargets(frame.syncVol(), frame.syncPitch());
            onePulseLayer.updateTargets(frame.onePulseVol(), frame.onePulsePitch());
            gearLowLayer.updateTargets(frame.gearLowVol(), frame.gearLowPitch());
            gearHighLayer.updateTargets(frame.gearHighVol(), frame.gearHighPitch());
            blowerAeroLayer.updateTargets(frame.blowerAeroVol(), frame.blowerAeroPitch());
            tunnelLayer.updateTargets(frame.tunnelVol(), frame.tunnelPitch());
        }

        void stopAll(SoundManager sm) {
            asyncLayer.requestStop();
            syncLayer.requestStop();
            onePulseLayer.requestStop();
            gearLowLayer.requestStop();
            gearHighLayer.requestStop();
            blowerAeroLayer.requestStop();
            tunnelLayer.requestStop();
            sm.stop(asyncLayer);
            sm.stop(syncLayer);
            sm.stop(onePulseLayer);
            sm.stop(gearLowLayer);
            sm.stop(gearHighLayer);
            sm.stop(blowerAeroLayer);
            sm.stop(tunnelLayer);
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
            var pos = csl.renderPose().position();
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

            CarriageAudioRig rig = RIGS.computeIfAbsent(
                    subId,
                    id -> new CarriageAudioRig(id, pos.x(), pos.y(), pos.z(), sm)
            );
            VvvfSoundProfile profile = VvvfSoundProfile.resolve(vis.soundProfile);
            VvvfSoundState.FrameOutput frame = rig.state.tick(
                    profile,
                    vis.speedBps,
                    vis.tractionRatio,
                    vis.regenRatio,
                    vis.hvEnergized,
                    vis.inTunnel,
                    vis.tunnelPressureNorm
            );
            rig.apply(frame);

            if (vis.vvvfRecordRunNo > 0 && subId.equals(closestRecordSub)) {
                ensureRecorderOpen(vis.vvvfRecordRunNo, subId);
                writeCsvRow(subId, vis, frame);
            }
        }

        if (desiredRecordRun <= 0 && activeRecordRunNo > 0) {
            closeRecorder();
        }

        // Prune rigs whose cache entries disappeared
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
                    vis.hvEnergized,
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
        if (!vis.hvEnergized) {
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
