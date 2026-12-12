package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * BlockEntity backing {@link BogeyPantographBlock}. Visual counter-roll and height state are driven on the
 * client from {@code ClientCarriageVisualCache} without any BlockState writes.
 */
public class BogeyPantographBlockEntity extends BlockEntity {

    public BogeyPantographBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.BOGEY_PANTOGRAPH.get(), pos, state);
    }
}
