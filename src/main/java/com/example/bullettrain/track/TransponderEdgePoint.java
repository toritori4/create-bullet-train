package com.example.bullettrain.track;

import com.example.bullettrain.CreateBulletTrain;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.DimensionPalette;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.signal.TrackEdgePoint;
import javax.annotation.Nullable;
import net.createmod.catnip.nbt.NBTHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Dual-sided (bidirectional-capable) Create {@link TrackEdgePoint} registered on {@link EdgePointType}
 * as {@code bullet_train:transponder}.
 *
 * <p>Mirrors Create's {@code SignalBoundary} dual-sided merge architecture:
 * <ul>
 *   <li>A single track location can host up to two independent {@link TransponderBlockEntity} blocks —
 *       one for the {@code front} ({@code POSITIVE}) direction and one for the {@code back} ({@code NEGATIVE})
 *       direction — enabling single-track bidirectional ATC/ATO control with independent modes, parameters,
 *       and Redstone inputs per travel direction.</li>
 *   <li>When a train traverses {@code rawEdge} ({@code node1 -> node2}), its matching side is always
 *       {@code isPrimary(rawEdge.node2)} (verified against Create 6.0.10 {@code TrackTargetingBehaviour}
 *       and {@code SignalBoundary} bytecode for both straight and Bezier curved tracks).</li>
 *   <li>Legacy single-sided NBT saves (from before Stage 3D-1 bidirectional upgrade) migrate cleanly on load.</li>
 * </ul>
 */
public class TransponderEdgePoint extends TrackEdgePoint {

