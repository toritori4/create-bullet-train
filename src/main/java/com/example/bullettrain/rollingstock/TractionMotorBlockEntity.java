package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Zero-tick BlockEntity backing {@link TractionMotorBlock} ({@code bullet_train:traction_motor}).
 *
 * <p>Enables O(1) cached auto-detection via {@code SubLevelBlocks.findAll(sub, TractionMotorBlockEntity.class)}
 * (filtered by direct longitudinal bogey adjacency via {@link TractionMotorAdjacency}) and provides
 * exact local block coordinates for M-car 3D VVVF spatial audio tracking.
 */
public class TractionMotorBlockEntity extends BlockEntity implements IHaveGoggleInformation {

    public TractionMotorBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.TRACTION_MOTOR.get(), pos, state);
    }

    public boolean isLinkedToBogey() {
        return TractionMotorAdjacency.isAdjacentMotorValid(this.level, this.worldPosition);
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        boolean linked = isLinkedToBogey();
        tooltip.add(Component.literal("    ")
                .append(Component.translatable(linked
                        ? "tooltip.bullet_train.traction_motor.linked"
                        : "tooltip.bullet_train.traction_motor.unlinked"))
                .withStyle(linked ? ChatFormatting.GREEN : ChatFormatting.RED));
        return true;
    }
}
