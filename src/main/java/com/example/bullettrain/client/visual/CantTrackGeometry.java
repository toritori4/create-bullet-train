package com.example.bullettrain.client.visual;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.ClientTrackCantCache;
import com.example.bullettrain.track.TrackEdgeKey;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import com.simibubi.create.content.trains.track.TrackRenderer;
import com.simibubi.create.content.trains.track.TrackShape;
import dev.engine_room.flywheel.lib.transform.TransformStack;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Shared client-side canted track geometry builder (Spec v1.2 §4.2, Phase 1 Stage 1B §4.1).
 *
 * <p>Computes inner-rail pivot vertical lift ({@code deltaY = (G / 2) * sin(|theta|)}), segment roll
 * around local longitudinal axis, and wedge foundation skirt transforms filling the outer-rail gap
 * down to the trackbed — shared by {@link HighSpeedTrackVisual}, {@link HighSpeedTrackRenderer}, and
 * {@link CantPreviewEffect}.
 */
public final class CantTrackGeometry {

    public record SegmentPose(
            PoseStack.Pose tiePose,
            PoseStack.Pose leftRailPose,
            PoseStack.Pose rightRailPose,
            @Nullable PoseStack.Pose skirtPose,
            BlockPos lightPos,
            double cantRad
    ) {
    }

    private CantTrackGeometry() {
    }

    /**
     * Builds canted segment transforms relative to {@code bc.bePositions.getFirst()} (same origin convention
     * as Create's {@link BezierConnection.SegmentAngles}).
     */
    public static List<SegmentPose> buildCantedSegments(
            ResourceKey<Level> dimension,
            BezierConnection bc,
            @Nullable CantEdgeConfig overrideConfig
    ) {
        TrackEdgeKey key = TrackEdgeKey.fromBezier(dimension, bc);
        boolean isCanon = TrackEdgeKey.isBezierCanonicalDirection(dimension, bc);
        CantEdgeConfig cfg = overrideConfig != null ? overrideConfig : ClientTrackCantCache.get(key);

        int segCount = Math.max(1, bc.getSegmentCount());
        double edgeLen = Math.max(1.0e-3, bc.getLength());
        BlockPos originBlock = bc.bePositions.getFirst();

        List<SegmentPose> out = new ArrayList<>(segCount);
        Vec3 prevCenter = null;
        Vec3 prevLeft = null;
        Vec3 prevRight = null;
        double prevTheta = 0.0;

        for (BezierConnection.Segment seg : bc) {
            int idx = seg.index;
            double frac = Mth.clamp((double) idx / segCount, 0.0, 1.0);
            double s = frac * edgeLen;
            double theta = cfg != null ? cfg.evaluateDirectedCantRad(isCanon, s) : 0.0;

            // BezierConnection.iterator() ALREADY yields seg.position relative to bePositions.getFirst() (+0.1875 Y)
            Vec3 relCenter = seg.position;
            Vec3 upNormal = seg.faceNormal != null && seg.faceNormal.lengthSqr() > 1.0e-6
                    ? seg.faceNormal.normalize()
                    : new Vec3(0.0, 1.0, 0.0);
            // Create's seg.normal points laterally toward the LEFT rail (so diff x seg.normal = +upNormal)
            Vec3 latNormal = seg.normal != null && seg.normal.lengthSqr() > 1.0e-6
                    ? seg.normal.normalize()
                    : new Vec3(1.0, 0.0, 0.0);

            // Inner-rail pivot lift: deltaY = (G / 2) * sin(|theta|)
            double lift = CantMath.innerRailLiftBlocks(theta);
            Vec3 liftedCenter = relCenter.add(upNormal.scale(lift));

            // Positive cant (+theta = banking RIGHT) lifts LEFT rail (+latNormal) and lowers RIGHT rail (-latNormal)
            double cosT = Math.cos(theta);
            double sinT = Math.sin(theta);
            Vec3 bankedNormal = latNormal.scale(cosT).add(upNormal.scale(sinT)).normalize();

            Vec3 currLeft = liftedCenter.add(bankedNormal.scale(CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS));
            Vec3 currRight = liftedCenter.subtract(bankedNormal.scale(CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS));

            if (prevCenter == null) {
                prevCenter = liftedCenter;
                prevLeft = currLeft;
                prevRight = currRight;
                prevTheta = theta;
                continue;
            }

            Vec3 diffCenter = liftedCenter.subtract(prevCenter);
            // TrackRenderer.getModelAngles(lateralNormal, diff) directly derives (pitch, yaw, roll) from bankedNormal
            Vec3 anglesCenter = TrackRenderer.getModelAngles(bankedNormal, diffCenter);
            double midTheta = 0.5 * (prevTheta + theta);
            boolean isEnd = (idx == 1 || idx == segCount);
            float scaleZ = isEnd ? 2.2f : 2.1f;

            // Tie transform (matches Create BezierConnection.SegmentAngles exactly)
            PoseStack tieStack = new PoseStack();
            TransformStack.of(tieStack)
                    .translate(prevCenter)
                    .rotateY((float) anglesCenter.y)
                    .rotateX((float) anglesCenter.x)
                    .rotateZ((float) anglesCenter.z)
                    .translate(-0.5f, -0.12890625f, 0.0f);
            PoseStack.Pose tiePose = tieStack.last();

            // Left rail transform (matches Create BezierConnection.SegmentAngles exactly)
            Vec3 diffLeft = currLeft.subtract(prevLeft);
            Vec3 anglesLeft = TrackRenderer.getModelAngles(bankedNormal, diffLeft);
            PoseStack leftStack = new PoseStack();
            TransformStack.of(leftStack)
                    .translate(prevLeft)
                    .rotateY((float) anglesLeft.y)
                    .rotateX((float) anglesLeft.x)
                    .rotateZ((float) anglesLeft.z)
                    .translate(0.0f, -0.12890625f, -0.03125f)
                    .scale(1.0f, 1.0f, (float) diffLeft.length() * scaleZ);
            PoseStack.Pose leftPose = leftStack.last();

            // Right rail transform (matches Create BezierConnection.SegmentAngles exactly)
            Vec3 diffRight = currRight.subtract(prevRight);
            Vec3 anglesRight = TrackRenderer.getModelAngles(bankedNormal, diffRight);
            PoseStack rightStack = new PoseStack();
            TransformStack.of(rightStack)
                    .translate(prevRight)
                    .rotateY((float) anglesRight.y)
                    .rotateX((float) anglesRight.x)
                    .rotateZ((float) anglesRight.z)
                    .translate(0.0f, -0.12890625f, -0.03125f)
                    .scale(1.0f, 1.0f, (float) diffRight.length() * scaleZ);
            PoseStack.Pose rightPose = rightStack.last();

            // Flush canted foundation skirt extending downward from underside of canted sleepers to trackbed
            PoseStack.Pose skirtPose = null;
            double absTheta = Math.abs(midTheta);
            if (absTheta > 0.005) {
                double outerLiftH = CantMath.outerRailElevationBlocks(midTheta);
                float segLen = (float) Math.max(0.45, diffCenter.length() * 1.15);
                float skirtHeight = (float) Math.max(0.14, outerLiftH + 0.14);
                PoseStack skirtStack = new PoseStack();
                TransformStack.of(skirtStack)
                        .translate(prevCenter)
                        .rotateY((float) anglesCenter.y)
                        .rotateX((float) anglesCenter.x)
                        .rotateZ((float) anglesCenter.z)
                        .translate(0.0f, -0.135f, 0.0f)
                        .scale(2.15f, skirtHeight, segLen)
                        .translate(-0.5f, -1.0f, 0.0f);
                skirtPose = skirtStack.last();
            }

            BlockPos lightPos = originBlock.offset(BlockPos.containing(relCenter));
            out.add(new SegmentPose(tiePose, leftPose, rightPose, skirtPose, lightPos, midTheta));

            prevCenter = liftedCenter;
            prevLeft = currLeft;
            prevRight = currRight;
            prevTheta = theta;
        }
        return out;
    }

