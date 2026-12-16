package com.example.bullettrain.mixin;

import com.example.bullettrain.client.visual.ClientVisualRollTracker;
import com.example.bullettrain.network.ClientCarriageVisualCache;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.UUID;
import org.joml.Quaterniond;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Single approved client-only Mixin (Phase 1 Stage 1B, Probe Report §3.2):
 * injects visual cant + tilting roll and inner-rail pivot lift into {@link ClientSubLevel#renderPose(float)}
 * strictly on the recompute return path ({@code ordinal = 1}, never on the cache-hit early return {@code ordinal = 0}).
 *
 * <p>NEVER touches {@code ServerSubLevel}, {@code logicalPose()}, Rapier3D physics, or horizontal pantograph
 * sweep coordinates.
 */
@Mixin(value = ClientSubLevel.class, remap = false)
public abstract class ClientSubLevelVisualRollMixin {

    @Shadow
    @Final
    private Pose3d renderPose;

    @Inject(
            method = "renderPose(F)Ldev/ryanhcode/sable/companion/math/Pose3dc;",
            at = @At(value = "RETURN", ordinal = 1),
            remap = false
    )
    private void bulletTrain$applyVisualCantAndTiltRoll(float partialTick, CallbackInfoReturnable<Pose3dc> cir) {
        ClientSubLevel self = (ClientSubLevel) (Object) this;
        UUID subId = self.getUniqueId();
        ClientCarriageVisualCache.CarriageVisualState state = ClientCarriageVisualCache.get(subId);
        if (state == null) {
            return;
        }

        float cantRad = state.interpolatedCantRad(partialTick);
        float tiltRad = state.interpolatedTiltRad(partialTick);
        float totalRollRad = state.interpolatedTotalRollRad(partialTick);
        float liftY = state.interpolatedInnerRailLift(partialTick);

        Quaterniond baseOrientation = new Quaterniond(this.renderPose.orientation());
        Quaterniond rollQuat = new Quaterniond();

        if (Math.abs(totalRollRad) > 1.0e-5f) {
            // World-space roll around the carriage's unit horizontal rail tangent: works identically
            // regardless of which local axis (X or Z) the carriage was built along inside the sublevel.
            rollQuat.fromAxisAngleRad(state.worldFwdX, 0.0, state.worldFwdZ, totalRollRad);
        }

        if (state.physicalRollApplied) {
            // Stage 3C Double-Roll Guard: when experimental_physical_roll is active, Sable's synced
            // ServerSubLevel logicalPose ALREADY includes the physical roll and inner-rail lift.
            // Do NOT add visual roll a second time (prevents 2x theta); recover baseOrientation for
            // BogeyPantographVisual so the pantograph collector pan stays strictly horizontal!
            if (Math.abs(totalRollRad) > 1.0e-5f) {
                baseOrientation = new Quaterniond(rollQuat).conjugate().mul(this.renderPose.orientation());
            }
        } else {
            if (Math.abs(totalRollRad) > 1.0e-5f) {
                rollQuat.mul(this.renderPose.orientation(), this.renderPose.orientation());
            }
            if (Math.abs(liftY) > 1.0e-5f) {
                this.renderPose.position().y += liftY;
            }
        }

        ClientVisualRollTracker.record(
                subId,
                baseOrientation,
                rollQuat,
                totalRollRad,
                cantRad,
                tiltRad,
                liftY,
                state.worldFwdX,
                state.worldFwdZ
        );
    }
}
