package com.example.bullettrain.client;

import com.example.bullettrain.client.visual.ClientVisualRollTracker;
import com.example.bullettrain.config.BulletTrainClientConfig;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.lang.ref.WeakReference;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-only first-person camera banking &amp; smooth mount/dismount transition handler (Stage 3D-1, ZERO Mixins).
 *
 * <p>Matches Sable 2.0.6's {@code CameraMixin#sable$rotateView} ({@code EntitySubLevelRotationHelper}) exact
 * trigger conditions (seated vehicle or sleeping inside a {@code ClientSubLevel} while in {@code FIRST_PERSON})
 * and maintains continuous real-time exponential interpolation ({@code tau = 0.20 s}) across ALL transitions:
 * <ul>
 *   <li><b>Mounting / sitting down (Sable {@code 0 -> theta}):</b> cancels 100% of Sable's 1-frame jump on frame 1
 *       and smoothly eases from {@code 0 deg} to {@code rollScale * theta}.</li>
 *   <li><b>Dismounting / stepping / jumping off (Sable {@code theta -> 0}):</b> carries over {@code currentRollRad}
 *       into {@link ViewportEvent.ComputeCameraAngles} and smoothly decays back to {@code 0 deg} over {@code ~0.20 s}.</li>
 *   <li><b>Standing / walking aboard ({@code getVehicle() == null && getTrackingSubLevel != null}):</b> holds level
 *       horizon {@code 0 deg} when {@code apply_camera_roll_while_standing = false} (default), or smoothly banks
 *       when enabled.</li>
 *   <li><b>Clean state resets:</b> resets immediately on logout, respawn, dimension switch, and non-first-person
 *       camera mode switch so zero stale roll ever persists.</li>
 * </ul>
 */
public final class SeatedCameraRollHandler {

    /** Exponential smoothing time constant (seconds) for mount, dismount, and standing transitions. */
    private static final float SMOOTH_TAU_SEC = 0.20f;
    private static final float EPSILON_RAD = 1.0e-4f;

    private static boolean registered;
    private static float currentRollRad = 0.0f;
    private static float activeFwdX = 1.0f;
    private static float activeFwdZ = 0.0f;
    private static boolean hasActiveAxis = false;
    private static long lastFrameNanos = 0L;
    private static WeakReference<Level> lastLevelRef = new WeakReference<>(null);

    private SeatedCameraRollHandler() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        NeoForge.EVENT_BUS.addListener(SeatedCameraRollHandler::onComputeCameraAngles);
        NeoForge.EVENT_BUS.addListener(SeatedCameraRollHandler::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(SeatedCameraRollHandler::onPlayerClone);
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        resetState();
        ClientVisualRollTracker.clear();
    }

    private static void onPlayerClone(ClientPlayerNetworkEvent.Clone event) {
        resetState();
    }

    private static void resetState() {
        currentRollRad = 0.0f;
        activeFwdX = 1.0f;
        activeFwdZ = 0.0f;
        hasActiveAxis = false;
        lastFrameNanos = 0L;
    }

    private static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        Level level = mc.level;
        if (player == null || level == null) {
            resetState();
            lastLevelRef = new WeakReference<>(null);
            return;
        }

        // Clean reset on dimension change
        if (lastLevelRef.get() != level) {
            resetState();
            lastLevelRef = new WeakReference<>(level);
        }

        // First-person only; clean reset when switching to third-person or unlocked camera
        if (mc.options.getCameraType() != CameraType.FIRST_PERSON) {
            resetState();
            return;
        }

        long now = System.nanoTime();
        float dtSec = lastFrameNanos == 0L ? 0.016f : Mth.clamp((now - lastFrameNanos) * 1.0e-9f, 0.001f, 0.1f);
        lastFrameNanos = now;