    /**
     * Computes a canted on-track overlay transform for a specific {@code BezierConnection} segment, using
     * the exact same inner-rail lift and banked-normal math as {@link #buildCantedSegments}.
     *
     * <p>Returns {@code null} when the curve has no active cant (so callers can fall back cleanly to
     * Create's native {@code ITrackBlock#prepareTrackOverlay}).
     *
     * <p>Sign invariant: {@code bankedNormal} is computed identically to {@link HighSpeedTrackVisual} for both
     * left and right curves, and the 180-degree flip for {@link Direction.AxisDirection#NEGATIVE} is applied
     * <em>around the banked surface normal</em> (+Y in the canted tie frame), so the plate remains strictly
     * coplanar with the banked sleepers for all (curve-hand x travel-direction) combinations.
     */
    @Nullable
    public static CantedOverlayPose computeCantedCurveOverlayPose(
            ResourceKey<Level> dimension,
            BezierConnection bc,
            int targetSegmentIndex,
            Direction.AxisDirection targetDirection
    ) {
        if (dimension == null || bc == null) {
            return null;
        }
        TrackEdgeKey key = TrackEdgeKey.fromBezier(dimension, bc);
        CantEdgeConfig cfg = ClientTrackCantCache.get(key);
        if (cfg == null) {
            return null;
        }
        boolean isCanon = TrackEdgeKey.isBezierCanonicalDirection(dimension, bc);
        int segCount = Math.max(1, bc.getSegmentCount());
        double edgeLen = Math.max(1.0e-3, bc.getLength());
        int desiredIdx = Mth.clamp(targetSegmentIndex + 1, 1, segCount);

        double desiredFrac = Mth.clamp((double) desiredIdx / segCount, 0.0, 1.0);
        double desiredTheta = cfg.evaluateDirectedCantRad(isCanon, desiredFrac * edgeLen);
        if (Math.abs(desiredTheta) <= 1.0e-4) {
            return null;
        }

        Vec3 prevLifted = null;
        for (BezierConnection.Segment seg : bc) {
            int idx = seg.index;
            double frac = Mth.clamp((double) idx / segCount, 0.0, 1.0);
            double theta = cfg.evaluateDirectedCantRad(isCanon, frac * edgeLen);
            Vec3 upNormal = seg.faceNormal != null && seg.faceNormal.lengthSqr() > 1.0e-6
                    ? seg.faceNormal.normalize()
                    : new Vec3(0.0, 1.0, 0.0);
            Vec3 latNormal = seg.normal != null && seg.normal.lengthSqr() > 1.0e-6
                    ? seg.normal.normalize()
                    : new Vec3(1.0, 0.0, 0.0);
            double lift = CantMath.innerRailLiftBlocks(theta);
            Vec3 liftedCenter = seg.position.add(upNormal.scale(lift));

            if (idx == desiredIdx && prevLifted != null) {
                Vec3 diff = liftedCenter.subtract(prevLifted);
                if (diff.lengthSqr() < 1.0e-9) {
                    return null;
                }
                Vec3 bankedNormal = latNormal.scale(Math.cos(theta)).add(upNormal.scale(Math.sin(theta))).normalize();
                Vec3 angles = TrackRenderer.getModelAngles(bankedNormal, diff);

                PoseStack stack = new PoseStack();
                var msr = TransformStack.of(stack);
                msr.translate(liftedCenter)
                        .rotateY((float) angles.y)
                        .rotateX((float) angles.x)
                        .rotateZ((float) angles.z);
                if (targetDirection == Direction.AxisDirection.NEGATIVE) {
                    msr.rotateY((float) Math.PI);
                }
                // Tie top sits at liftedCenter.y (~ -0.004); shifting plate y=[1..3]px by -0.125 places bottom at -1px and top at +1px above tie (zero z-fighting)
                msr.translate(-0.5f, -0.125f, -0.5f);

                BlockPos lightPos = bc.bePositions.getFirst().offset(BlockPos.containing(seg.position));
                return new CantedOverlayPose(stack.last(), lightPos);
            }
            prevLifted = liftedCenter;
        }
        return null;
    }

