package com.example.bullettrain.track;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Track-bound ATC/ATO Transponder (Balise) block (Phase 2 Stage 2A §3.1).
 *
 * <p>Placed via {@link com.simibubi.create.content.trains.track.TrackTargetingBlockItem} after right-clicking
 * a straight or curved Create track. Right-clicking with a Create Wrench cycles its {@link TransponderMode}
 * cleanly without modifying any track {@link BlockState}.
 */
public class TransponderBlock extends Block implements IBE<TransponderBlockEntity>, IWrenchable {
    private static final VoxelShape SHAPE = Block.box(1.0, 0.0, 1.0, 15.0, 5.0, 15.0);

    public TransponderBlock(Properties properties) {
        super(properties);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public Class<TransponderBlockEntity> getBlockEntityClass() {
        return TransponderBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends TransponderBlockEntity> getBlockEntityType() {
        return ModBlockEntities.TRANSPONDER.get();
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        IBE.onRemove(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, isMoving);
    }

    @Override
    public InteractionResult onWrenched(BlockState state, UseOnContext context) {
        Level level = context.getLevel();
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        return onBlockEntityUse(level, context.getClickedPos(), tbe -> {
            TransponderMode next = tbe.cycleMode();
            if (context.getPlayer() != null) {
                context.getPlayer().displayClientMessage(
                        Component.translatable(
                                "message.bullet_train.transponder.mode_changed",
                                Component.translatable("tooltip.bullet_train.transponder.mode_name." + next.wireName()),
                                String.format(java.util.Locale.ROOT, "%.1f", tbe.getParamValue())
                        ),
                        true
                );
            }
            return InteractionResult.SUCCESS;
        });
    }
}