    public static final EdgePointType<TransponderEdgePoint> TYPE = EdgePointType.register(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "transponder"),
            TransponderEdgePoint::new
    );

    public enum OverlayState {
        SINGLE,
        DUAL,
        SKIP
    }

    public static final class SideData {
        public BlockPos blockEntityPos;
        @Nullable
        public ResourceKey<Level> blockEntityDimension;
        public TransponderMode mode = TransponderMode.TSR;
        public double paramValue = TransponderMode.TSR.defaultParamValue();
        public int cachedRedstoneSignal;

        public SideData(BlockPos pos, @Nullable ResourceKey<Level> dim) {
            this.blockEntityPos = pos;
            this.blockEntityDimension = dim;
        }

        /**
         * Refreshes the cached Redstone signal directly from {@code level} if the bound block chunk is loaded,
         * never modifying {@code BlockState}.
         */
        public int sampleLiveRedstoneSignal(@Nullable Level level) {
            if (level != null && blockEntityPos != null
                    && (blockEntityDimension == null || level.dimension().equals(blockEntityDimension))
                    && level.isLoaded(blockEntityPos)) {
                int live = level.getBestNeighborSignal(blockEntityPos);
                this.cachedRedstoneSignal = Math.max(0, Math.min(15, live));
            }
            return this.cachedRedstoneSignal;
        }
    }

    @Nullable
    private SideData frontSide;
    @Nullable
    private SideData backSide;

    /**
     * Preserves legacy single-block bidirectional behavior ONLY for pre-existing saved worlds until
     * re-configured or paired with an opposite-direction block. Newly placed blocks are strictly directional.
     */
    private boolean legacyBidirectional;

    // Client-side mirror of side occupancy so TrackTargetingClient hover validation stays live after merges/removals
    private boolean clientFrontOccupied;
    private boolean clientBackOccupied;

    public static void init() {
        // Forces static registration into EdgePointType.TYPES before world load.
    }

    @Nullable
    public SideData getSide(boolean front) {
        return front ? frontSide : backSide;
    }

    private void setSide(boolean front, @Nullable SideData data) {
        if (front) {
            this.frontSide = data;
            this.clientFrontOccupied = data != null;
        } else {
            this.backSide = data;
            this.clientBackOccupied = data != null;
        }
    }

    public boolean hasSide(boolean front) {
        return getSide(front) != null || (front ? clientFrontOccupied : clientBackOccupied);
    }

    public boolean isDual() {
        return frontSide != null && backSide != null;
    }

    /**
     * Resolves the directional {@link SideData} applicable to a train traversing {@code rawEdge} toward
     * {@code destinationNode} ({@code rawEdge.node2}).
     */
    @Nullable
    public SideData getSideForTravel(TrackNode destinationNode) {
        if (destinationNode == null) {
            return null;
        }
        boolean front = isPrimary(destinationNode);
        SideData side = getSide(front);
        if (side != null) {
            return side;
        }
        if (legacyBidirectional && frontSide != null && backSide == null) {
            return frontSide;
        }
        return null;
    }

    /**
     * Returns whether {@code pos} is bound to the {@code front} ({@code true}) or {@code back} ({@code false})
     * slot, or {@code null} if not bound to this edge point.
     */
    @Nullable
    public Boolean getBoundSideFor(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        if (frontSide != null && pos.equals(frontSide.blockEntityPos)) {
            return Boolean.TRUE;
        }
        if (backSide != null && pos.equals(backSide.blockEntityPos)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * Determines what track plate overlay the {@link TransponderBlockEntity} at {@code pos} should render.
     * Ensures that when both sides are populated, exactly ONE block renders {@link OverlayState#DUAL}
     * while the partner returns {@link OverlayState#SKIP} to prevent z-fighting.
     */
    public OverlayState getOverlayFor(BlockPos pos) {
        if (pos == null) {
            return OverlayState.SKIP;
        }
        boolean isFront = frontSide != null && pos.equals(frontSide.blockEntityPos);
        boolean isBack = backSide != null && pos.equals(backSide.blockEntityPos);
        if (isFront) {
            return backSide != null ? OverlayState.DUAL : OverlayState.SINGLE;
        }
        if (isBack) {
            return frontSide != null ? OverlayState.SKIP : OverlayState.SINGLE;
        }
        return OverlayState.SKIP;
    }

    /**
     * Updates side data from a live {@link TransponderBlockEntity} without modifying any {@code BlockState}.
     */
    public void syncFromBlockEntity(TransponderBlockEntity tbe, boolean frontHint) {
        if (tbe == null) {
            return;
        }
        BlockPos pos = tbe.getBlockPos();
        Boolean existingSide = getBoundSideFor(pos);
        boolean side = existingSide != null ? existingSide : frontHint;
        SideData data = getSide(side);
        boolean changed = false;
        if (data == null) {
            ResourceKey<Level> dim = tbe.getLevel() != null ? tbe.getLevel().dimension() : null;
            data = new SideData(pos, dim);
            setSide(side, data);
            changed = true;
        }
        if (!pos.equals(data.blockEntityPos)) {
            data.blockEntityPos = pos;
            changed = true;
        }
        if (tbe.getLevel() != null) {
            ResourceKey<Level> dim = tbe.getLevel().dimension();
            if (!dim.equals(data.blockEntityDimension)) {
                data.blockEntityDimension = dim;
                changed = true;
            }
        }
        TransponderMode nextMode = tbe.getMode();
        if (data.mode != nextMode) {
            data.mode = nextMode;
            changed = true;
        }
        double nextParam = tbe.getParamValue();
        if (Double.compare(data.paramValue, nextParam) != 0) {
            data.paramValue = nextParam;
            changed = true;
        }
        int nextSignal = Math.max(0, Math.min(15, tbe.getLastRedstoneSignal()));
        if (data.cachedRedstoneSignal != nextSignal) {
            data.cachedRedstoneSignal = nextSignal;
            changed = true;
        }
        if (changed && tbe.getLevel() != null && !tbe.getLevel().isClientSide) {
            Create.RAILWAYS.markTracksDirty();
        }
    }

    /**
     * Client-only helper called from {@link TransponderBlockEntity} sync read so client hover validation
     * ({@link #canCoexistWith}) immediately reflects paired/unpaired state.
     */
    public void syncClientOccupancy(boolean selfFront, OverlayState overlay) {
        if (overlay == OverlayState.DUAL) {
            this.clientFrontOccupied = true;
            this.clientBackOccupied = true;
        } else if (overlay == OverlayState.SINGLE) {
            this.clientFrontOccupied = selfFront;
            this.clientBackOccupied = !selfFront;
        } else {
            // SKIP means partner exists on the other side
            this.clientFrontOccupied = true;
            this.clientBackOccupied = true;
        }
    }

    @Override
    public boolean canMerge() {
        return true;
    }

    @Override
    public boolean canCoexistWith(EdgePointType<?> otherType, boolean front) {
        if (otherType != getType()) {
            return false;
        }
        return !hasSide(front);
    }

    @Override
    public void invalidate(LevelAccessor level) {
        if (frontSide != null && frontSide.blockEntityPos != null) {
            invalidateAt(level, frontSide.blockEntityPos);
        }
        if (backSide != null && backSide.blockEntityPos != null) {
            invalidateAt(level, backSide.blockEntityPos);
        }
    }

    @Override
    public void blockEntityAdded(BlockEntity tile, boolean front) {
        if (tile == null) {
            return;
        }
        ResourceKey<Level> dim = tile.getLevel() != null ? tile.getLevel().dimension() : null;
        SideData data = new SideData(tile.getBlockPos(), dim);
        if (tile instanceof TransponderBlockEntity tbe) {
            data.mode = tbe.getMode();
            data.paramValue = tbe.getParamValue();
            if (tbe.getLevel() != null) {
                data.cachedRedstoneSignal = Math.max(0, Math.min(15, tbe.getLevel().getBestNeighborSignal(tbe.getBlockPos())));
            } else {
                data.cachedRedstoneSignal = tbe.getLastRedstoneSignal();
            }
        }
        setSide(front, data);
        this.legacyBidirectional = false;
        Create.RAILWAYS.markTracksDirty();
        syncUpdateToClientsIfPresent();
    }

    @Override
    public void blockEntityRemoved(BlockPos pos, boolean front) {
        boolean removed = false;
        if (frontSide != null && pos.equals(frontSide.blockEntityPos)) {
            setSide(true, null);
            removed = true;
        }
        if (backSide != null && pos.equals(backSide.blockEntityPos)) {
            setSide(false, null);
            removed = true;
        }
        if (!removed) {
            // Fallback by side flag if pos didn't match due to external move
            if (getSide(front) != null) {
                setSide(front, null);
            }
        }
        this.legacyBidirectional = false;
        if (frontSide == null && backSide == null) {
            removeFromAllGraphs();
        } else {
            Create.RAILWAYS.markTracksDirty();
            syncUpdateToClientsIfPresent();
        }
    }

    private void syncUpdateToClientsIfPresent() {
        if (id == null) {
            return;
        }
        for (TrackGraph graph : Create.RAILWAYS.trackNetworks.values()) {
            if (graph.getPoint(getType(), id) == this) {
                Create.RAILWAYS.sync.pointAdded(graph, this);
                return;
            }
        }
    }

    @Override
    public void read(CompoundTag nbt, HolderLookup.Provider registries, boolean migration, DimensionPalette dimensions) {
        super.read(nbt, registries, migration, dimensions);
        if (migration) {
            return;
        }
        this.frontSide = null;
        this.backSide = null;
        this.legacyBidirectional = false;

        if (nbt.contains("FrontSide") || nbt.contains("BackSide")) {
            if (nbt.contains("FrontSide")) {
                this.frontSide = readSideNbt(nbt.getCompound("FrontSide"), dimensions);
            }
            if (nbt.contains("BackSide")) {
                this.backSide = readSideNbt(nbt.getCompound("BackSide"), dimensions);
            }
            // B-28: Preserve migrated legacy bidirectional flag across subsequent restarts until explicitly paired
            this.legacyBidirectional = nbt.getBoolean("LegacyBidirectional")
                    && (this.frontSide == null || this.backSide == null);
        } else if (nbt.contains("BlockEntityPos")) {
            // Legacy SingleBlockEntityEdgePoint migration
            BlockPos legacyPos = NBTHelper.readBlockPos(nbt, "BlockEntityPos");
            ResourceKey<Level> legacyDim = dimensions.decode(
                    nbt.contains("BlockEntityDimension") ? nbt.getInt("BlockEntityDimension") : -1
            );
            SideData legacy = new SideData(legacyPos, legacyDim);
            legacy.mode = TransponderMode.parseOrDefault(nbt.getString("TransponderMode"), TransponderMode.TSR);
            legacy.paramValue = nbt.contains("ParamValue") ? nbt.getDouble("ParamValue") : legacy.mode.defaultParamValue();
            legacy.cachedRedstoneSignal = Math.max(0, Math.min(15, nbt.getInt("RedstoneSignal")));
            this.frontSide = legacy;
            this.legacyBidirectional = !nbt.contains("Bidirectional") || nbt.getBoolean("Bidirectional");
        }
        this.clientFrontOccupied = this.frontSide != null;
        this.clientBackOccupied = this.backSide != null;
    }

    @Override
    public void write(CompoundTag nbt, HolderLookup.Provider registries, DimensionPalette dimensions) {
        super.write(nbt, registries, dimensions);
        if (frontSide != null) {
            nbt.put("FrontSide", writeSideNbt(frontSide, dimensions));
        }
        if (backSide != null) {
            nbt.put("BackSide", writeSideNbt(backSide, dimensions));
        }
        if (legacyBidirectional) {
            nbt.putBoolean("LegacyBidirectional", true);
        }
    }

    private static CompoundTag writeSideNbt(SideData side, DimensionPalette dimensions) {
        CompoundTag tag = new CompoundTag();
        if (side.blockEntityPos != null) {
            tag.put("BlockEntityPos", NbtUtils.writeBlockPos(side.blockEntityPos));
        }
        if (side.blockEntityDimension != null) {
            tag.putInt("BlockEntityDimension", dimensions.encode(side.blockEntityDimension));
        }
        tag.putString("TransponderMode", side.mode.wireName());
        tag.putDouble("ParamValue", side.paramValue);
        tag.putInt("RedstoneSignal", side.cachedRedstoneSignal);
        return tag;
    }

    private static SideData readSideNbt(CompoundTag tag, DimensionPalette dimensions) {
        BlockPos pos = tag.contains("BlockEntityPos") ? NBTHelper.readBlockPos(tag, "BlockEntityPos") : BlockPos.ZERO;
        ResourceKey<Level> dim = tag.contains("BlockEntityDimension")
                ? dimensions.decode(tag.getInt("BlockEntityDimension"))
                : null;
        SideData side = new SideData(pos, dim);
        side.mode = TransponderMode.parseOrDefault(tag.getString("TransponderMode"), TransponderMode.TSR);
        side.paramValue = tag.contains("ParamValue") ? tag.getDouble("ParamValue") : side.mode.defaultParamValue();
        side.cachedRedstoneSignal = Math.max(0, Math.min(15, tag.getInt("RedstoneSignal")));
        return side;
    }

    @Override
    public void read(FriendlyByteBuf buffer, DimensionPalette dimensions) {
        super.read(buffer, dimensions);
        this.frontSide = buffer.readBoolean() ? readSideBuf(buffer, dimensions) : null;
        this.backSide = buffer.readBoolean() ? readSideBuf(buffer, dimensions) : null;
        this.legacyBidirectional = false;
        this.clientFrontOccupied = this.frontSide != null;
        this.clientBackOccupied = this.backSide != null;
    }

    @Override
    public void write(FriendlyByteBuf buffer, DimensionPalette dimensions) {
        super.write(buffer, dimensions);
        buffer.writeBoolean(this.frontSide != null);
        if (this.frontSide != null) {
            writeSideBuf(buffer, this.frontSide, dimensions);
        }
        buffer.writeBoolean(this.backSide != null);
        if (this.backSide != null) {
            writeSideBuf(buffer, this.backSide, dimensions);
        }
    }

    private static void writeSideBuf(FriendlyByteBuf buffer, SideData side, DimensionPalette dimensions) {
        buffer.writeBlockPos(side.blockEntityPos != null ? side.blockEntityPos : BlockPos.ZERO);
        buffer.writeVarInt(side.blockEntityDimension != null ? dimensions.encode(side.blockEntityDimension) : -1);
        buffer.writeUtf(side.mode.wireName(), 32);
        buffer.writeDouble(side.paramValue);
        buffer.writeVarInt(side.cachedRedstoneSignal);
    }

    private static SideData readSideBuf(FriendlyByteBuf buffer, DimensionPalette dimensions) {
        BlockPos pos = buffer.readBlockPos();
        int dimId = buffer.readVarInt();
        ResourceKey<Level> dim = dimId >= 0 ? dimensions.decode(dimId) : null;
        SideData side = new SideData(pos, dim);
        side.mode = TransponderMode.parseOrDefault(buffer.readUtf(32), TransponderMode.TSR);
        side.paramValue = buffer.readDouble();
        side.cachedRedstoneSignal = Math.max(0, Math.min(15, buffer.readVarInt()));
        return side;
    }
}
