package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Bogey-linked roof pantograph block (Spec v1.2 §4.3, Phase 1 Stage 1B §4.1).
 *
 * <p>Never mutates {@link BlockState} during motion; rendered via Flywheel {@code BogeyPantographVisual}
 * (and fallback {@code BogeyPantographRenderer}) which counter-rotates against the parent {@code ClientSubLevel}'s
 * visual cant+tilt roll so the collector pan remains strictly horizontal and centered on the catenary wire.
 */
public class BogeyPantographBlock extends HorizontalDirectionalBlock implements EntityBlock, IWrenchable {
    private static final VoxelShape SHAPE = Block.box(1.0, 0.0, 1.0, 15.0, 12.0, 15.0);

    public BogeyPantographBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected com.mojang.serialization.MapCodec<? extends HorizontalDirectionalBlock> codec() {
        return simpleCodec(BogeyPantographBlock::new);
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
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.ENTITYBLOCK_ANIMATED;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (level.getBlockEntity(pos) instanceof PantographBlockEntity pbe) {
            boolean raised = pbe.toggleManualRaised();
            player.displayClientMessage(
                    Component.translatable(raised
                            ? "message.bullet_train.pantograph.individual_raised"
                            : "message.bullet_train.pantograph.individual_lowered"),
                    true
            );
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return ModBlockEntities.BOGEY_PANTOGRAPH.get().create(pos, state);
    }
}
