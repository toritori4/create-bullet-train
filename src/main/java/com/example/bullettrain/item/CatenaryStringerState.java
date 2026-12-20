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
    public static final int MIN_WIRE_HEIGHT = 503;
    public static final int DEFAULT_WIRE_HEIGHT = 638;
    public static final int MAX_WIRE_HEIGHT = 1038;

    /**
     * Exact CEE 1.1.4 {@code CatenaryHolderBlock} real wire-node height presets (Stage 3D-2 Pre-Polish §5).
     *
     * <p>Combines integer holder placement height with CEE's {@code Style.LOW (+0.03125 b)} and
     * {@code Style.STANDARD (+1.375 b)} wire nodes across the {@code +5.03 b .. +10.38 b} band
     * (12 steps, supporting standard, high-roof, and double-decker rolling stock).
     * Legacy integer values {@code 5 / 6 / 7} decode transparently to {@code +5.38 / +6.38 / +7.38 b}.
     */
    public enum WireHeightPreset {
        H503_LOW(503, 5, true, 5.03125, "+5.03", "gui.bullet_train.stringer.height_label.503"),
        H538_STD(538, 4, false, 5.375, "+5.38", "gui.bullet_train.stringer.height_label.538"),
        H603_LOW(603, 6, true, 6.03125, "+6.03", "gui.bullet_train.stringer.height_label.603"),
        H638_STD(638, 5, false, 6.375, "+6.38", "gui.bullet_train.stringer.height_label.638"),
        H703_LOW(703, 7, true, 7.03125, "+7.03", "gui.bullet_train.stringer.height_label.703"),
        H738_STD(738, 6, false, 7.375, "+7.38", "gui.bullet_train.stringer.height_label.738"),
        H803_LOW(803, 8, true, 8.03125, "+8.03", "gui.bullet_train.stringer.height_label.803"),
        H838_STD(838, 7, false, 8.375, "+8.38", "gui.bullet_train.stringer.height_label.838"),
        H903_LOW(903, 9, true, 9.03125, "+9.03", "gui.bullet_train.stringer.height_label.903"),
        H938_STD(938, 8, false, 9.375, "+9.38", "gui.bullet_train.stringer.height_label.938"),
        H1003_LOW(1003, 10, true, 10.03125, "+10.03", "gui.bullet_train.stringer.height_label.1003"),
        H1038_STD(1038, 9, false, 10.375, "+10.38", "gui.bullet_train.stringer.height_label.1038");

        private final int encodedValue;
        private final int holderBlockYOffset;
        private final boolean lowStyle;
        private final double wireHeightBlocks;
        private final String formattedMeters;
        private final String styleTranslationKey;

        WireHeightPreset(
                int encodedValue,
                int holderBlockYOffset,
                boolean lowStyle,
                double wireHeightBlocks,
                String formattedMeters,
                String styleTranslationKey
        ) {
            this.encodedValue = encodedValue;
            this.holderBlockYOffset = holderBlockYOffset;
            this.lowStyle = lowStyle;
            this.wireHeightBlocks = wireHeightBlocks;
            this.formattedMeters = formattedMeters;
            this.styleTranslationKey = styleTranslationKey;
        }

        public int encodedValue() {
            return encodedValue;
        }

        public int holderBlockYOffset() {
            return holderBlockYOffset;
        }

        public boolean isLowStyle() {
            return lowStyle;
        }

        public double wireHeightBlocks() {
            return wireHeightBlocks;
        }

        public String formattedMeters() {
            return formattedMeters;
        }

        public String styleTranslationKey() {
            return styleTranslationKey;
        }

        public WireHeightPreset step(int delta) {
            WireHeightPreset[] all = values();
            int nextIdx = Mth.clamp(this.ordinal() + delta, 0, all.length - 1);
            return all[nextIdx];
        }

        public static WireHeightPreset fromEncoded(int raw) {
            // Legacy Stage 3B integer values (5, 6, 7) -> matching Standard heights
            if (raw <= 5) {
                return H538_STD;
            }
            if (raw == 6) {
                return H638_STD;
            }
            if (raw == 7) {
                return H738_STD;
            }
            WireHeightPreset best = H638_STD;
            int bestDiff = Integer.MAX_VALUE;
            for (WireHeightPreset p : values()) {
                int diff = Math.abs(p.encodedValue - raw);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = p;
                }
            }
            return best;
        }
    }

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
        wireHeightOffset = WireHeightPreset.fromEncoded(wireHeightOffset).encodedValue();
        if (startAnchor == null) {
            startAnchor = Optional.empty();
        }
        if (endAnchor == null) {
            endAnchor = Optional.empty();
        }
    }

    public WireHeightPreset heightPreset() {
        return WireHeightPreset.fromEncoded(wireHeightOffset);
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