        // 1. Detect exact Sable CameraMixin#sable$rotateView trigger state (EntitySubLevelRotationHelper)
        ClientSubLevel sableRotatedSub = resolveSableCameraRotatedSubLevel(player, level);
        ClientSubLevel standingSub = null;
        if (sableRotatedSub == null) {
            SubLevel tracked = Sable.HELPER.getTrackingSubLevel(player);
            if (tracked instanceof ClientSubLevel cs) {
                standingSub = cs;
            }
        }

        boolean rollEnabled = BulletTrainClientConfig.enableSeatedCameraRoll();
        float rollScale = rollEnabled ? Mth.clamp(BulletTrainClientConfig.seatedCameraRollScale(), 0.0f, 1.0f) : 0.0f;
        float cfgPitchProj = Mth.clamp(BulletTrainClientConfig.seatedCameraPitchProjection(), 0.0f, 1.0f);
        boolean standingRollEnabled = rollEnabled && BulletTrainClientConfig.applyCameraRollWhileStanding();

        // 2. Resolve target world-axis roll angle & continuous tangent axis
        ClientVisualRollTracker.AppliedRoll sableApplied = sableRotatedSub != null
                ? ClientVisualRollTracker.get(sableRotatedSub.getUniqueId())
                : null;
        ClientVisualRollTracker.AppliedRoll standingApplied = standingSub != null
                ? ClientVisualRollTracker.get(standingSub.getUniqueId())
                : null;

        float targetRollRad = 0.0f;
        if (sableApplied != null) {
            targetRollRad = updateAxisAndResolveTarget(sableApplied, rollScale);
        } else if (standingApplied != null) {
            targetRollRad = updateAxisAndResolveTarget(standingApplied, standingRollEnabled ? rollScale : 0.0f);
        }

        // 3. Continuous real-time exponential interpolation (tau = 0.20 s)
        float alpha = 1.0f - (float) Math.exp(-dtSec / SMOOTH_TAU_SEC);
        if (!rollEnabled && sableApplied != null) {
            // When user explicitly disables camera roll, lock directly to level horizon 0.0 deg while seated
            currentRollRad = 0.0f;
        } else {
            currentRollRad = Mth.lerp(alpha, currentRollRad, targetRollRad);
            if (Math.abs(currentRollRad) < EPSILON_RAD && Math.abs(targetRollRad) < EPSILON_RAD) {
                currentRollRad = 0.0f;
            }
        }

        // Guard against straight-up / straight-down Euler gimbal singularity near +/-88 deg
        float rawPitchDeg = event.getPitch();
        if (Math.abs(rawPitchDeg) > 87.5f) {
            return;
        }

        float rawYawDeg = event.getYaw();
        float rawRollDeg = event.getRoll();

        // Reconstruct NeoForge Camera#setRotation local quaternion: Q_cam0 = rotationYXZ(PI - yaw, -pitch, -roll)
        Quaternionf qCam0 = new Quaternionf().rotationYXZ(
                (float) Math.PI - rawYawDeg * Mth.DEG_TO_RAD,
                -rawPitchDeg * Mth.DEG_TO_RAD,
                -rawRollDeg * Mth.DEG_TO_RAD
        );

        // 4A. Sable IS applying Q_sub = Q_roll * Q_base in CameraMixin#sable$rotateView right after this event
        if (sableApplied != null) {
            if (Math.abs(sableApplied.totalRollRad) <= EPSILON_RAD && Math.abs(currentRollRad) <= EPSILON_RAD) {
                return;
            }
            Quaterniond qBaseD = new Quaterniond(sableApplied.baseOrientation);
            Quaterniond qRollD = new Quaterniond(sableApplied.worldRoll);
            Quaterniond qSubD = new Quaterniond(qRollD).mul(qBaseD);

            Quaternionf qBase = toQuatF(qBaseD);
            Quaternionf qSub = toQuatF(qSubD);

            // Un-rolled world camera orientation (level horizon): Q_level = Q_base * Q_cam0
            Quaternionf qLevel = new Quaternionf(qBase).mul(qCam0);
            Quaternionf qDesired = applyDesiredWorldRoll(qLevel, currentRollRad, cfgPitchProj);

            // Invert Sable's upcoming premul(Q_sub): Q_cam_local = Q_sub^-1 * Q_desired
            Quaternionf qCamLocal = new Quaternionf(qSub).conjugate().mul(qDesired);
            writeAngles(event, qCamLocal);
            return;
        }

