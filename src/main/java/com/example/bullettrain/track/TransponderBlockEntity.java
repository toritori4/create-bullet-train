package com.example.bullettrain.track;

import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.content.trains.track.BezierTrackPointLocation;
import com.simibubi.create.content.trains.track.TrackTargetingBehaviour;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Track-bound ATC/ATO Transponder BlockEntity using Create's {@link TrackTargetingBehaviour}.
 *
 * <p>Syncs per-direction configuration ({@link TransponderMode}, {@code paramValue}, and live
 * Redstone signal strength) directly into its side slot of {@link TransponderEdgePoint} on the
 * {@code TrackGraph}, and syncs {@link TransponderEdgePoint.OverlayState} ({@code SINGLE}/{@code DUAL}/{@code SKIP})
 * to the client for persistent on-track plate rendering without writing any {@code BlockState} during motion.
 */
public class TransponderBlockEntity extends SmartBlockEntity implements IHaveGoggleInformation {
    public TrackTargetingBehaviour<TransponderEdgePoint> edgePoint;

    private TransponderMode mode = TransponderMode.TSR;
    private double paramValue = TransponderMode.TSR.defaultParamValue();
    private int lastRedstoneSignal;
    private TransponderEdgePoint.OverlayState overlayState = TransponderEdgePoint.OverlayState.SINGLE;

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
        boolean redstoneChanged = sig != this.lastRedstoneSignal;
        if (redstoneChanged) {
            this.lastRedstoneSignal = sig;
        }

        TransponderEdgePoint ep = edgePoint != null ? edgePoint.getEdgePoint() : null;
        if (ep == null) {
            setOverlayState(TransponderEdgePoint.OverlayState.SINGLE);
            return;
        }

        boolean frontHint = isTargetFront();
        Boolean boundSide = ep.getBoundSideFor(worldPosition);
        TransponderEdgePoint.SideData currentSide = ep.getSide(boundSide != null ? boundSide : frontHint);
        if (redstoneChanged
                || currentSide == null
                || currentSide.mode != this.mode
                || Math.abs(currentSide.paramValue - this.paramValue) > 1.0e-6
                || currentSide.cachedRedstoneSignal != this.lastRedstoneSignal) {
            ep.syncFromBlockEntity(this, frontHint);
        }

