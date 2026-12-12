package com.example.bullettrain.rollingstock;

import com.simibubi.create.content.trains.bogey.StandardBogeyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * BlockEntity backing {@link BulletTrainBogeyBlock} instances so they use our dedicated
 * {@code ModBlockEntities.BULLET_TRAIN_BOGEY} type while remaining 100% compatible with Create's
 * {@code AbstractBogeyBlockEntity} and Loconautics's {@code BogeyRenderFrame}.
 */
public class BulletTrainBogeyBlockEntity extends StandardBogeyBlockEntity {

    public BulletTrainBogeyBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }
}