    public record CantedOverlayPose(PoseStack.Pose pose, BlockPos lightPos) {
    }

    /**
     * Resolves the boundary cant angle (rad) at a junction {@link TrackBlockEntity} from its connected curves
     * in {@link ClientTrackCantCache}, oriented deterministically along the block's primary track axis
     * matching {@link #junctionAxisYawRad(BlockState)}.
     */
    public static double resolveJunctionBoundaryCantRad(Level level, TrackBlockEntity be) {
        if (level == null || be == null) {
            return 0.0;
        }
        float axisYaw = junctionAxisYawRad(be.getBlockState());
        // Primary forward vector (+Z rotated by axisYaw around +Y)
        double pax = Math.sin(axisYaw);
        double paz = Math.cos(axisYaw);

        double bestMag = 0.0;
        double bestSigned = 0.0;
        for (BezierConnection bc : be.getConnections().values()) {
            if (bc == null) {
                continue;
            }
            TrackEdgeKey key = TrackEdgeKey.fromBezier(level.dimension(), bc);
            CantEdgeConfig cfg = ClientTrackCantCache.get(key);
            if (cfg == null) {
                continue;
            }
            boolean isCanon = TrackEdgeKey.isBezierCanonicalDirection(level.dimension(), bc);
            // bc.bePositions.getFirst() is always this block entity's own position -> s = 0 along bc
            double boundaryTheta = cfg.evaluateDirectedCantRad(isCanon, 0.0);
            Vec3 departAxis = bc.axes.getFirst();
            if (departAxis != null && (departAxis.x * pax + departAxis.z * paz) < 0.0) {
                boundaryTheta = -boundaryTheta;
            }
            if (Math.abs(boundaryTheta) > bestMag) {
                bestMag = Math.abs(boundaryTheta);
                bestSigned = boundaryTheta;
            }
        }
        return bestSigned;
    }

    /**
     * Returns the yaw angle (radians) aligning a track block's primary axis to local +Z for junction cant rotation.
     */
    public static float junctionAxisYawRad(BlockState state) {
        if (!state.hasProperty(TrackBlock.SHAPE)) {
            return 0.0f;
        }
        TrackShape shape = state.getValue(TrackBlock.SHAPE);
        return switch (shape) {
            case XO -> (float) (Math.PI * 0.5);
            case ZO -> 0.0f;
            case PD -> (float) (Math.PI * 0.25);
            case ND -> (float) (-Math.PI * 0.25);
            default -> 0.0f;
        };
    }
}
