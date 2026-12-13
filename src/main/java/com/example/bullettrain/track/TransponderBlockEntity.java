package com.example.bullettrain.track;

import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.content.trains.track.TrackTargetingBehaviour;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Track-bound ATC/ATO Transponder BlockEntity using Create's {@link TrackTargetingBehaviour}.
 *
 * <p>Syncs configuration ({@link TransponderMode}, {@code paramValue}, {@code bidirectional}, and live
 * Redstone signal strength) directly into its {@link TransponderEdgePoint} on the {@code TrackGraph}
 * without writing any {@code BlockState} during motion.
 */
public class TransponderBlockEntity extends SmartBlockEntity implements IHaveGoggleInformation {
    public TrackTargetingBehaviour<TransponderEdgePoint> edgePoint;

    private TransponderMode mode = TransponderMode.TSR;
    private double paramValue = TransponderMode.TSR.defaultParamValue();
    private boolean bidirectional = true;
    private int lastRedstoneSignal;

    public TransponderBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        this.edgePoint = new TrackTargetingBehaviour<>(this, TransponderEdgePoint.TYPE);
        behaviours.add(this.edgePoint);
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide) {
            return;
        }
        int sig = level.getBestNeighborSignal(worldPosition);
        if (sig != this.lastRedstoneSignal) {
            this.lastRedstoneSignal = sig;
            pushToEdgePoint();
        } else {
            TransponderEdgePoint ep = edgePoint != null ? edgePoint.getEdgePoint() : null;
            if (ep != null && (ep.getMode() != this.mode || Math.abs(ep.getParamValue() - this.paramValue) > 1.0e-6
                    || ep.getCachedRedstoneSignal() != sig)) {
                pushToEdgePoint();
            }
        }
    }

    public TransponderMode getMode() {
        return mode;
    }

    public double getParamValue() {
        return paramValue;
    }

    public boolean isBidirectional() {
        return bidirectional;
    }

    public int getLastRedstoneSignal() {
        return lastRedstoneSignal;
    }

    public void configure(TransponderMode mode, double paramValue, boolean bidirectional) {
        this.mode = mode == null ? TransponderMode.TSR : mode;
        this.paramValue = Double.isFinite(paramValue) ? paramValue : this.mode.defaultParamValue();
        this.bidirectional = bidirectional;
        if (level != null) {
            this.lastRedstoneSignal = level.getBestNeighborSignal(worldPosition);
        }
        pushToEdgePoint();
        notifyUpdate();
    }

    public TransponderMode cycleMode() {
        TransponderMode next = this.mode.next();
        configure(next, next.defaultParamValue(), this.bidirectional);
        return next;
    }

    public void pushToEdgePoint() {
        TransponderEdgePoint ep = edgePoint != null ? edgePoint.getEdgePoint() : null;
        if (ep != null) {
            ep.setMode(this.mode);
            ep.setParamValue(this.paramValue);
            ep.setBidirectional(this.bidirectional);
            ep.setCachedRedstoneSignal(this.lastRedstoneSignal);
        }
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putString("Mode", this.mode.wireName());
        tag.putDouble("ParamValue", this.paramValue);
        tag.putBoolean("Bidirectional", this.bidirectional);
        tag.putInt("RedstoneSignal", this.lastRedstoneSignal);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        this.mode = TransponderMode.parseOrDefault(tag.getString("Mode"), TransponderMode.TSR);
        this.paramValue = tag.contains("ParamValue") ? tag.getDouble("ParamValue") : this.mode.defaultParamValue();
        this.bidirectional = !tag.contains("Bidirectional") || tag.getBoolean("Bidirectional");
        this.lastRedstoneSignal = tag.getInt("RedstoneSignal");
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        String detail = switch (mode) {
            case TSR -> String.format(Locale.ROOT, "TSR %.1f b/s", paramValue);
            case DEAD_SECTION_NOTICE -> String.format(Locale.ROOT, "Dead Section Notice (%.0f b)", paramValue);
            case ATO_STOP_PASS -> lastRedstoneSignal > 0 ? "ATO PASS (Redstone ON)" : "ATO STOP (Redstone OFF)";
            case GRADE_WARNING -> String.format(Locale.ROOT, "Grade Warning (%.1f%%)", paramValue);
        };
        tooltip.add(Component.literal("    ATC/ATO Transponder: " + detail).withStyle(ChatFormatting.GOLD));
        return true;
    }
}
