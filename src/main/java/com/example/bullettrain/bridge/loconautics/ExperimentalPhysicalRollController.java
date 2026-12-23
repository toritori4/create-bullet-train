package com.example.bullettrain.bridge.loconautics;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.config.Phase3Config;
import com.lycoris.loconautics.foundation.math.VecMath;
import com.lycoris.loconautics.trainphysics.PoseTweak;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.drive.TrainRailAdvance;
import com.lycoris.loconautics.trainphysics.glue.CarriageRoll;
import com.lycoris.loconautics.trainphysics.glue.RailGlue;
import com.lycoris.loconautics.trainphysics.glue.RailSnap;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import dev.ryanhcode.sable.api.physics.constraint.GenericConstraintHandle;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Path A Experimental Sable Physical Roll Evaluator (Phase 3 Stage 3C §1.3 &amp; Probe Report §1).
 *
 * <p><b>Strict Guardrails:</b>
 * <ul>
 *   <li><b>Default OFF:</b> {@code Phase3Config.experimentalPhysicalRoll() == false} by default (visual-roll-only).</li>
 *   <li><b>Zero server-side Mixins:</b> uses strictly verified public Loconautics/Sable APIs:
 *       {@link SableTrain#poseTweak()}, {@link PoseTweak#apply}, {@link RailGlue#CONSTRAINTS},
 *       {@link GenericConstraintHandle#setFrame1}/{@code setFrame2}, and {@link TrainRailAdvance#peekStress(UUID)}.</li>
 *   <li><b>Physics-boundary-only writes:</b> targets are published read-only on {@code LevelTickEvent.Post};
 *       ALL mutations to {@code PoseTweak} and {@code RailGlue.CONSTRAINTS} execute exclusively inside
 *       {@code ForgeSablePrePhysicsTickEvent} ({@code EventPriority.LOW}), after {@code SableTrainDriver}
 *       and before {@code Rapier3D.step(dt)}.</li>
 *   <li><b>Zero NBT leak on disable/shutdown:</b> disabling the flag or stopping the server immediately
 *       calls {@code poseTweak.reset(); poseTweak.snap();} on every touched train so no stale roll is
 *       ever persisted to {@code SableTrainPersistence}.</li>
 * </ul>
 */
public final class ExperimentalPhysicalRollController {

    public record TargetRoll(
            double targetRollRad,
            double innerRailLiftBlocks,
            double worldFwdX,
            double worldFwdZ
    ) {
    }

    public record RollObservation(
            boolean physicalRollActive,
            double targetRollDeg,
            double actualPhysicalRollDeg,
            double rollErrorDeg,
            double rollDeltaStepDeg,
            double couplingStress,
            boolean glueFrameAligned
    ) {
        public static final RollObservation INACTIVE = new RollObservation(false, 0.0, 0.0, 0.0, 0.0, 0.0, false);
    }

    private final Map<UUID, TargetRoll> publishedTargets = new ConcurrentHashMap<>();
    private final Set<UUID> touchedSubLevels = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Double> prevActualRollDeg = new ConcurrentHashMap<>();
    private final Map<UUID, RollObservation> latestObservations = new ConcurrentHashMap<>();

    @Nullable
    private volatile Boolean runtimeOverride = null;

    public boolean isEnabled() {
        Boolean ov = runtimeOverride;
        return ov != null ? ov : Phase3Config.experimentalPhysicalRoll();
    }

    public void setRuntimeOverride(@Nullable Boolean enabled) {
        this.runtimeOverride = enabled;
        if (!isEnabled()) {
            resetAllTouched();
        }
    }

    @Nullable
    public Boolean getRuntimeOverride() {
        return runtimeOverride;
    }

    /**
     * Called on {@code LevelTickEvent.Post} to publish immutable per-carriage target cant+tilt roll.
     * NEVER mutates Sable/Loconautics physics state here.
     */
    public void publishTarget(UUID subLevelId, double targetRollRad, double innerRailLiftBlocks, double worldFwdX, double worldFwdZ) {
        if (subLevelId == null) {
            return;
        }
        publishedTargets.put(subLevelId, new TargetRoll(targetRollRad, innerRailLiftBlocks, worldFwdX, worldFwdZ));
    }

    public void clearTarget(UUID subLevelId) {
        if (subLevelId != null) {
            publishedTargets.remove(subLevelId);
        }
    }

    public void removeCar(UUID subLevelId) {
        if (subLevelId != null) {
            publishedTargets.remove(subLevelId);
            touchedSubLevels.remove(subLevelId);
            prevActualRollDeg.remove(subLevelId);
            latestObservations.remove(subLevelId);
        }
    }

    public RollObservation getObservation(UUID subLevelId) {
        return subLevelId != null ? latestObservations.getOrDefault(subLevelId, RollObservation.INACTIVE) : RollObservation.INACTIVE;
    }

    /**
     * Invoked exclusively from {@code TrainPhysicsBridge#onPrePhysicsTickLow} (inside
     * {@code ForgeSablePrePhysicsTickEvent} at {@code EventPriority.LOW}, after {@code SableTrainDriver}
     * and before {@code Rapier3D.step(dt)}).
     */
    public void onPhysicsBoundaryLow(ServerSubLevel sub, SableTrain train) {
        if (sub == null || sub.isRemoved() || train == null) {
            return;
        }
        UUID subId = sub.getUniqueId();
        double stress = TrainRailAdvance.peekStress(subId);
        if (!Double.isFinite(stress)) {
            stress = 0.0;
        }

        if (!isEnabled() || train.isDerailed() || train.isPhysics()) {
            if (touchedSubLevels.remove(subId)) {
                PoseTweak pt = train.poseTweak();
                pt.reset();
                pt.snap();
            }
            TargetRoll tgt = publishedTargets.get(subId);
            double tgtDeg = tgt != null ? Math.toDegrees(tgt.targetRollRad()) : 0.0;
            latestObservations.put(subId, new RollObservation(false, tgtDeg, 0.0, 0.0, 0.0, stress, false));
            prevActualRollDeg.remove(subId);
            return;
        }

        TargetRoll target = publishedTargets.get(subId);
        if (target == null) {
            if (touchedSubLevels.remove(subId)) {
                PoseTweak pt = train.poseTweak();
                pt.reset();
                pt.snap();
            }
            latestObservations.put(subId, new RollObservation(true, 0.0, 0.0, 0.0, 0.0, stress, false));
            return;
        }

        SableTrain.Car car = train.car();
        if (car == null || car.carriage() == null) {
            return;
        }
        RailCarriage carriage = car.carriage();
        Vector3d refFwd = carriage.referenceForward();
        if (refFwd == null || refFwd.lengthSquared() < 1.0e-9) {
            return;
        }

        double maxDeg = Phase3Config.experimentalPhysicalRollMaxDeg();
        double clampedDeg = Mth.clamp(Math.toDegrees(target.targetRollRad()), -maxDeg, maxDeg);
        double clampedLift = Mth.clamp(target.innerRailLiftBlocks(), -0.5, 1.5);

        // Compute sign alignment between worldFwd (our roll axis) and PoseTweak's local referenceForward
        Vector3d[] bogeyRef = TrainRailAdvance.bogeyReference(sub, car);
        Vector3d refPos;
        Vector3d tangent;
        Quaterniond rawOri;
        if (bogeyRef != null && bogeyRef.length >= 2 && bogeyRef[0] != null && bogeyRef[1] != null) {
            refPos = new Vector3d(bogeyRef[0]);
            tangent = new Vector3d(bogeyRef[1]);
            rawOri = carriage.orientationTo(tangent);
        } else {
            Vector3d center = carriage.center();
            if (center == null) {
                return;
            }
            refPos = new Vector3d(center);
            var fwdVec = carriage.forward();
            tangent = new Vector3d(fwdVec.x, fwdVec.y, fwdVec.z);
            if (tangent.lengthSquared() < 1.0e-9) {
                tangent.set(1.0, 0.0, 0.0);
            } else {
                tangent.normalize();
            }
            rawOri = carriage.orientation();
        }
        if (rawOri == null) {
            return;
        }

        // Align PoseTweak roll sign with world forward vector (worldFwdX, 0, worldFwdZ)
        Vector3d refFwdWorld = rawOri.transform(new Vector3d(refFwd).normalize());
        double dotSign = refFwdWorld.x * target.worldFwdX() + refFwdWorld.z * target.worldFwdZ();
        double poseTweakDeg = dotSign < 0.0 ? -clampedDeg : clampedDeg;

        // 1. Update public Loconautics PoseTweak (consumed by RailSnap#snapToRail + GhostWheelBodies + BogeyVisualUpdates)
        PoseTweak pt = train.poseTweak();
        pt.setLerpSpeed(1.0);
        pt.setRoll(poseTweakDeg);
        pt.setOffset(0.0, clampedLift, 0.0);
        pt.snap();
        touchedSubLevels.add(subId);

        // 2. Align Rapier3D RIGID RailGlue constraint frame2/frame1 BEFORE Rapier3D.step(dt) so pre-step constraint
        //    agrees 100% with post-step RailSnap#snapToRail (eliminates 60 Hz pre/post fighting!)
        boolean glueAligned = false;
        GenericConstraintHandle glue = RailGlue.CONSTRAINTS.get(subId);
        Vector3d anchorLocal = RailSnap.glueAnchorLocal(sub, car);
        if (glue != null && glue.isValid() && anchorLocal != null) {
            ServerSubLevel hostSub = TrainRailAdvance.leadingActiveSub(car);
            if (hostSub == null) { // Static world rail (all HSR corridors)
                Vector3d up = VecMath.perpendicularUp(tangent);
                Vector3d lateral = new Vector3d(tangent).cross(up).normalize();
                Quaterniond basisQ = RailGlue.basisQuaternion(tangent, up, lateral);

                // Match exact PoseTweak.apply(...) output so Rapier3D holds the exact same rolled pose
                Vector3d rotPt = sub.logicalPose().rotationPoint();
                Vector3d basePos = new Vector3d(refPos).sub(rawOri.transform(new Vector3d(anchorLocal).sub(rotPt)));
                PoseTweak.Applied applied = PoseTweak.apply(sub, basePos, rawOri, refFwd, pt);
                Quaterniond rolledOri = applied.orientation();

                Vector3d appliedWorldAnchor = new Vector3d(anchorLocal).sub(rotPt);
                rolledOri.transform(appliedWorldAnchor).add(applied.position());

                Quaterniond frame2Q = new Quaterniond(rolledOri).invert().mul(basisQ);
                glue.setFrame1(appliedWorldAnchor, basisQ);
                glue.setFrame2(new Vector3d(anchorLocal), frame2Q);
                glueAligned = true;
            }
        }

        // 3. Measure actual realized physical roll on ServerSubLevel#logicalPose()
        double actualTwistRad = CarriageRoll.twist(rawOri, sub.logicalPose().orientation(), refFwd);
        double actualRollDeg = Math.toDegrees(dotSign < 0.0 ? -actualTwistRad : actualTwistRad);
        double errDeg = Math.abs(actualRollDeg - clampedDeg);
        Double prevDeg = prevActualRollDeg.put(subId, actualRollDeg);
        double deltaStepDeg = prevDeg != null ? Math.abs(actualRollDeg - prevDeg) : 0.0;

        latestObservations.put(subId, new RollObservation(
                true,
                clampedDeg,
                actualRollDeg,
                errDeg,
                deltaStepDeg,
                stress,
                glueAligned
        ));
    }

    /**
     * Immediately resets {@code PoseTweak} to zero on every touched train (invoked when disabling the flag
     * or during {@code ServerStoppingEvent}) so no residual physical roll is ever persisted into world NBT.
     */
    public void resetAllTouched() {
        int resetCount = 0;
        for (SableTrain train : SableTrainRegistry.all()) {
            if (train == null || train.car() == null) {
                continue;
            }
            UUID subId = train.car().subLevelId();
            if (subId != null && (touchedSubLevels.remove(subId) || !train.poseTweak().isZero())) {
                PoseTweak pt = train.poseTweak();
                pt.reset();
                pt.snap();
                resetCount++;
            }
        }
        touchedSubLevels.clear();
        prevActualRollDeg.clear();
        latestObservations.clear();
        if (resetCount > 0) {
            CreateBulletTrain.LOGGER.info("[Phase3C] Reset PoseTweak on {} train(s) (zero residual NBT roll)", resetCount);
        }
    }

    public void clearAll() {
        resetAllTouched();
        publishedTargets.clear();
        runtimeOverride = null;
    }
}
