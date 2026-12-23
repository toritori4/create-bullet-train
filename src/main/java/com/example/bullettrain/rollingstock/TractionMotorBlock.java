package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * High-speed EMU traction motor block ({@code bullet_train:traction_motor}, Phase 3 Stage 3A §1.1 &amp;
 * Stage 3D-2 Pre-Polish §1.1).
 *
 * <p>Compact {@code 1x1x1} full cube mountable directly adjacent along the longitudinal axis of a bogey
 * (matching Loconautics {@code Bearing Axle} adjacency rules). Only bogey-adjacent traction motors are
 * active for {@code ELECTRIFIED_EMU} propulsion and M-bogey visual transformation. Never mutates
 * {@link BlockState} during motion.
 */
public class TractionMotorBlock extends HorizontalDirectionalBlock implements EntityBlock, IWrenchable {

    public TractionMotorBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected com.mojang.serialization.MapCodec<? extends HorizontalDirectionalBlock> codec() {
        return simpleCodec(TractionMotorBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockState getRotatedBlockState(BlockState originalState, Direction targetedFace) {
        if (!originalState.hasProperty(FACING)) {
            return originalState;
        }
        Direction facing = originalState.getValue(FACING);
        Direction next = targetedFace == Direction.DOWN ? facing.getCounterClockWise() : facing.getClockWise();
        return originalState.setValue(FACING, next);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        if (!oldState.is(state.getBlock())) {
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

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return ModBlockEntities.TRACTION_MOTOR.get().create(pos, state);
    }
}
