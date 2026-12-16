package com.example.bullettrain.item;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.Locale;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.phys.Vec3;

/**
 * Immutable DataComponent payload persisted on {@code bullet_train:catenary_stringer} ItemStacks
 * (Phase 3 Stage 3B Probe Report §3.1).
 */
public record CatenaryStringerState(
        ConnectionMode connectionMode,
        SupportMode supportMode,
        int wireHeightOffset,
        Optional<AnchorSelection> startAnchor,
        Optional<AnchorSelection> endAnchor
) {
    public static final int MIN_WIRE_HEIGHT = 5;
    public static final int DEFAULT_WIRE_HEIGHT = 6;
    public static final int MAX_WIRE_HEIGHT = 7;

    public static final CatenaryStringerState DEFAULT = new CatenaryStringerState(
            ConnectionMode.NORMAL,
            SupportMode.AUTO_TUNNEL,
            DEFAULT_WIRE_HEIGHT,
            Optional.empty(),
            Optional.empty()
    );

    public CatenaryStringerState {
        if (connectionMode == null) {
            connectionMode = ConnectionMode.NORMAL;
        }
        if (supportMode == null) {
            supportMode = SupportMode.AUTO_TUNNEL;
        }
        wireHeightOffset = Mth.clamp(wireHeightOffset, MIN_WIRE_HEIGHT, MAX_WIRE_HEIGHT);
        if (startAnchor == null) {
            startAnchor = Optional.empty();
        }
        if (endAnchor == null) {
            endAnchor = Optional.empty();
        }
    }

    public enum ConnectionMode implements StringRepresentable {
        NORMAL("normal"),
        AIR_SECTION("air_section");

        public static final Codec<ConnectionMode> CODEC = StringRepresentable.fromEnum(ConnectionMode::values);
        public static final StreamCodec<ByteBuf, ConnectionMode> STREAM_CODEC = ByteBufCodecs.VAR_INT.map(
                idx -> values()[Math.floorMod(idx, values().length)],
                Enum::ordinal
        );

        private final String serializedName;

        ConnectionMode(String serializedName) {
            this.serializedName = serializedName;
        }

        @Override
        public String getSerializedName() {
            return serializedName;
        }

        public static ConnectionMode parse(@Nullable String raw) {
            if (raw == null) {
                return NORMAL;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "air_section", "airsection", "air" -> AIR_SECTION;
                default -> NORMAL;
            };
        }
    }

    public enum SupportMode implements StringRepresentable {
        AUTO_TUNNEL("auto_tunnel"),
        SINGLE_MAST("single_mast"),
        HOLDER_ONLY("holder_only");

        public static final Codec<SupportMode> CODEC = StringRepresentable.fromEnum(SupportMode::values);
        public static final StreamCodec<ByteBuf, SupportMode> STREAM_CODEC = ByteBufCodecs.VAR_INT.map(
                idx -> values()[Math.floorMod(idx, values().length)],
                Enum::ordinal
        );

        private final String serializedName;

        SupportMode(String serializedName) {
            this.serializedName = serializedName;
        }

        @Override
        public String getSerializedName() {
            return serializedName;
        }

        public static SupportMode parse(@Nullable String raw) {
            if (raw == null) {
                return AUTO_TUNNEL;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "single_mast", "singlemast", "mast" -> SINGLE_MAST;
                case "holder_only", "holderonly", "holder" -> HOLDER_ONLY;
                default -> AUTO_TUNNEL;
            };
        }
    }

    public record AnchorSelection(
            ResourceLocation dimension,
            BlockPos anchorPos,
            Optional<BlockPos> curveTarget,
            int curveSegment,
            Optional<BlockPos> existingHolderPos,
            double hitX,
            double hitY,
            double hitZ
    ) {
        public static final Codec<AnchorSelection> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("dimension").forGetter(AnchorSelection::dimension),
                BlockPos.CODEC.fieldOf("anchor_pos").forGetter(AnchorSelection::anchorPos),
                BlockPos.CODEC.optionalFieldOf("curve_target").forGetter(AnchorSelection::curveTarget),
                Codec.INT.optionalFieldOf("curve_segment", 0).forGetter(AnchorSelection::curveSegment),
                BlockPos.CODEC.optionalFieldOf("existing_holder_pos").forGetter(AnchorSelection::existingHolderPos),
                Codec.DOUBLE.fieldOf("hit_x").forGetter(AnchorSelection::hitX),
                Codec.DOUBLE.fieldOf("hit_y").forGetter(AnchorSelection::hitY),
                Codec.DOUBLE.fieldOf("hit_z").forGetter(AnchorSelection::hitZ)
        ).apply(instance, AnchorSelection::new));

        public static final StreamCodec<ByteBuf, AnchorSelection> STREAM_CODEC = new StreamCodec<>() {
            @Override
            public AnchorSelection decode(ByteBuf buf) {
                ResourceLocation dim = ResourceLocation.STREAM_CODEC.decode(buf);
                BlockPos anchor = BlockPos.STREAM_CODEC.decode(buf);
                boolean hasCurve = buf.readBoolean();
                Optional<BlockPos> curve = hasCurve ? Optional.of(BlockPos.STREAM_CODEC.decode(buf)) : Optional.empty();
                int seg = ByteBufCodecs.VAR_INT.decode(buf);
                boolean hasHolder = buf.readBoolean();
                Optional<BlockPos> holder = hasHolder ? Optional.of(BlockPos.STREAM_CODEC.decode(buf)) : Optional.empty();
                double hx = buf.readDouble();
                double hy = buf.readDouble();
                double hz = buf.readDouble();
                return new AnchorSelection(dim, anchor, curve, seg, holder, hx, hy, hz);
            }

            @Override
            public void encode(ByteBuf buf, AnchorSelection value) {
                ResourceLocation.STREAM_CODEC.encode(buf, value.dimension());
                BlockPos.STREAM_CODEC.encode(buf, value.anchorPos());
                buf.writeBoolean(value.curveTarget().isPresent());
                value.curveTarget().ifPresent(p -> BlockPos.STREAM_CODEC.encode(buf, p));
                ByteBufCodecs.VAR_INT.encode(buf, value.curveSegment());
                buf.writeBoolean(value.existingHolderPos().isPresent());
                value.existingHolderPos().ifPresent(p -> BlockPos.STREAM_CODEC.encode(buf, p));
                buf.writeDouble(value.hitX());
                buf.writeDouble(value.hitY());
                buf.writeDouble(value.hitZ());
            }
        };

        public boolean isBezier() {
            return curveTarget.isPresent();
        }

        public Vec3 hitPos() {
            return new Vec3(hitX, hitY, hitZ);
        }

        public static AnchorSelection trackBlock(ResourceLocation dim, BlockPos pos, Vec3 hit) {
            return new AnchorSelection(dim, pos.immutable(), Optional.empty(), 0, Optional.empty(), hit.x, hit.y, hit.z);
        }

        public static AnchorSelection bezierPoint(ResourceLocation dim, BlockPos bePos, BlockPos curveTarget, int segment, Vec3 hit) {
            return new AnchorSelection(dim, bePos.immutable(), Optional.of(curveTarget.immutable()), segment, Optional.empty(), hit.x, hit.y, hit.z);
        }

        public static AnchorSelection existingHolder(ResourceLocation dim, BlockPos holderPos, Vec3 hit) {
            return new AnchorSelection(dim, holderPos.immutable(), Optional.empty(), 0, Optional.of(holderPos.immutable()), hit.x, hit.y, hit.z);
        }
    }

    public static final Codec<CatenaryStringerState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            ConnectionMode.CODEC.optionalFieldOf("connection_mode", ConnectionMode.NORMAL).forGetter(CatenaryStringerState::connectionMode),
            SupportMode.CODEC.optionalFieldOf("support_mode", SupportMode.AUTO_TUNNEL).forGetter(CatenaryStringerState::supportMode),
            Codec.INT.optionalFieldOf("wire_height_offset", DEFAULT_WIRE_HEIGHT).forGetter(CatenaryStringerState::wireHeightOffset),
            AnchorSelection.CODEC.optionalFieldOf("start_anchor").forGetter(CatenaryStringerState::startAnchor),
            AnchorSelection.CODEC.optionalFieldOf("end_anchor").forGetter(CatenaryStringerState::endAnchor)
    ).apply(instance, CatenaryStringerState::new));

    public static final StreamCodec<ByteBuf, CatenaryStringerState> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public CatenaryStringerState decode(ByteBuf buf) {
            ConnectionMode conn = ConnectionMode.STREAM_CODEC.decode(buf);
            SupportMode sup = SupportMode.STREAM_CODEC.decode(buf);
            int height = ByteBufCodecs.VAR_INT.decode(buf);
            Optional<AnchorSelection> start = buf.readBoolean()
                    ? Optional.of(AnchorSelection.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            Optional<AnchorSelection> end = buf.readBoolean()
                    ? Optional.of(AnchorSelection.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            return new CatenaryStringerState(conn, sup, height, start, end);
        }

        @Override
        public void encode(ByteBuf buf, CatenaryStringerState value) {
            ConnectionMode.STREAM_CODEC.encode(buf, value.connectionMode());
            SupportMode.STREAM_CODEC.encode(buf, value.supportMode());
            ByteBufCodecs.VAR_INT.encode(buf, value.wireHeightOffset());
            buf.writeBoolean(value.startAnchor().isPresent());
            value.startAnchor().ifPresent(a -> AnchorSelection.STREAM_CODEC.encode(buf, a));
            buf.writeBoolean(value.endAnchor().isPresent());
            value.endAnchor().ifPresent(a -> AnchorSelection.STREAM_CODEC.encode(buf, a));
        }
    };

    public CatenaryStringerState withSettings(ConnectionMode conn, SupportMode sup, int height) {
        return new CatenaryStringerState(conn, sup, height, startAnchor, endAnchor);
    }

    public CatenaryStringerState withStart(AnchorSelection start) {
        return new CatenaryStringerState(connectionMode, supportMode, wireHeightOffset, Optional.of(start), Optional.empty());
    }

    public CatenaryStringerState withEnd(AnchorSelection end) {
        return new CatenaryStringerState(connectionMode, supportMode, wireHeightOffset, startAnchor, Optional.of(end));
    }

    public CatenaryStringerState clearSelection() {
        return new CatenaryStringerState(connectionMode, supportMode, wireHeightOffset, Optional.empty(), Optional.empty());
    }

    public boolean hasSelection() {
        return startAnchor.isPresent() || endAnchor.isPresent();
    }

    public boolean hasPreviewPair() {
        return startAnchor.isPresent() && endAnchor.isPresent();
    }
}
