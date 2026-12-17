package com.example.bullettrain.client.visual;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.track.HighSpeedTrackBlockEntity;
import com.example.bullettrain.track.TransponderBlockEntity;
import com.example.bullettrain.track.TransponderEdgePoint;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.BezierTrackPointLocation;
import com.simibubi.create.content.trains.track.ITrackBlock;
import com.simibubi.create.content.trains.track.TrackTargetingBehaviour;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import dev.engine_room.flywheel.lib.transform.TransformStack;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only {@link SafeBlockEntityRenderer} for {@link TransponderBlockEntity}.
 *
 * <p>Renders a persistent Stage 3D-1 directional ({@code SINGLE}) or bidirectional ({@code DUAL}) plate
 * directly on the targeted track spot (straight, diagonal, slope, Bezier curve, or canted High-Speed Track),
 * mirroring Create's {@code StationRenderer} and {@code SignalRenderer} without writing any {@code BlockState}.
 */
public final class TransponderRenderer extends SafeBlockEntityRenderer<TransponderBlockEntity> {

    public TransponderRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    protected void renderSafe(
            TransponderBlockEntity be,
            float partialTicks,
            PoseStack ms,
            MultiBufferSource buffer,
            int light,
            int overlay
    ) {
        Level level = be.getLevel();
        if (level == null || be.edgePoint == null) {
            return;
        }
        TransponderEdgePoint.OverlayState overlayState = be.getOverlayState();
        if (overlayState == TransponderEdgePoint.OverlayState.SKIP) {
            return;
        }

        BlockPos pos = be.getBlockPos();
        TrackTargetingBehaviour<TransponderEdgePoint> target = be.edgePoint;
        BlockPos targetPos = target.getGlobalPosition();
        BlockState trackState = level.getBlockState(targetPos);
        if (!(trackState.getBlock() instanceof ITrackBlock track)) {
            return;
        }

        PartialModel plateModel = overlayState == TransponderEdgePoint.OverlayState.DUAL
                ? ModPartialModels.TRANSPONDER_OVERLAY_DUAL
                : ModPartialModels.TRANSPONDER_OVERLAY_SINGLE;
        if (plateModel.get() == null) {
            return;
        }

        Direction.AxisDirection targetDir = target.getTargetDirection();
        BezierTrackPointLocation targetBezier = target.getTargetBezier();

        ms.pushPose();
        TransformStack.of(ms).translate(targetPos.subtract(pos));

        int plateLight = LevelRenderer.getLightColor(level, targetPos);
        boolean usedCantedCurve = false;

        // 1. Canted High-Speed Track Bezier curve: align strictly with CantTrackGeometry banked sleeper plane
        if (targetBezier != null) {
            BlockEntity targetBe = level.getBlockEntity(targetPos);
            if (targetBe instanceof HighSpeedTrackBlockEntity hstBe) {
                BezierConnection bc = hstBe.getConnections().get(targetBezier.curveTarget());
                if (bc != null) {
                    CantTrackGeometry.CantedOverlayPose cantedPose = CantTrackGeometry.computeCantedCurveOverlayPose(
                            level.dimension(), bc, targetBezier.segment(), targetDir
                    );
                    if (cantedPose != null) {
                        ms.mulPose(cantedPose.pose().pose());
                        plateLight = LevelRenderer.getLightColor(level, cantedPose.lightPos());
                        usedCantedCurve = true;
                    }
                }
            }
        }

        if (!usedCantedCurve) {
            // 2. Canted High-Speed Track junction/straight boundary: apply identical rigid transform as HighSpeedTrackVisual
            if (targetBezier == null) {
                BlockEntity targetBe = level.getBlockEntity(targetPos);
                if (targetBe instanceof HighSpeedTrackBlockEntity hstBe) {
                    double boundaryCant = CantTrackGeometry.resolveJunctionBoundaryCantRad(level, hstBe);
                    if (Math.abs(boundaryCant) > 1.0e-4) {
                        double boundaryLift = CantMath.innerRailLiftBlocks(boundaryCant);
                        float axisYaw = CantTrackGeometry.junctionAxisYawRad(trackState);
                        ms.translate(0.0, boundaryLift, 0.0);
                        TransformStack.of(ms)
                                .translate(0.5f, 0.125f, 0.5f)
                                .rotateY(axisYaw)
                                .rotateZ((float) boundaryCant)
                                .rotateY(-axisYaw)
                                .translate(-0.5f, -0.125f, -0.5f);
                    }
                }
            }

            // 3. Standard Create track overlay alignment (handles straight, diagonal, slopes, and un-canted Bezier curves)
            TrackTargetingBehaviour.RenderedTrackOverlayType overlayType =
                    overlayState == TransponderEdgePoint.OverlayState.DUAL
                            ? TrackTargetingBehaviour.RenderedTrackOverlayType.DUAL_SIGNAL
                            : TrackTargetingBehaviour.RenderedTrackOverlayType.STATION;
            PartialModel fallback = track.prepareTrackOverlay(
                    TransformStack.of(ms), level, targetPos, trackState, targetBezier, targetDir, overlayType
            );
            if (fallback == null) {
                ms.popPose();
                return;
            }
        }

        CachedBuffers.partial(plateModel, trackState)
                .light(plateLight)
                .renderInto(ms, buffer.getBuffer(RenderType.cutoutMipped()));

        ms.popPose();
    }

    @Override
    public boolean shouldRenderOffScreen(TransponderBlockEntity be) {
        return true;
    }

    @Override
    public int getViewDistance() {
        return 192;
    }
}
