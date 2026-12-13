package com.example.bullettrain.track;

import com.example.bullettrain.CreateBulletTrain;
import com.simibubi.create.content.trains.graph.DimensionPalette;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.signal.SingleBlockEntityEdgePoint;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Custom Create {@link SingleBlockEntityEdgePoint} registered on {@link EdgePointType} as
 * {@code bullet_train:transponder} (Phase 2 Probe Report §1.3).
 *
 * <p>Stored directly inside Create's {@code TrackGraph} / {@code EdgeData} so high-speed consists
 * scanning {@code TrackCursor#traversedEdgesSinceLastTick} detect every transponder crossing with
 * zero misses at 80+ b/s and zero {@code BlockState} mutation.
 */
public class TransponderEdgePoint extends SingleBlockEntityEdgePoint {

    public static final EdgePointType<TransponderEdgePoint> TYPE = EdgePointType.register(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "transponder"),
            TransponderEdgePoint::new
    );

    private TransponderMode mode = TransponderMode.TSR;
    private double paramValue = TransponderMode.TSR.defaultParamValue();
    private boolean bidirectional = true;
    private int cachedRedstoneSignal;

    public static void init() {
        // Forces static registration into EdgePointType.TYPES before world load.
    }

    public TransponderMode getMode() {
        return mode;
    }

    public void setMode(TransponderMode mode) {
        this.mode = mode == null ? TransponderMode.TSR : mode;
    }

    public double getParamValue() {
        return paramValue;
    }

    public void setParamValue(double paramValue) {
        this.paramValue = Double.isFinite(paramValue) ? paramValue : 0.0;
    }

    public boolean isBidirectional() {
        return bidirectional;
    }

    public void setBidirectional(boolean bidirectional) {
        this.bidirectional = bidirectional;
    }

    public int getCachedRedstoneSignal() {
        return cachedRedstoneSignal;
    }

    public void setCachedRedstoneSignal(int signal) {
        this.cachedRedstoneSignal = Math.max(0, Math.min(15, signal));
    }

    /**
     * Refreshes the cached Redstone signal directly from {@code level} if the bound block chunk is loaded,
     * never modifying {@code BlockState}.
     */
    public int sampleLiveRedstoneSignal(Level level) {
        if (level != null && blockEntityPos != null && level.dimension().equals(blockEntityDimension)
                && level.isLoaded(blockEntityPos)) {
            int live = level.getBestNeighborSignal(blockEntityPos);
            this.cachedRedstoneSignal = Math.max(0, Math.min(15, live));
        }
        return this.cachedRedstoneSignal;
    }

    @Override
    public void blockEntityAdded(BlockEntity tile, boolean front) {
        super.blockEntityAdded(tile, front);
        if (tile instanceof TransponderBlockEntity tbe) {
            this.mode = tbe.getMode();
            this.paramValue = tbe.getParamValue();
            this.bidirectional = tbe.isBidirectional();
            if (tbe.getLevel() != null) {
                this.cachedRedstoneSignal = tbe.getLevel().getBestNeighborSignal(tbe.getBlockPos());
            }
        }
    }

    @Override
    public void read(CompoundTag nbt, HolderLookup.Provider registries, boolean migration, DimensionPalette dimensions) {
        super.read(nbt, registries, migration, dimensions);
        if (migration) {
            return;
        }
        this.mode = TransponderMode.parseOrDefault(nbt.getString("TransponderMode"), TransponderMode.TSR);
        this.paramValue = nbt.contains("ParamValue") ? nbt.getDouble("ParamValue") : this.mode.defaultParamValue();
        this.bidirectional = !nbt.contains("Bidirectional") || nbt.getBoolean("Bidirectional");
        this.cachedRedstoneSignal = nbt.getInt("RedstoneSignal");
    }

    @Override
    public void write(CompoundTag nbt, HolderLookup.Provider registries, DimensionPalette dimensions) {
        super.write(nbt, registries, dimensions);
        nbt.putString("TransponderMode", this.mode.wireName());
        nbt.putDouble("ParamValue", this.paramValue);
        nbt.putBoolean("Bidirectional", this.bidirectional);
        nbt.putInt("RedstoneSignal", this.cachedRedstoneSignal);
    }

    @Override
    public void read(FriendlyByteBuf buffer, DimensionPalette dimensions) {
        super.read(buffer, dimensions);
        this.mode = TransponderMode.parseOrDefault(buffer.readUtf(32), TransponderMode.TSR);
        this.paramValue = buffer.readDouble();
        this.bidirectional = buffer.readBoolean();
        this.cachedRedstoneSignal = buffer.readVarInt();
    }

    @Override
    public void write(FriendlyByteBuf buffer, DimensionPalette dimensions) {
        super.write(buffer, dimensions);
        buffer.writeUtf(this.mode.wireName(), 32);
        buffer.writeDouble(this.paramValue);
        buffer.writeBoolean(this.bidirectional);
        buffer.writeVarInt(this.cachedRedstoneSignal);
    }
}
