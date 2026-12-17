package com.example.bullettrain.client.visual;

import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Fallback {@link SafeBlockEntityRenderer} for {@link PantographBlockEntity} / {@link BogeyPantographBlockEntity}
 * when Flywheel visualization is disabled, rendering the same exact 2-link analytical IK {@link PantographKinematics}.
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

        float ext = be.isManualRaised() ? 1.0f : 0.0f;
        float targetTopY = PantographKinematics.DEFAULT_RAISED_CONTACT_TOP_Y;

        SubLevelContainer container = SubLevelContainer.getContainer(be.getLevel());
        BlockPos pos = be.getBlockPos();
        if (container != null && container.inBounds(pos)) {
            LevelPlot plot = container.getPlot(new ChunkPos(pos));
            if (plot != null && plot.getSubLevel() instanceof ClientSubLevel cs) {
                ClientCarriageVisualCache.CarriageVisualState vis = ClientCarriageVisualCache.get(cs.getUniqueId());
                if (vis != null) {
                    ext = be.isManualRaised() ? vis.interpolatedPantoExtension(partialTicks) : 0.0f;
                    float wireY = vis.interpolatedPantoWireWorldY(partialTicks);
                    if (Float.isFinite(wireY)) {
                        Vec3 baseWorld = cs.logicalPose().transformPosition(
                                new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)
                        );
                        targetTopY = Mth.clamp(
                                wireY - (float) baseWorld.y,
                                PantographKinematics.MIN_CONTACT_TOP_Y,
                                PantographKinematics.MAX_CONTACT_TOP_Y
                        );
                    }
                }
            }
        }

        PantographKinematics.Pose ik = PantographKinematics.solve(ext, targetTopY);

        var vb = buffer.getBuffer(RenderType.cutoutMipped());
        CachedBuffers.partial(isBogey ? ModPartialModels.BOGEY_PANTOGRAPH_BASE : ModPartialModels.PANTOGRAPH_BASE, state)
                .center().rotateY(yawRad).uncenter().light(light).renderInto(ms, vb);

        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_LOWER_ARM, state)
                .center()
                .rotateY(yawRad)
                .translate(0.0f, ik.p0Y() - 0.5f, ik.p0Z() - 0.5f)
                .rotateX(ik.lowerRotX())
                .scale(1.0f, PantographKinematics.LOWER_SCALE_Y, 1.0f)
                .translate(-0.5f, -PantographKinematics.LOWER_HINGE_Y, -0.5f)
                .light(light)
                .renderInto(ms, vb);

        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_UPPER_ARM, state)
                .center()
                .rotateY(yawRad)
                .translate(0.0f, ik.p1Y() - 0.5f, ik.p1Z() - 0.5f)
                .rotateX(ik.upperRotX())
                .scale(1.0f, PantographKinematics.UPPER_SCALE_Y, 1.0f)
                .translate(-0.5f, -PantographKinematics.UPPER_HINGE_Y, -0.5f)
                .light(light)
                .renderInto(ms, vb);

        CachedBuffers.partial(ModPartialModels.PANTOGRAPH_COLLECTOR, state)
                .center()
                .rotateY(yawRad)
                .translate(0.0f, ik.p2Y() - 0.5f, ik.p2Z() - 0.5f)
                .translate(-0.5f, -PantographKinematics.COLLECTOR_WRIST_Y, -0.5f)
                .light(light)
                .renderInto(ms, vb);
    }
}