        TransponderEdgePoint.OverlayState nextOverlay = ep.getOverlayFor(worldPosition);
        setOverlayState(nextOverlay);
    }

    public boolean isTargetFront() {
        return edgePoint == null || edgePoint.getTargetDirection() == Direction.AxisDirection.POSITIVE;
    }

    public TransponderMode getMode() {
        return mode;
    }

    public double getParamValue() {
        return paramValue;
    }

    public int getLastRedstoneSignal() {
        return lastRedstoneSignal;
    }

    public TransponderEdgePoint.OverlayState getOverlayState() {
        return overlayState;
    }

    private void setOverlayState(TransponderEdgePoint.OverlayState next) {
        if (next == null || next == this.overlayState) {
            return;
        }
        this.overlayState = next;
        notifyUpdate();
    }

    public void configure(TransponderMode mode, double paramValue) {
        this.mode = mode == null ? TransponderMode.TSR : mode;
        this.paramValue = Double.isFinite(paramValue) ? paramValue : this.mode.defaultParamValue();
        if (level != null) {
            this.lastRedstoneSignal = level.getBestNeighborSignal(worldPosition);
        }
        pushToEdgePoint();
        notifyUpdate();
    }

    /**
     * Backwards-compatible overload retained for callers passing the legacy bidirectional flag.
     */
    public void configure(TransponderMode mode, double paramValue, boolean ignoredLegacyBidirectional) {
        configure(mode, paramValue);
    }

    public TransponderMode cycleMode() {
        TransponderMode next = this.mode.next();
        configure(next, next.defaultParamValue());
        return next;
    }

    public void pushToEdgePoint() {
        TransponderEdgePoint ep = edgePoint != null ? edgePoint.getEdgePoint() : null;
        if (ep != null) {
            ep.syncFromBlockEntity(this, isTargetFront());
            setOverlayState(ep.getOverlayFor(worldPosition));
        }
    }

    @Override
    protected AABB createRenderBoundingBox() {
        if (edgePoint == null) {
            return super.createRenderBoundingBox();
        }
        BlockPos trackPos = edgePoint.getGlobalPosition();
        AABB box = new AABB(Vec3.atLowerCornerOf(worldPosition), Vec3.atLowerCornerOf(trackPos));
        BezierTrackPointLocation bezier = edgePoint.getTargetBezier();
        if (bezier != null && bezier.curveTarget() != null) {
            box = box.minmax(new AABB(bezier.curveTarget()));
        }
        return box.inflate(2.5);
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putString("Mode", this.mode.wireName());
        tag.putDouble("ParamValue", this.paramValue);
        tag.putInt("RedstoneSignal", this.lastRedstoneSignal);
        tag.putString("Overlay", this.overlayState.name());
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        this.mode = TransponderMode.parseOrDefault(tag.getString("Mode"), TransponderMode.TSR);
        this.paramValue = tag.contains("ParamValue") ? tag.getDouble("ParamValue") : this.mode.defaultParamValue();
        this.lastRedstoneSignal = tag.getInt("RedstoneSignal");
        this.overlayState = parseOverlayState(tag.getString("Overlay"));
        invalidateRenderBoundingBox();

        if (clientPacket && level != null && level.isClientSide && edgePoint != null) {
            TransponderEdgePoint ep = edgePoint.getEdgePoint();
            if (ep != null) {
                ep.syncClientOccupancy(isTargetFront(), this.overlayState);
            }
        }
    }

    private static TransponderEdgePoint.OverlayState parseOverlayState(String raw) {
        if (raw == null || raw.isBlank()) {
            return TransponderEdgePoint.OverlayState.SINGLE;
        }
        try {
            return TransponderEdgePoint.OverlayState.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return TransponderEdgePoint.OverlayState.SINGLE;
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        Component detail = switch (mode) {
            case TSR -> paramValue <= 0.0
                    ? Component.translatable("tooltip.bullet_train.transponder.mode.tsr_clear")
                    : Component.translatable(
                            "tooltip.bullet_train.transponder.mode.tsr",
                            String.format(Locale.ROOT, "%.1f", paramValue));
            case TSR_CLEAR -> Component.translatable("tooltip.bullet_train.transponder.mode.tsr_clear");
            case DEAD_SECTION_NOTICE -> Component.translatable(
                    "tooltip.bullet_train.transponder.mode.dead_section",
                    String.format(Locale.ROOT, "%.0f", paramValue));
            case ATO_STOP_PASS -> Component.translatable(
                    lastRedstoneSignal > 0
                            ? "tooltip.bullet_train.transponder.mode.ato_pass"
                            : "tooltip.bullet_train.transponder.mode.ato_stop");
            case GRADE_WARNING -> Component.translatable(
                    "tooltip.bullet_train.transponder.mode.grade_warning",
                    String.format(Locale.ROOT, "%.1f", paramValue));
        };
        tooltip.add(Component.literal("    ")
                .append(Component.translatable("tooltip.bullet_train.transponder.header", detail))
                .withStyle(ChatFormatting.GOLD));
        boolean paired = overlayState != TransponderEdgePoint.OverlayState.SINGLE;
        tooltip.add(Component.literal("    ")
                .append(Component.translatable(paired
                        ? "tooltip.bullet_train.transponder.link_pair"
                        : "tooltip.bullet_train.transponder.link_single"))
                .withStyle(paired ? ChatFormatting.AQUA : ChatFormatting.GRAY));
        return true;
    }
}
