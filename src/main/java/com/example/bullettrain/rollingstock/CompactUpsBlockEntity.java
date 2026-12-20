package com.example.bullettrain.rollingstock;

import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * BlockEntity backing {@link CompactUpsBlock} ({@code 1×1×1} System B backup for {@link TrainComputerBlockEntity}).
 */
public class CompactUpsBlockEntity extends BlockEntity implements IHaveGoggleInformation {
    private int chargeTicks = -1; // -1 = uninitialized -> starts fully charged on placement
    private int lastSyncedBucket = -1;

    public CompactUpsBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.COMPACT_UPS.get(), pos, state);
    }

    private int maxTicks() {
        return Phase2Config.backupUpsTicks();
    }

    private void ensureInitialized() {
        if (chargeTicks < 0) {
            chargeTicks = maxTicks();
        }
    }

    public boolean hasCharge() {
        ensureInitialized();
        return chargeTicks > 0;
    }

    public int getChargeTicks() {
        ensureInitialized();
        return chargeTicks;
    }

    public double getChargeFraction() {
        ensureInitialized();
        return Math.min(1.0, Math.max(0.0, (double) chargeTicks / Math.max(1, maxTicks())));
    }

    public void rechargeTick() {
        ensureInitialized();
        int max = maxTicks();
        if (chargeTicks < max) {
            chargeTicks = Math.min(max, chargeTicks + 4);
            setChanged();
            syncClientIfNeeded();
        }
    }

    public void consumeTick() {
        ensureInitialized();
        if (chargeTicks > 0) {
            chargeTicks--;
            setChanged();
            syncClientIfNeeded();
        }
    }

    private void syncClientIfNeeded() {
        int bucket = chargeTicks == 0 ? 0 : (chargeTicks + 9) / 10;
        if (bucket != lastSyncedBucket) {
            lastSyncedBucket = bucket;
            if (level instanceof ServerLevel sl) {
                sl.getChunkSource().blockChanged(worldPosition);
            }
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ensureInitialized();
        tag.putInt("ChargeTicks", chargeTicks);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("ChargeTicks")) {
            this.chargeTicks = Math.max(0, tag.getInt("ChargeTicks"));
        } else {
            this.chargeTicks = maxTicks();
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        ensureInitialized();
        tooltip.add(Component.literal("    ").append(Component.translatable(
                "tooltip.bullet_train.compact_ups.status",
                String.format(Locale.ROOT, "%.0f", getChargeFraction() * 100.0),
                String.format(Locale.ROOT, "%.1f", chargeTicks / 20.0)
        )).withStyle(chargeTicks > 0 ? ChatFormatting.GREEN : ChatFormatting.RED));
        return true;
    }
}
