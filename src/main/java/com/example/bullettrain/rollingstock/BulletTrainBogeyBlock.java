package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.trains.bogey.BogeySizes;
import com.simibubi.create.content.trains.bogey.StandardBogeyBlock;
import com.simibubi.create.content.trains.bogey.StandardBogeyBlockEntity;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackShape;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Custom bogey block subclass for {@code High-Speed}, {@code Passive Tilting}, and {@code Active Tilting} bogeys.
 *
 * <p>Tagged in {@code loconautics:bogeys} and {@code loconautics:no_wheel_lift} (with a matching
 * {@code loconautics:ghost_wheel} data map entry) so Loconautics spawns full GhostWheelBodies while locking
 * out flat-ground centrifugal wheel-lift conflicts (Phase 1 Probe Report §3.2).
 */
public class BulletTrainBogeyBlock extends StandardBogeyBlock {
    private final BogeyTier bogeyTier;

    public BulletTrainBogeyBlock(Properties properties, BogeyTier bogeyTier) {
        super(properties, BogeySizes.SMALL);
        this.bogeyTier = bogeyTier;
    }

    public BogeyTier getBogeyTier() {
        return bogeyTier;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction.Axis axis = resolvePlacementAxis(context);
        return withWater(defaultBlockState().setValue(AXIS, axis), context);
    }

    private static Direction.Axis resolvePlacementAxis(BlockPlaceContext context) {
        Level level = context.getLevel();
        BlockPos belowPos = context.getClickedPos().below();
        BlockState below = level.getBlockState(belowPos);
        if (below.hasProperty(TrackBlock.SHAPE)) {
            TrackShape shape = below.getValue(TrackBlock.SHAPE);
            switch (shape) {
                case XO, AE, AW, TE, TW -> {
                    return Direction.Axis.X;
                }
                case ZO, AN, AS, TN, TS -> {
                    return Direction.Axis.Z;
                }
                default -> {
                    // Fall through to player facing on crossings / diagonals / junctions
                }
            }
        }
        return context.getHorizontalDirection().getAxis();
    }

    @Override
    public BlockState getRotatedBlockState(BlockState originalState, Direction targetedFace) {
        return originalState.hasProperty(AXIS) ? originalState.cycle(AXIS) : originalState;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        boolean axisChanged = oldState.is(state.getBlock())
                && oldState.hasProperty(AXIS)
                && state.hasProperty(AXIS)
                && oldState.getValue(AXIS) != state.getValue(AXIS);
        if (!oldState.is(state.getBlock()) || axisChanged) {
            TractionMotorAdjacency.notifyStaticTopologyChanged(level, pos);
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        super.onRemove(state, level, pos, newState, movedByPiston);
        if (!newState.is(state.getBlock())) {
            TractionMotorAdjacency.notifyStaticTopologyChanged(level, pos);
        }
    }

    @Override
    public BlockEntityType<? extends StandardBogeyBlockEntity> getBlockEntityType() {
        return ModBlockEntities.BULLET_TRAIN_BOGEY.get();
    }
}
