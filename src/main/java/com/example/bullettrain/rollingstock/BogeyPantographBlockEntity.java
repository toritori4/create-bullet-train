package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * BlockEntity backing legacy {@link BogeyPantographBlock} ({@code bullet_train:bogey_pantograph}).
 * Extends shared {@link PantographBlockEntity} so both canonical {@code bullet_train:pantograph} and
 * legacy {@code bullet_train:bogey_pantograph} are auto-detected identically via {@code SubLevelBlocks#findAll}.
 */
public class BogeyPantographBlockEntity extends PantographBlockEntity {

    public BogeyPantographBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.BOGEY_PANTOGRAPH.get(), pos, state);
    }
}
