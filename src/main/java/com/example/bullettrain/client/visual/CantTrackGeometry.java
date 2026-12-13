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
        Vec3 originVec = Vec3.atLowerCornerOf(originBlock);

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

            Vec3 relCenter = seg.position.subtract(originVec);
            Vec3 upNormal = seg.faceNormal != null && seg.faceNormal.lengthSqr() > 1.0e-6
                    ? seg.faceNormal.normalize()
                    : new Vec3(0.0, 1.0, 0.0);
            Vec3 latNormal = seg.normal != null && seg.normal.lengthSqr() > 1.0e-6
                    ? seg.normal.normalize()
                    : new Vec3(1.0, 0.0, 0.0);

            // Inner-rail pivot lift: deltaY = (G / 2) * sin(|theta|)
            double lift = CantMath.innerRailLiftBlocks(theta);
            Vec3 liftedCenter = relCenter.add(upNormal.scale(lift));

            // Tilted lateral vector along the banked tie plane
            double cosT = Math.cos(theta);
            double sinT = Math.sin(theta);
            // Note: in Create Segment, seg.normal points laterally; ensure sign matches right-hand roll around tangent
            Vec3 tangent = seg.derivative != null && seg.derivative.lengthSqr() > 1.0e-8
                    ? seg.derivative.normalize()
                    : new Vec3(1.0, 0.0, 0.0);
            Vec3 rightVec = tangent.cross(upNormal);
            if (rightVec.lengthSqr() > 1.0e-8) {
                rightVec = rightVec.normalize();
            } else {
                rightVec = latNormal;
            }
            // Right-hand roll by +theta around +tangent lifts LEFT rail (-rightVec) and lowers RIGHT rail (+rightVec)
            Vec3 bankedLeftOffset = rightVec.scale(-CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS * cosT)
                    .add(upNormal.scale(CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS * sinT));
            Vec3 bankedRightOffset = rightVec.scale(CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS * cosT)
                    .add(upNormal.scale(-CantMath.CREATE_TRACK_HALF_GAUGE_BLOCKS * sinT));

            Vec3 currLeft = liftedCenter.add(bankedLeftOffset);
            Vec3 currRight = liftedCenter.add(bankedRightOffset);

            if (prevCenter == null) {
                prevCenter = liftedCenter;
                prevLeft = currLeft;
                prevRight = currRight;
                prevTheta = theta;
                continue;
            }

            Vec3 diffCenter = liftedCenter.subtract(prevCenter);
            Vec3 anglesCenter = TrackRenderer.getModelAngles(upNormal, diffCenter);
            double midTheta = 0.5 * (prevTheta + theta);
            float rollZ = (float) midTheta;
            boolean isEnd = (idx == 1 || idx == segCount);
            float scaleZ = isEnd ? 2.2f : 2.1f;

            // Tie transform
            PoseStack tieStack = new PoseStack();
            TransformStack.of(tieStack)
                    .translate(prevCenter)
                    .rotateY((float) anglesCenter.y)
                    .rotateX((float) anglesCenter.x)
                    .rotateZ((float) anglesCenter.z + rollZ)
                    .translate(-0.5f, -0.12890625f, 0.0f);
            PoseStack.Pose tiePose = tieStack.last();

            // Left rail transform
            Vec3 diffLeft = currLeft.subtract(prevLeft);
            Vec3 anglesLeft = TrackRenderer.getModelAngles(upNormal, diffLeft);
            PoseStack leftStack = new PoseStack();
            TransformStack.of(leftStack)
                    .translate(prevLeft)
                    .rotateY((float) anglesLeft.y)
                    .rotateX((float) anglesLeft.x)
                    .rotateZ((float) anglesLeft.z + rollZ)
                    .translate(0.0f, -0.12890625f, 0.0f)
                    .scale(1.0f, 1.0f, (float) Math.max(0.25, diffLeft.length()) * scaleZ * 0.5f);
            PoseStack.Pose leftPose = leftStack.last();

            // Right rail transform
            Vec3 diffRight = currRight.subtract(prevRight);
            Vec3 anglesRight = TrackRenderer.getModelAngles(upNormal, diffRight);
            PoseStack rightStack = new PoseStack();
            TransformStack.of(rightStack)
                    .translate(prevRight)
                    .rotateY((float) anglesRight.y)
                    .rotateX((float) anglesRight.x)
                    .rotateZ((float) anglesRight.z + rollZ)
                    .translate(0.0f, -0.12890625f, 0.0f)
                    .scale(1.0f, 1.0f, (float) Math.max(0.25, diffRight.length()) * scaleZ * 0.5f);
            PoseStack.Pose rightPose = rightStack.last();

            // Wedge foundation skirt closing the outer-rail underside gap down to trackbed (y=0)
            PoseStack.Pose skirtPose = null;
            double absTheta = Math.abs(midTheta);
            if (absTheta > 0.005) {
                double outerLiftH = CantMath.outerRailElevationBlocks(midTheta);
                float segLen = (float) Math.max(0.45, diffCenter.length() * 1.15);
                // Shift skirt laterally toward the lifted outer rail (+X in local frame when midTheta > 0, -X when < 0)
                float lateralOffset = (float) (midTheta > 0.0 ? 0.45 : -0.45);
                float skirtHeight = (float) Math.max(0.12, outerLiftH + 0.08);
                PoseStack skirtStack = new PoseStack();
                TransformStack.of(skirtStack)
                        .translate(prevCenter.x, prevCenter.y - lift, prevCenter.z)
                        .rotateY((float) anglesCenter.y)
                        .rotateX((float) anglesCenter.x)
                        .translate(lateralOffset - 0.5f, 0.0f, 0.0f)
                        .scale(1.10f, skirtHeight, segLen);
                skirtPose = skirtStack.last();
            }

            BlockPos lightPos = BlockPos.containing(seg.position);
            out.add(new SegmentPose(tiePose, leftPose, rightPose, skirtPose, lightPos, midTheta));

            prevCenter = liftedCenter;
            prevLeft = currLeft;
            prevRight = currRight;
            prevTheta = theta;
        }
        return out;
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