        // 4B. Sable is NOT applying Q_sub (dismounted decay, standing/walking, or jumped off)
        if (Math.abs(currentRollRad) <= EPSILON_RAD || !hasActiveAxis) {
            return;
        }

        Quaternionf qDesired = applyDesiredWorldRoll(qCam0, currentRollRad, cfgPitchProj);
        writeAngles(event, qDesired);
    }

    /**
     * Exact mirror of Sable's {@code EntitySubLevelRotationHelper.getSubLevelInheritedOrientation} for
     * {@code Type.CAMERA}: returns the {@link ClientSubLevel} whose {@code renderPose().orientation()} Sable
     * will premultiply onto {@code Camera#rotation}, or {@code null} if Sable will not rotate the camera.
     */
    private static ClientSubLevel resolveSableCameraRotatedSubLevel(LocalPlayer player, Level level) {
        if (player.isSleeping() && player.getSleepingPos().isPresent()) {
            SubLevel sleepSub = Sable.HELPER.getContaining(level, player.getSleepingPos().get());
            if (sleepSub instanceof ClientSubLevel cs) {
                return cs;
            }
        }
        Entity vehicle = player.getVehicle();
        if (vehicle != null) {
            SubLevel vehicleSub = Sable.HELPER.getContaining(vehicle);
            if (vehicleSub instanceof ClientSubLevel cs) {
                return cs;
            }
        }
        return null;
    }

    /**
     * Updates the remembered horizontal rail tangent without sign flips if the carriage direction reverses,
     * and returns the consistently-signed target roll angle.
     */
    private static float updateAxisAndResolveTarget(ClientVisualRollTracker.AppliedRoll applied, float scale) {
        float fx = applied.worldFwdX;
        float fz = applied.worldFwdZ;
        float lenSq = fx * fx + fz * fz;
        float targetRoll = applied.totalRollRad * scale;
        if (lenSq > 1.0e-6f) {
            float inv = (float) (1.0 / Math.sqrt(lenSq));
            fx *= inv;
            fz *= inv;
            if (hasActiveAxis && (fx * activeFwdX + fz * activeFwdZ) < 0.0f) {
                // Keep axis hemisphere continuous: axisAngle(-fwd, -theta) == axisAngle(+fwd, +theta)
                fx = -fx;
                fz = -fz;
                targetRoll = -targetRoll;
            }
            activeFwdX = fx;
            activeFwdZ = fz;
            hasActiveAxis = true;
        }
        return targetRoll;
    }

    private static Quaternionf applyDesiredWorldRoll(Quaternionf qLevel, float rollRad, float pitchProj) {
        if (Math.abs(rollRad) <= EPSILON_RAD || !hasActiveAxis) {
            return new Quaternionf(qLevel);
        }
        Quaternionf qWorldRoll = new Quaternionf().fromAxisAngleRad(activeFwdX, 0.0f, activeFwdZ, rollRad);
        // Project desired world roll into camera-local Euler (yaw, pitch, roll) so sideways looking attenuates pitch
        Quaternionf qDelta = new Quaternionf(qLevel).conjugate().mul(qWorldRoll).mul(qLevel);
        Vector3f deltaEuler = qDelta.getEulerAnglesYXZ(new Vector3f());
        Quaternionf qDeltaScaled = new Quaternionf().rotationYXZ(
                deltaEuler.y,
                pitchProj * deltaEuler.x,
                deltaEuler.z
        );
        return new Quaternionf(qLevel).mul(qDeltaScaled);
    }

    private static void writeAngles(ViewportEvent.ComputeCameraAngles event, Quaternionf qCamLocal) {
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

    private static Quaternionf toQuatF(Quaterniond q) {
        return new Quaternionf((float) q.x, (float) q.y, (float) q.z, (float) q.w);
    }
}
