package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared zero-tick BlockEntity base class for roof pantograph blocks ({@code bullet_train:pantograph}
 * and legacy {@code bullet_train:bogey_pantograph}) (Phase 3 Stage 3A §1.1).
 *
 * <p>Enables O(1) auto-detection via {@code SubLevelBlocks.findAll(sub, PantographBlockEntity.class)}
 * with zero chunk scans during motion and zero {@code BlockState} mutations.
 */
public class PantographBlockEntity extends BlockEntity {

    protected PantographBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public PantographBlockEntity(BlockPos pos, BlockState state) {
        this(ModBlockEntities.PANTOGRAPH.get(), pos, state);
    }
}
