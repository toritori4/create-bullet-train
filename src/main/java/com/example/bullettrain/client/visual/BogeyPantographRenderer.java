package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.level.block.Blocks;

/**
 * Fallback {@link SafeBlockEntityRenderer} for {@link BogeyPantographBlockEntity} when Flywheel is disabled.
 */
public final class BogeyPantographRenderer extends SafeBlockEntityRenderer<BogeyPantographBlockEntity> {

    public BogeyPantographRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    protected void renderSafe(
            BogeyPantographBlockEntity be,
            float partialTicks,
            PoseStack ms,
            MultiBufferSource buffer,
            int light,
            int overlay
    ) {
        if (be.getLevel() == null || VisualizationManager.supportsVisualization(be.getLevel())) {
            return;
        }
        var vb = buffer.getBuffer(RenderType.cutoutMipped());
        CachedBuffers.block(Blocks.IRON_TRAPDOOR.defaultBlockState())
                .center()
                .scale(0.85f, 0.25f, 0.85f)
                .uncenter()
                .light(light)
                .renderInto(ms, vb);
        CachedBuffers.block(Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE.defaultBlockState())
                .translate(0.0f, 1.35f, 0.0f)
                .center()
                .scale(1.65f, 0.22f, 0.42f)
                .uncenter()
                .light(light)
                .renderInto(ms, vb);
    }
}
