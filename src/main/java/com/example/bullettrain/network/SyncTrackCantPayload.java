package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.TrackEdgeKey;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -&gt; Client sync payload carrying full or incremental 1-hop {@link CantEdgeConfig} updates.
 */
public record SyncTrackCantPayload(
        boolean fullReplace,
        @Nullable ResourceLocation replaceDimension,
        Map<TrackEdgeKey, CantEdgeConfig> entries
) implements CustomPacketPayload {

    public static final Type<SyncTrackCantPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "sync_track_cant")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncTrackCantPayload> STREAM_CODEC =
            StreamCodec.of(SyncTrackCantPayload::encode, SyncTrackCantPayload::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void encode(RegistryFriendlyByteBuf buf, SyncTrackCantPayload payload) {
        buf.writeBoolean(payload.fullReplace);
        buf.writeBoolean(payload.replaceDimension != null);
        if (payload.replaceDimension != null) {
            buf.writeResourceLocation(payload.replaceDimension);
        }
        buf.writeVarInt(payload.entries.size());
        for (Map.Entry<TrackEdgeKey, CantEdgeConfig> e : payload.entries.entrySet()) {
            e.getKey().write(buf);
            boolean present = e.getValue() != null;
            buf.writeBoolean(present);
            if (present) {
                e.getValue().write(buf);
            }
        }
    }

    private static SyncTrackCantPayload decode(RegistryFriendlyByteBuf buf) {
        boolean fullReplace = buf.readBoolean();
        ResourceLocation replaceDim = buf.readBoolean() ? buf.readResourceLocation() : null;
        int count = buf.readVarInt();
        Map<TrackEdgeKey, CantEdgeConfig> map = new LinkedHashMap<>(Math.max(1, count));
        for (int i = 0; i < count; i++) {
            TrackEdgeKey key = TrackEdgeKey.read(buf);
            boolean present = buf.readBoolean();
            CantEdgeConfig cfg = present ? CantEdgeConfig.read(buf) : null;
            map.put(key, cfg);
        }
        return new SyncTrackCantPayload(fullReplace, replaceDim, map);
    }
}
