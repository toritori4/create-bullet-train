package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * Server-to-client tentative catenary deployment preview payload for Catnip {@code Outliner} rendering
 * and material-cost HUD display (zero BlockState mutations).
 */
public record SyncCatenaryPreviewPayload(
        ResourceLocation dimension,
        boolean active,
        boolean valid,
        boolean startOnly,
        BlockPos startMarkerPos,
        String statusMessage,
        double totalLengthBlocks,
        List<BlockPos> newHolders,
        List<BlockPos> reusedHolders,
        List<WireSegment> spans,
        Optional<WireSegment> airSectionGap,
        List<BlockPos> supportBlocks,
        int requiredHolders,
        int availableHolders,
        int requiredCopperWires,
        int availableCopperWires,
        int requiredSupports,
        int availableSupports
) implements CustomPacketPayload {

    public record WireSegment(Vec3 start, Vec3 end) {
        public static final StreamCodec<ByteBuf, WireSegment> STREAM_CODEC = new StreamCodec<>() {
            @Override
            public WireSegment decode(ByteBuf buf) {
                return new WireSegment(
                        new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
                        new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())
                );
            }

            @Override
            public void encode(ByteBuf buf, WireSegment value) {
                buf.writeDouble(value.start().x);
                buf.writeDouble(value.start().y);
                buf.writeDouble(value.start().z);
                buf.writeDouble(value.end().x);
                buf.writeDouble(value.end().y);
                buf.writeDouble(value.end().z);
            }
        };
    }

    public static final Type<SyncCatenaryPreviewPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "sync_catenary_preview"));

    public static final StreamCodec<ByteBuf, SyncCatenaryPreviewPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public SyncCatenaryPreviewPayload decode(ByteBuf buf) {
            ResourceLocation dim = ResourceLocation.STREAM_CODEC.decode(buf);
            boolean active = buf.readBoolean();
            boolean valid = buf.readBoolean();
            boolean startOnly = buf.readBoolean();
            BlockPos startPos = BlockPos.STREAM_CODEC.decode(buf);
            String msg = ByteBufCodecs.STRING_UTF8.decode(buf);
            double len = buf.readDouble();
            List<BlockPos> newHolders = decodePosList(buf);
            List<BlockPos> reusedHolders = decodePosList(buf);
            int spanCount = ByteBufCodecs.VAR_INT.decode(buf);
            List<WireSegment> spans = new ArrayList<>(spanCount);
            for (int i = 0; i < spanCount; i++) {
                spans.add(WireSegment.STREAM_CODEC.decode(buf));
            }
            Optional<WireSegment> airGap = buf.readBoolean()
                    ? Optional.of(WireSegment.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            List<BlockPos> supports = decodePosList(buf);
            int reqH = ByteBufCodecs.VAR_INT.decode(buf);
            int avH = ByteBufCodecs.VAR_INT.decode(buf);
            int reqW = ByteBufCodecs.VAR_INT.decode(buf);
            int avW = ByteBufCodecs.VAR_INT.decode(buf);
            int reqS = ByteBufCodecs.VAR_INT.decode(buf);
            int avS = ByteBufCodecs.VAR_INT.decode(buf);
            return new SyncCatenaryPreviewPayload(
                    dim, active, valid, startOnly, startPos, msg, len,
                    newHolders, reusedHolders, spans, airGap, supports,
                    reqH, avH, reqW, avW, reqS, avS
            );
        }

        @Override
        public void encode(ByteBuf buf, SyncCatenaryPreviewPayload v) {
            ResourceLocation.STREAM_CODEC.encode(buf, v.dimension() != null ? v.dimension() : ResourceLocation.withDefaultNamespace("overworld"));
            buf.writeBoolean(v.active());
            buf.writeBoolean(v.valid());
            buf.writeBoolean(v.startOnly());
            BlockPos.STREAM_CODEC.encode(buf, v.startMarkerPos());
            ByteBufCodecs.STRING_UTF8.encode(buf, v.statusMessage() != null ? v.statusMessage() : "");
            buf.writeDouble(v.totalLengthBlocks());
            encodePosList(buf, v.newHolders());
            encodePosList(buf, v.reusedHolders());
            ByteBufCodecs.VAR_INT.encode(buf, v.spans().size());
            for (WireSegment seg : v.spans()) {
                WireSegment.STREAM_CODEC.encode(buf, seg);
            }
            buf.writeBoolean(v.airSectionGap().isPresent());
            v.airSectionGap().ifPresent(g -> WireSegment.STREAM_CODEC.encode(buf, g));
            encodePosList(buf, v.supportBlocks());
            ByteBufCodecs.VAR_INT.encode(buf, v.requiredHolders());
            ByteBufCodecs.VAR_INT.encode(buf, v.availableHolders());
            ByteBufCodecs.VAR_INT.encode(buf, v.requiredCopperWires());
            ByteBufCodecs.VAR_INT.encode(buf, v.availableCopperWires());
            ByteBufCodecs.VAR_INT.encode(buf, v.requiredSupports());
            ByteBufCodecs.VAR_INT.encode(buf, v.availableSupports());
        }

        private List<BlockPos> decodePosList(ByteBuf buf) {
            int n = ByteBufCodecs.VAR_INT.decode(buf);
            List<BlockPos> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                list.add(BlockPos.STREAM_CODEC.decode(buf));
            }
            return list;
        }

        private void encodePosList(ByteBuf buf, List<BlockPos> list) {
            ByteBufCodecs.VAR_INT.encode(buf, list.size());
            for (BlockPos p : list) {
                BlockPos.STREAM_CODEC.encode(buf, p);
            }
        }
    };

    public static SyncCatenaryPreviewPayload cleared(ResourceLocation dimension, boolean hasStartOnly, BlockPos startPos) {
        return new SyncCatenaryPreviewPayload(
                dimension, hasStartOnly, false, hasStartOnly, startPos != null ? startPos : BlockPos.ZERO,
                "", 0.0, List.of(), List.of(), List.of(), Optional.empty(), List.of(),
                0, 0, 0, 0, 0, 0
        );
    }

    public static SyncCatenaryPreviewPayload invalid(ResourceLocation dimension, String code, String message) {
        return new SyncCatenaryPreviewPayload(
                dimension, true, false, false, BlockPos.ZERO,
                code + ": " + message, 0.0, List.of(), List.of(), List.of(), Optional.empty(), List.of(),
                0, 0, 0, 0, 0, 0
        );
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
