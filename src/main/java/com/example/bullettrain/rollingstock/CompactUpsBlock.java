package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Compact {@code 1×1×1} Uninterruptible Power Supply block (System B backup for {@code 3×3} cross-section
 * vehicles where {@code create:flywheel} cannot fit — Phase 1 {@code 1B-T4} clearance report §4).
 *
 * <p>Place adjacent to any of the 6 faces of {@link TrainComputerBlock} to grant 10.0 seconds of
 * SU-cutout ride-through without mutating {@link BlockState} during motion.
 */
public class CompactUpsBlock extends Block implements EntityBlock {

    public CompactUpsBlock(Properties properties) {
        super(properties);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return ModBlockEntities.COMPACT_UPS.get().create(pos, state);
    }
}
