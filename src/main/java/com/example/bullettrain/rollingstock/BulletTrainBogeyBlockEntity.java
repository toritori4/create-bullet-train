package com.example.bullettrain.rollingstock;

import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.content.trains.bogey.StandardBogeyBlockEntity;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * BlockEntity backing {@link BulletTrainBogeyBlock} instances so they use our dedicated
 * {@code ModBlockEntities.BULLET_TRAIN_BOGEY} type while remaining 100% compatible with Create's
 * {@code AbstractBogeyBlockEntity} and Loconautics's {@code BogeyRenderFrame}.
 */
public class BulletTrainBogeyBlockEntity extends StandardBogeyBlockEntity implements IHaveGoggleInformation {

    public BulletTrainBogeyBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public boolean isMotorized() {
        return TractionMotorAdjacency.isBogeyMotorized(this.level, this.worldPosition, this.getBlockState());
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        boolean motorized = isMotorized();
        tooltip.add(Component.literal("    ")
                .append(Component.translatable(motorized
                        ? "tooltip.bullet_train.bogey.motorized"
                        : "tooltip.bullet_train.bogey.trailer"))
                .withStyle(motorized ? ChatFormatting.GOLD : ChatFormatting.GRAY));
        return true;
    }
}
