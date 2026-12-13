package com.example.bullettrain.client.visual;

import com.example.bullettrain.track.CantEdgeConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.foundation.render.SpecialModels;
import dev.engine_room.flywheel.api.visual.Effect;
import dev.engine_room.flywheel.api.visual.EffectVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.transform.TransformStack;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;

/**
 * Flywheel {@link Effect} rendering live tentative canted track geometry while {@code CantConfigScreen} is open
 * (Spec v1.2 §4.2, Phase 1 Probe Report §3.3).
 *
 * <p>Registered via {@code VisualizationHelper.queueAdd}, refreshed via {@code VisualizationHelper.queueUpdate}
 * on every slider scroll, and cleaned up via {@code VisualizationHelper.queueRemove} when the screen closes.
 */
public final class CantPreviewEffect implements Effect {
    private final Level level;
    private final List<BezierConnection> targetCurves;
    private volatile CantEdgeConfig previewConfig;

    public CantPreviewEffect(Level level, List<BezierConnection> targetCurves, CantEdgeConfig initialPreviewConfig) {
        this.level = level;
        this.targetCurves = List.copyOf(targetCurves);
        this.previewConfig = initialPreviewConfig;
    }

    public void setPreviewConfig(CantEdgeConfig nextConfig) {
        this.previewConfig = nextConfig;
    }

    @Override
    public LevelAccessor level() {
        return level;
    }

    @Override
    public EffectVisual<?> visualize(VisualizationContext ctx, float partialTick) {
        return new PreviewVisual(ctx);
    }

    private final class PreviewVisual implements EffectVisual<CantPreviewEffect> {
        private final VisualizationContext ctx;
        private final List<TransformedInstance> instances = new ArrayList<>();

        PreviewVisual(VisualizationContext ctx) {
            this.ctx = ctx;
            rebuild();
        }

        private void rebuild() {
            clearInstances();
            CantEdgeConfig cfg = previewConfig;
            if (cfg == null) {
                return;
            }
            for (BezierConnection bc : targetCurves) {
                if (bc == null) {
                    continue;
                }
                List<CantTrackGeometry.SegmentPose> segs = CantTrackGeometry.buildCantedSegments(
                        level.dimension(),
                        bc,
                        cfg
                );
                if (segs.isEmpty()) {
                    continue;
                }
                BlockPos visualOrigin = bc.bePositions.getFirst().subtract(ctx.renderOrigin());
                PoseStack baseStack = new PoseStack();
                TransformStack.of(baseStack).translate(visualOrigin);

                TrackMaterial.TrackModelHolder holder = bc.getMaterial().getModelHolder();
                if (holder == null || holder.tie().get() == null || holder.leftSegment().get() == null || holder.rightSegment().get() == null) {
                    continue;
                }
                var tieInst = ctx.instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.tie()));
                var leftInst = ctx.instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.leftSegment()));
                var rightInst = ctx.instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.rightSegment()));
                var skirtInst = ctx.instancerProvider().instancer(InstanceTypes.TRANSFORMED, HighSpeedTrackVisual.flatChunkBlock(Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState()));

                for (CantTrackGeometry.SegmentPose seg : segs) {
                    TransformedInstance tie = tieInst.createInstance();
                    tie.setTransform(baseStack).mul(seg.tiePose()).translate(0.0f, 0.03f, 0.0f).light(LightTexture.FULL_BRIGHT).setChanged();
                    instances.add(tie);

                    TransformedInstance left = leftInst.createInstance();
                    left.setTransform(baseStack).mul(seg.leftRailPose()).translate(0.0f, 0.03f, 0.0f).light(LightTexture.FULL_BRIGHT).setChanged();
                    instances.add(left);

                    TransformedInstance right = rightInst.createInstance();
                    right.setTransform(baseStack).mul(seg.rightRailPose()).translate(0.0f, 0.03f, 0.0f).light(LightTexture.FULL_BRIGHT).setChanged();
                    instances.add(right);

                    if (seg.skirtPose() != null) {
                        TransformedInstance skirt = skirtInst.createInstance();
                        skirt.setTransform(baseStack).mul(seg.skirtPose()).light(LightTexture.FULL_BRIGHT).setChanged();
                        instances.add(skirt);
                    }
                }
            }
        }

        @Override
        public void update(float partialTick) {
            rebuild();
        }

        @Override
        public void delete() {
            clearInstances();
        }

        private void clearInstances() {
            for (TransformedInstance inst : instances) {
                inst.delete();
            }
            instances.clear();
        }
    }
}
