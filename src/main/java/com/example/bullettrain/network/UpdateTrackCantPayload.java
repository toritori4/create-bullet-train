package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.TrackEdgeKey;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client -&gt; Server payload sent by {@code CantConfigScreen} when confirming track cant parameters.
 */
public record UpdateTrackCantPayload(
        BlockPos anchorPos,
        TrackEdgeKey edgeKey,
        double midCantRad,
        double transitionLength,
        CantEdgeConfig.BoundaryMode boundaryMode,
        boolean applyContinuousCurve,
        boolean autoEquilibrium
) implements CustomPacketPayload {

    public static final Type<UpdateTrackCantPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "update_track_cant")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateTrackCantPayload> STREAM_CODEC =
            StreamCodec.of(UpdateTrackCantPayload::encode, UpdateTrackCantPayload::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void encode(RegistryFriendlyByteBuf buf, UpdateTrackCantPayload payload) {
        buf.writeBlockPos(payload.anchorPos);
        payload.edgeKey.write(buf);
        buf.writeDouble(payload.midCantRad);
        buf.writeDouble(payload.transitionLength);
        buf.writeVarInt(payload.boundaryMode.ordinal());
        buf.writeBoolean(payload.applyContinuousCurve);
        buf.writeBoolean(payload.autoEquilibrium);
    }

    private static UpdateTrackCantPayload decode(RegistryFriendlyByteBuf buf) {
        BlockPos anchorPos = buf.readBlockPos();
        TrackEdgeKey key = TrackEdgeKey.read(buf);
        double midCant = buf.readDouble();
        double lt = buf.readDouble();
        CantEdgeConfig.BoundaryMode mode = CantEdgeConfig.BoundaryMode.fromOrdinalSafe(buf.readVarInt());
        boolean applyContinuous = buf.readBoolean();
        boolean autoEq = buf.readBoolean();
        return new UpdateTrackCantPayload(anchorPos, key, midCant, lt, mode, applyContinuous, autoEq);
    }
}
