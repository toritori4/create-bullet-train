package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.BulletTrainBogeyBlockEntity;
import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import com.lycoris.loconautics.client.BogeyShaftDraw;
import com.lycoris.loconautics.common.BogeyGroundDrop;
import com.lycoris.loconautics.trainphysics.state.SableTrainClientRegistry;
import com.lycoris.loconautics.trainphysics.visual.BogeyRenderFrame;
import com.lycoris.loconautics.trainphysics.visual.BogeyWheelAnimator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fallback {@link SafeBlockEntityRenderer} for {@link BulletTrainBogeyBlockEntity} when Flywheel visualization
 * is disabled, applying the exact same rail-head anti-tilt compensation as {@link BulletTrainBogeyVisual}
 * without double-rendering under Flywheel.
 */
public final class BulletTrainBogeyRenderer extends SafeBlockEntityRenderer<BulletTrainBogeyBlockEntity> {

    public BulletTrainBogeyRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    protected void renderSafe(
            BulletTrainBogeyBlockEntity be,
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
        if (!(state.getBlock() instanceof AbstractBogeyBlock<?> bogeyBlock)) {
            return;
        }

        ClientSubLevel clientSub = Sable.HELPER.getContainingClient(be);
        boolean isTrain = clientSub != null && SableTrainClientRegistry.isTrain(clientSub.getUniqueId());
        float wheelAngle = be.getVirtualAngle(partialTicks);

        boolean motorized = TractionMotorAdjacency.isBogeyMotorized(be.getLevel(), be.getBlockPos(), state);

        ms.pushPose();
        if (!isTrain) {
            float groundDrop = BogeyGroundDrop.of(be);
            ms.translate(0.5f, 0.5f - groundDrop, 0.5f);
            if (state.hasProperty(AbstractBogeyBlock.AXIS)
                    && state.getValue(AbstractBogeyBlock.AXIS) == Direction.Axis.X) {
                ms.mulPose(Axis.YP.rotationDegrees(90.0f));
            }
            if (motorized) {
                renderMotorizedHousing(state, ms, buffer, light);
            }
            be.getStyle().render(
                    bogeyBlock.getSize(),
                    partialTicks,
                    ms,
                    buffer,
                    light,
                    overlay,
                    wheelAngle,
                    be.getBogeyData(),
                    false
            );
            ms.popPose();
            BogeyShaftDraw.draw(be, ms, buffer, light);
            return;
        }

        BogeyRenderFrame.Frame frame = BogeyRenderFrame.of(be, clientSub, partialTicks);
        ms.translate(0.5f, 0.5f, 0.5f);
        ms.translate(frame.bodyCounter().x, frame.bodyCounter().y, frame.bodyCounter().z);
        BulletTrainBogeyVisual.applyAntiTiltAroundRailHead(ms, clientSub);
        ms.mulPose(frame.local());
        ms.translate(frame.sway().x, frame.sway().y, frame.sway().z);
        if (motorized) {
            renderMotorizedHousing(state, ms, buffer, light);
        }
        be.getStyle().render(
                bogeyBlock.getSize(),
                partialTicks,
                ms,
                buffer,
                light,
                overlay,
                wheelAngle,
                be.getBogeyData(),
                false
        );
        ms.popPose();
        BogeyWheelAnimator.frame(be);
        BogeyShaftDraw.draw(be, ms, buffer, light);
    }

    private static void renderMotorizedHousing(
            BlockState state,
            PoseStack ms,
            MultiBufferSource buffer,
            int light
    ) {
        ms.pushPose();
        ms.translate(-0.5f, BulletTrainBogeyVisual.MOTOR_HOUSING_LOCAL_Y, -0.5f);
        CachedBuffers.partial(ModPartialModels.BOGEY_MOTORIZED_HOUSING, state)
                .light(light)
                .renderInto(ms, buffer.getBuffer(RenderType.cutoutMipped()));
        ms.popPose();
    }
}
