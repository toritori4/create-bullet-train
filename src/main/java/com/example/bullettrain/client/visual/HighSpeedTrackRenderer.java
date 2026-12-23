package com.example.bullettrain.client.visual;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.track.HighSpeedTrackBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import java.util.List;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fallback {@link SafeBlockEntityRenderer} for {@link HighSpeedTrackBlockEntity} used ONLY when Flywheel
 * visualization is disabled on the client ({@code !VisualizationManager.supportsVisualization(level)}).
 */
public final class HighSpeedTrackRenderer extends SafeBlockEntityRenderer<HighSpeedTrackBlockEntity> {

    public HighSpeedTrackRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    protected void renderSafe(
            HighSpeedTrackBlockEntity be,
            float partialTicks,
            PoseStack ms,
            MultiBufferSource buffer,
            int light,
            int overlay
    ) {
        Level level = be.getLevel();
        if (level == null || VisualizationManager.supportsVisualization(level)) {
            return;
        }

        VertexConsumer vb = buffer.getBuffer(RenderType.cutoutMipped());
        BlockState state = be.getBlockState();
        BlockState renderModelState = state.hasProperty(TrackBlock.HAS_BE)
                ? state.setValue(TrackBlock.HAS_BE, false)
                : state;
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState skirtBlock = Blocks.SMOOTH_STONE.defaultBlockState();

        // 1. Junction block itself tilted at boundary cant
        double boundaryCant = CantTrackGeometry.resolveJunctionBoundaryCantRad(level, be);
        double boundaryLift = CantMath.innerRailLiftBlocks(boundaryCant);
        float axisYaw = CantTrackGeometry.junctionAxisYawRad(state);
        ms.pushPose();
        ms.translate(0.0, boundaryLift, 0.0);
        CachedBuffers.block(renderModelState)
                .translate(0.5f, 0.125f, 0.5f)
                .rotateY(axisYaw)
                .rotateZ((float) boundaryCant)
                .rotateY(-axisYaw)
                .translate(-0.5f, -0.125f, -0.5f)
                .light(light)
                .renderInto(ms, vb);
        ms.popPose();

        // B-26: Mirror HighSpeedTrackVisual junction foundation skirt when Flywheel is OFF
        if (Math.abs(boundaryCant) > 0.005) {
            float skirtH = (float) Math.max(0.14, CantMath.outerRailElevationBlocks(boundaryCant) + 0.14);
            ms.pushPose();
            ms.translate(0.0, boundaryLift, 0.0);
            CachedBuffers.block(skirtBlock)
                    .translate(0.5f, 0.05f, 0.5f)
                    .rotateY(axisYaw)
                    .rotateZ((float) boundaryCant)
                    .scale(2.15f, skirtH, 1.35f)
                    .translate(-0.5f, -1.0f, -0.5f)
                    .light(light)
                    .renderInto(ms, vb);
            ms.popPose();
        }

        // 2. Primary canted curves
        for (BezierConnection bc : be.getConnections().values()) {
            if (bc == null || !bc.isPrimary()) {
                continue;
            }
            List<CantTrackGeometry.SegmentPose> segments = CantTrackGeometry.buildCantedSegments(level.dimension(), bc, null);
            TrackMaterial.TrackModelHolder holder = bc.getMaterial().getModelHolder();
            if (holder == null || holder.tie().get() == null) {
                continue;
            }
            for (CantTrackGeometry.SegmentPose seg : segments) {
                int segLight = LevelRenderer.getLightColor(level, seg.lightPos());

                ms.pushPose();
                ms.mulPose(seg.tiePose().pose());
                CachedBuffers.partial(holder.tie(), air).light(segLight).renderInto(ms, vb);
                ms.popPose();

                ms.pushPose();
                ms.mulPose(seg.leftRailPose().pose());
                CachedBuffers.partial(holder.leftSegment(), air).light(segLight).renderInto(ms, vb);
                ms.popPose();

                ms.pushPose();
                ms.mulPose(seg.rightRailPose().pose());
                CachedBuffers.partial(holder.rightSegment(), air).light(segLight).renderInto(ms, vb);
                ms.popPose();

                if (seg.skirtPose() != null) {
                    ms.pushPose();
                    ms.mulPose(seg.skirtPose().pose());
                    CachedBuffers.block(skirtBlock).light(segLight).renderInto(ms, vb);
                    ms.popPose();
                }
            }
        }
    }

    @Override
    public boolean shouldRenderOffScreen(HighSpeedTrackBlockEntity be) {
        return true;
    }

    @Override
    public int getViewDistance() {
        return 192;
    }
}
