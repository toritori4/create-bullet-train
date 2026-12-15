package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Zero-tick BlockEntity backing {@link TractionMotorBlock} ({@code bullet_train:traction_motor}).
 *
 * <p>Enables O(1) cached auto-detection via {@code SubLevelBlocks.findAll(sub, TractionMotorBlockEntity.class)}
 * and provides exact local block coordinates for M-car 3D VVVF spatial audio tracking.
 */
public class TractionMotorBlockEntity extends BlockEntity {

    public TractionMotorBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.TRACTION_MOTOR.get(), pos, state);
    }
}
