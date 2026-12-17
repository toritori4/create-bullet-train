package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fallback {@link SafeBlockEntityRenderer} for {@link PantographBlockEntity} / {@link BogeyPantographBlockEntity}
 * when Flywheel visualization is disabled, rendering the same custom single-arm {@link ModPartialModels}.
 */
public final class BogeyPantographRenderer<T extends PantographBlockEntity> extends SafeBlockEntityRenderer<T> {

    public BogeyPantographRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    protected void renderSafe(
            T be,
            float partialTicks,
            PoseStack ms,
            MultiBufferSource buffer,
            int light,
            int overlay
    ) {
        if (be.getLevel() == null || VisualizationManager.supportsVisualization(be.getLevel())) {
            return;
        }
        BlockState state = be.getBlockState();
        Direction facing = state.hasProperty(HorizontalDirectionalBlock.FACING)
                ? state.getValue(HorizontalDirectionalBlock.FACING)
                : Direction.NORTH;
        float yawRad = (float) Math.toRadians(-facing.toYRot());
        boolean isBogey = be instanceof BogeyPantographBlockEntity;

        var vb = buffer.getBuffer(RenderType.cutoutMipped());
        CachedBuffers.partial(isBogey ? ModPartialModels.BOGEY_PANTOGRAPH_BASE : ModPartialModels.PANTOGRAPH_BASE, state)
                .center().rotateY(yawRad).uncenter().light(light).renderInto(ms, vb);
        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_LOWER_ARM, state)
                .center().rotateY(yawRad).translate(0.0f, 0.20f, 0.02f).rotateX(-0.58f).uncenter().light(light).renderInto(ms, vb);
        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_UPPER_ARM, state)
                .center().rotateY(yawRad).translate(0.0f, 0.76f, -0.08f).rotateX(0.42f).uncenter().light(light).renderInto(ms, vb);
        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_COLLECTOR, state)
                .center().rotateY(yawRad).translate(0.0f, 1.05f, 0.02f).uncenter().light(light).renderInto(ms, vb);
    }
}
