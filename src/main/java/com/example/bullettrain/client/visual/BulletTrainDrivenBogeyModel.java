package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.BlockModelRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.QuadTransformers;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import org.joml.Vector3f;

/**
 * Loconautics-{@code DrivenBogeyModel}-compatible {@link BakedModelWrapper} registered at
 * {@code EventPriority.LOWEST} (running AFTER Create's {@code ModelSwapper} / Loconautics' wrapper)
 * for all {@code AbstractBogeyBlock} variants (both {@code bullet_train:*_bogey} and {@code create:*_bogey}).
 *
 * <p>Swaps the static bogey top plate to {@link ModPartialModels#BOGEY_MOTORIZED_TOP} (dark iron + bright
 * copper busbars + brass drive plate) whenever a {@code bullet_train:traction_motor} is directly adjacent
 * along the bogey's longitudinal axis, with ZERO {@link BlockState} writes and ZERO Mixins. When not
 * adjacent to a traction motor, delegates completely to {@code super} (preserving vanilla Create T-bogeys
 * and Loconautics {@code Bearing Axle} driven bogeys).
 */
public final class BulletTrainDrivenBogeyModel extends BakedModelWrapper<BakedModel> {

    public static final ModelProperty<Boolean> MOTORIZED = new ModelProperty<>();

    /** Exact center-pivoted Y+90 rotation matching Loconautics {@code DrivenBogeyModel.TURN_TO_X}. */
    private static final IQuadTransformer TURN_TO_X = QuadTransformers.applying(
            BlockModelRotation.X0_Y90.getRotation().applyOrigin(new Vector3f(0.5f, 0.5f, 0.5f))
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
        ModelData base = super.getModelData(level, pos, state, modelData);
        boolean motorized = TractionMotorAdjacency.isBogeyMotorized(level, pos, state);
        return base.derive().with(MOTORIZED, motorized).build();
    }

    @Override
    public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource rand, ModelData data) {
        if (Boolean.TRUE.equals(data.get(MOTORIZED))) {
            BakedModel motorizedTop = ModPartialModels.BOGEY_MOTORIZED_TOP.get();
            if (motorizedTop != null) {
                return motorizedTop.getRenderTypes(state, rand, ModelData.EMPTY);
            }
        }
        return super.getRenderTypes(state, rand, data);
    }

    @Override
    public List<BakedQuad> getQuads(
            @Nullable BlockState state,
            @Nullable Direction side,
            RandomSource rand,
            ModelData extraData,
            @Nullable RenderType renderType
    ) {
        if (state != null && Boolean.TRUE.equals(extraData.get(MOTORIZED))) {
            BakedModel motorizedTop = ModPartialModels.BOGEY_MOTORIZED_TOP.get();
            if (motorizedTop != null) {
                boolean axisX = state.hasProperty(BlockStateProperties.HORIZONTAL_AXIS)
                        && state.getValue(BlockStateProperties.HORIZONTAL_AXIS) == Direction.Axis.X;
                if (!axisX) {
                    return motorizedTop.getQuads(state, side, rand, ModelData.EMPTY, renderType);
                }
                Direction querySide = (side == null || side.getAxis().isVertical())
                        ? side
                        : side.getCounterClockWise();
                return TURN_TO_X.process(
                        motorizedTop.getQuads(state, querySide, rand, ModelData.EMPTY, renderType)
                );
            }
        }
        return super.getQuads(state, side, rand, extraData, renderType);
    }
}
