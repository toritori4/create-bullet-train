package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import com.mojang.math.Axis;
import com.mojang.math.Transformation;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.QuadTransformers;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;

/**
 * Loconautics-{@code DrivenBogeyModel}-style {@link BakedModelWrapper} for Bullet Train bogeys
 * ({@code high_speed_bogey}, {@code passive_tilting_bogey}, {@code active_tilting_bogey}).
 *
 * <p>Swaps the static bogey top plate to {@link ModPartialModels#BOGEY_MOTORIZED_TOP} whenever a
 * {@code bullet_train:traction_motor} is directly adjacent along the bogey's longitudinal axis,
 * with ZERO {@link BlockState} writes and ZERO Mixins. Works alongside the dynamic Flywheel/BER
 * M-bogey motor housing rendered in {@link BulletTrainBogeyVisual} and {@link BulletTrainBogeyRenderer}.
 */
public final class BulletTrainDrivenBogeyModel extends BakedModelWrapper<BakedModel> {

    public static final ModelProperty<Boolean> MOTORIZED = new ModelProperty<>();

    private static final IQuadTransformer TURN_TO_X = QuadTransformers.applying(
            new Transformation(null, Axis.YP.rotationDegrees(90.0f), null, null)
    );

    public BulletTrainDrivenBogeyModel(BakedModel originalModel) {
        super(originalModel);
    }

    @Override
    public ModelData getModelData(
            BlockAndTintGetter level,
            BlockPos pos,
            BlockState state,
            ModelData modelData
    ) {
        boolean motorized = TractionMotorAdjacency.isBogeyMotorized(level, pos, state);
        if (!motorized) {
            return modelData;
        }
        return modelData.derive().with(MOTORIZED, Boolean.TRUE).build();
    }

    @Override
    public List<BakedQuad> getQuads(
            @Nullable BlockState state,
            @Nullable Direction side,
            RandomSource rand,
            ModelData extraData,
            @Nullable RenderType renderType
    ) {
        if (Boolean.TRUE.equals(extraData.get(MOTORIZED))) {
            BakedModel motorizedTop = ModPartialModels.BOGEY_MOTORIZED_TOP.get();
            if (motorizedTop != null) {
                boolean axisX = state != null
                        && state.hasProperty(AbstractBogeyBlock.AXIS)
                        && state.getValue(AbstractBogeyBlock.AXIS) == Direction.Axis.X;
                Direction querySide = (axisX && side != null && side.getAxis().isHorizontal())
                        ? side.getCounterClockWise()
                        : side;
                List<BakedQuad> quads = motorizedTop.getQuads(state, querySide, rand, ModelData.EMPTY, renderType);
                if (axisX && !quads.isEmpty()) {
                    return TURN_TO_X.process(quads);
                }
                return quads;
            }
        }
        return super.getQuads(state, side, rand, extraData, renderType);
    }
}
