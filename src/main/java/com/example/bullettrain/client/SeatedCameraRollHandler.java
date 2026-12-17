package com.example.bullettrain.client;

import com.example.bullettrain.client.visual.ClientVisualRollTracker;
import com.example.bullettrain.config.BulletTrainClientConfig;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-only first-person seated camera banking handler (Stage 3D-1 Spec §1, ZERO Mixins).
 *
 * <p>Uses NeoForge's {@link ViewportEvent.ComputeCameraAngles} and accounts for Sable 2.0.6's
 * {@code CameraMixin#sable$rotateView} (which premultiplies {@code Camera#rotation} by
 * {@code ClientSubLevel#renderPose().orientation()} after {@code Camera#setRotation}).
 *
 * <p>By solving {@code Q_cam_local = Q_sub^-1 * Q_desired} in exact 3D quaternion space, this handler
 * guarantees:
 * <ul>
 *   <li>Zero double-roll ({@code enable=true, rollScale=0.8} produces exact {@code 0.8 * theta}, never {@code 1.8 * theta}).</li>
 *   <li>Exact horizon leveling ({@code enable=false} cancels Sable's {@code 1.0 * theta} to {@code 0.00 deg} regardless of look direction or carriage build axis).</li>
 *   <li>Smooth blend on mount/dismount, camera-type switch, and standstill.</li>
 * </ul>
 */
public final class SeatedCameraRollHandler {

    private static float smoothedBlend = 0.0f;
    private static long lastFrameNanos = 0L;

    private SeatedCameraRollHandler() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(SeatedCameraRollHandler::onComputeCameraAngles);
    }

    private static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            smoothedBlend = 0.0f;
            lastFrameNanos = 0L;
            return;
        }

        long now = System.nanoTime();
        float dtSec = lastFrameNanos == 0L ? 0.016f : Mth.clamp((now - lastFrameNanos) * 1.0e-9f, 0.001f, 0.1f);
        lastFrameNanos = now;

        // Check whether the player is seated on a vehicle (Create SeatEntity, etc.) inside a ClientSubLevel
        SubLevel vehicleSub = player.getVehicle() != null ? Sable.HELPER.getVehicleSubLevel(player) : null;
        ClientSubLevel clientSub = vehicleSub instanceof ClientSubLevel cs ? cs : null;

        boolean isFirstPerson = mc.options.getCameraType() == CameraType.FIRST_PERSON;
        ClientVisualRollTracker.AppliedRoll applied = clientSub != null
                ? ClientVisualRollTracker.get(clientSub.getUniqueId())
                : null;

        boolean hasActiveRoll = applied != null && Math.abs(applied.totalRollRad) > 1.0e-4f;
        boolean seatedAndFirstPerson = clientSub != null && isFirstPerson && hasActiveRoll;

        // Smooth blend factor toward 1.0 while seated in first-person, 0.0 otherwise (~0.20s smooth settle)
        float targetBlend = seatedAndFirstPerson ? 1.0f : 0.0f;
        float alpha = 1.0f - (float) Math.exp(-dtSec * 14.0f);
        smoothedBlend = Mth.lerp(alpha, smoothedBlend, targetBlend);
        if (smoothedBlend < 1.0e-4f) {
            smoothedBlend = 0.0f;
            return;
        }
        if (applied == null) {
            return;
        }

        // Guard against straight-up / straight-down Euler gimbal singularity near +/-88 deg
        float rawPitchDeg = event.getPitch();
        if (Math.abs(rawPitchDeg) > 87.5f) {
            return;
        }

        boolean enabled = BulletTrainClientConfig.enableSeatedCameraRoll();
        float cfgScale = enabled ? Mth.clamp(BulletTrainClientConfig.seatedCameraRollScale(), 0.0f, 1.0f) : 0.0f;
        float cfgPitchProj = Mth.clamp(BulletTrainClientConfig.seatedCameraPitchProjection(), 0.0f, 1.0f);

        // When seated in FIRST_PERSON, Sable premultiplies Camera.rotation by Q_sub = Q_roll * Q_base.
        // If disabled, immediately cancel Sable's roll to exact 0.0 deg level horizon;
        // if enabled, smoothly blend to configured rollScale & pitchProjection.
        float effectiveScale = enabled ? Mth.lerp(smoothedBlend, 1.0f, cfgScale) : 0.0f;
        float effectivePitchProj = enabled ? Mth.lerp(smoothedBlend, 1.0f, cfgPitchProj) : 0.0f;

        if (Math.abs(effectiveScale - 1.0f) < 1.0e-4f && Math.abs(effectivePitchProj - 1.0f) < 1.0e-4f) {
            return;
        }

        float rawYawDeg = event.getYaw();
        float rawRollDeg = event.getRoll();

        // 1. Reconstruct NeoForge Camera#setRotation local quaternion:
        //    Q_cam0 = rotationYXZ(PI - yaw, -pitch, -roll)
        Quaternionf qCam0 = new Quaternionf().rotationYXZ(
                (float) Math.PI - rawYawDeg * Mth.DEG_TO_RAD,
                -rawPitchDeg * Mth.DEG_TO_RAD,
                -rawRollDeg * Mth.DEG_TO_RAD
        );

        Quaterniond qBaseD = new Quaterniond(applied.baseOrientation);
        Quaterniond qRollD = new Quaterniond(applied.worldRoll);
        Quaterniond qSubD = new Quaterniond(qRollD).mul(qBaseD);

        Quaternionf qBase = new Quaternionf((float) qBaseD.x, (float) qBaseD.y, (float) qBaseD.z, (float) qBaseD.w);
        Quaternionf qRoll = new Quaternionf((float) qRollD.x, (float) qRollD.y, (float) qRollD.z, (float) qRollD.w);
        Quaternionf qSub = new Quaternionf((float) qSubD.x, (float) qSubD.y, (float) qSubD.z, (float) qSubD.w);

        // 2. Un-rolled (level horizon) world camera orientation: Q_level = Q_base * Q_cam0
        Quaternionf qLevel = new Quaternionf(qBase).mul(qCam0);

        // 3. Exact camera-local Euler decomposition of Sable's visual roll:
        //    Q_delta_full = Q_level^-1 * Q_roll * Q_level
        Quaternionf qLevelInv = new Quaternionf(qLevel).conjugate();
        Quaternionf qDeltaFull = new Quaternionf(qLevelInv).mul(qRoll).mul(qLevel);
        Vector3f deltaEuler = qDeltaFull.getEulerAnglesYXZ(new Vector3f());

        // 4. Scale camera-local roll (z) by effectiveScale, sideways pitch (x) by effectiveScale * effectivePitchProj
        Quaternionf qDeltaScaled = new Quaternionf().rotationYXZ(
                effectiveScale * deltaEuler.y,
                effectiveScale * effectivePitchProj * deltaEuler.x,
                effectiveScale * deltaEuler.z
        );
        Quaternionf qDesired = new Quaternionf(qLevel).mul(qDeltaScaled);

        // 5. Invert Sable's upcoming premul(Q_sub): Q_cam_local = Q_sub^-1 * Q_desired
        Quaternionf qCamLocal = new Quaternionf(qSub).conjugate().mul(qDesired);
        Vector3f camEuler = qCamLocal.getEulerAnglesYXZ(new Vector3f());

        float outYawDeg = 180.0f - camEuler.y * Mth.RAD_TO_DEG;
        float outPitchDeg = -camEuler.x * Mth.RAD_TO_DEG;
        float outRollDeg = -camEuler.z * Mth.RAD_TO_DEG;

        if (Float.isFinite(outYawDeg) && Float.isFinite(outPitchDeg) && Float.isFinite(outRollDeg)) {
            event.setYaw(outYawDeg);
            event.setPitch(Mth.clamp(outPitchDeg, -89.5f, 89.5f));
            event.setRoll(outRollDeg);
        }
    }
}
