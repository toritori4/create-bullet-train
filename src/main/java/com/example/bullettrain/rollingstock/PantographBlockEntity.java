package com.example.bullettrain.rollingstock;

import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.registry.ModBlockEntities;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared zero-tick BlockEntity base class for roof pantograph blocks ({@code bullet_train:pantograph}
 * and legacy {@code bullet_train:bogey_pantograph}) (Phase 3 Stage 3A §1.1, Stage 3D-1 §2.2, Stage 3D-2 Pre-Polish §2.1).
 *
 * <p>Persists individual {@code manualRaised} state in NBT (defaulting to {@code true} when absent
 * for legacy world compatibility) and syncs changes cleanly via {@code sendBlockUpdated} with ZERO
 * {@code BlockState} mutation during motion. Freely placeable on any roof position and automatically
 * links to valid bogey-adjacent {@code traction_motor} blocks in the same carriage (and consist HV bus).
 */
public class PantographBlockEntity extends BlockEntity implements IHaveGoggleInformation {

    private static final String TAG_MANUAL_RAISED = "ManualRaised";

    private boolean manualRaised = true;

    protected PantographBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public PantographBlockEntity(BlockPos pos, BlockState state) {
        this(ModBlockEntities.PANTOGRAPH.get(), pos, state);
    }

    public boolean isManualRaised() {
        return manualRaised;
    }

    public void setManualRaised(boolean raised) {
        if (this.manualRaised == raised) {
            return;
        }
        this.manualRaised = raised;
        setChanged();
        if (level != null && !level.isClientSide) {
            BlockState state = getBlockState();
            level.sendBlockUpdated(worldPosition, state, state, 3);
        }
    }

    public boolean toggleManualRaised() {
        setManualRaised(!this.manualRaised);
        return this.manualRaised;
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        tooltip.add(Component.literal("    ")
                .append(Component.translatable(this.manualRaised
                        ? "tooltip.bullet_train.pantograph.state_raised"
                        : "tooltip.bullet_train.pantograph.state_lowered"))
                .withStyle(this.manualRaised ? ChatFormatting.AQUA : ChatFormatting.YELLOW));

        if (this.level != null && this.level.isClientSide) {
            SubLevel sub = Sable.HELPER.getContaining(this.level, this.worldPosition);
            if (sub != null) {
                int linkedMotors = countLinkedCarMotors(sub);
                tooltip.add(Component.literal("    ")
                        .append(Component.translatable("tooltip.bullet_train.pantograph.car_motors", linkedMotors))
                        .withStyle(linkedMotors > 0 ? ChatFormatting.GREEN : ChatFormatting.GRAY));
                ClientCarriageVisualCache.CarriageVisualState vs = ClientCarriageVisualCache.get(sub.getUniqueId());
                if (vs != null) {
                    tooltip.add(Component.literal("    ")
                            .append(Component.translatable(vs.hvEnergized
                                    ? "tooltip.bullet_train.pantograph.bus_energized"
                                    : "tooltip.bullet_train.pantograph.bus_unpowered"))
                            .withStyle(vs.hvEnergized ? ChatFormatting.GOLD : ChatFormatting.RED));
                }
            }
        }
        return true;
    }

    private int countLinkedCarMotors(SubLevel sub) {
        BoundingBox3ic bb = sub.getPlot().getBoundingBox();
        int count = 0;
        for (TractionMotorBlockEntity mbe : SubLevelBlocks.findAll(sub, TractionMotorBlockEntity.class)) {
            if (mbe == null || mbe.isRemoved()) {
                continue;
            }
            BlockPos bp = mbe.getBlockPos();
            if (bp.getX() < bb.minX() || bp.getX() > bb.maxX()
                    || bp.getY() < bb.minY() || bp.getY() > bb.maxY()
                    || bp.getZ() < bb.minZ() || bp.getZ() > bb.maxZ()) {
                continue;
            }
            if (TractionMotorAdjacency.isAdjacentMotorValid(this.level, bp)) {
                count++;
            }
        }
        return count;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putBoolean(TAG_MANUAL_RAISED, this.manualRaised);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        // Legacy world backwards compatibility: absent tag defaults to true (raised)
        this.manualRaised = !tag.contains(TAG_MANUAL_RAISED) || tag.getBoolean(TAG_MANUAL_RAISED);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        tag.putBoolean(TAG_MANUAL_RAISED, this.manualRaised);
        return tag;
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
