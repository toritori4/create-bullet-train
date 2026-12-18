package com.example.bullettrain.mixin;

import com.example.bullettrain.client.visual.ClientVisualRollTracker;
import com.example.bullettrain.network.ClientCarriageVisualCache;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.UUID;
import org.joml.Quaterniond;
import org.joml.Vector3d;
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
 * <p>Pivots the roll strictly around the bogey wheel-tread rail-head centerline
 * ({@code bogeyY - 0.8125 = trackY + 0.1875}) rather than Sable's elevated center-of-mass {@code rotationPoint()},
 * eliminating outward wheel slip and vertical wheel float on canted/tilting curves.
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

        Vector3d pivotLocal = ClientVisualRollTracker.resolveRailHeadPivotLocal(self, this.renderPose);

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
                // Pivot roll strictly around the bogey wheel-tread rail-head centerline rather than Sable's
                // elevated center-of-mass rotationPoint:
                //   pos' = pos + (r_pivot - rollQuat * r_pivot) + (0, liftY, 0)
                // Guarantees 0.000 b lateral slip and 0.000 b spurious vertical drift at the rail head!
                Vector3d basePos = new Vector3d(this.renderPose.position());
                Vector3d pivotWorldBefore = this.renderPose.transformPosition(new Vector3d(pivotLocal));
                Vector3d rPivot = pivotWorldBefore.sub(basePos);
                Vector3d rPivotRotated = rollQuat.transform(new Vector3d(rPivot));

                rollQuat.mul(this.renderPose.orientation(), this.renderPose.orientation());
                this.renderPose.position().add(
                        rPivot.x - rPivotRotated.x,
                        (rPivot.y - rPivotRotated.y) + liftY,
                        rPivot.z - rPivotRotated.z
                );
            } else if (Math.abs(liftY) > 1.0e-5f) {
                this.renderPose.position().y += liftY;
            }
        }

        ClientVisualRollTracker.record(
                subId,
                baseOrientation,
                rollQuat,
                pivotLocal,
                totalRollRad,
                cantRad,
                tiltRad,
                liftY,
                state.worldFwdX,
                state.worldFwdZ
        );
    }
}
