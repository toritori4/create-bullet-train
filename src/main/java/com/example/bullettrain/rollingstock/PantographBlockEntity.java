package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared zero-tick BlockEntity base class for roof pantograph blocks ({@code bullet_train:pantograph}
 * and legacy {@code bullet_train:bogey_pantograph}) (Phase 3 Stage 3A §1.1 &amp; Stage 3D-1 §2.2).
 *
 * <p>Persists individual {@code manualRaised} state in NBT (defaulting to {@code true} when absent
 * for legacy world compatibility) and syncs changes cleanly via {@code sendBlockUpdated} with ZERO
 * {@code BlockState} mutation during motion.
 */
public class PantographBlockEntity extends BlockEntity {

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
