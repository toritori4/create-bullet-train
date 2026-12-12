package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -&gt; Client differential carriage visual sync payload (Spec v1.2 §2.1, §3.2, §4.2).
 *
 * <p>Synchronizes purely visual roll angles ({@code cantRad}, {@code tiltRad}), inner-rail pivot lift,
 * pantograph state, HV energization, hunting oscillation flag, and Phase 2 VVVF audio linkage placeholder
 * ({@code vvvfNotch}) without ever mutating {@code BlockState} during motion.
 */
public record SyncCarriageVisualPayload(
        UUID subLevelId,
        long serverTick,
        float cantRad,
        float tiltRad,
        float innerRailLift,
        float worldFwdX,
        float worldFwdZ,
        float speedBps,
        boolean pantoRaised,
        boolean hvEnergized,
        boolean huntingActive,
        float vvvfNotch
) implements CustomPacketPayload {

    public static final Type<SyncCarriageVisualPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "sync_carriage_visual")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncCarriageVisualPayload> STREAM_CODEC =
            StreamCodec.of(SyncCarriageVisualPayload::encode, SyncCarriageVisualPayload::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void encode(RegistryFriendlyByteBuf buf, SyncCarriageVisualPayload payload) {
        buf.writeUUID(payload.subLevelId);
        buf.writeVarLong(payload.serverTick);
        buf.writeFloat(payload.cantRad);
        buf.writeFloat(payload.tiltRad);
        buf.writeFloat(payload.innerRailLift);
        buf.writeFloat(payload.worldFwdX);
        buf.writeFloat(payload.worldFwdZ);
        buf.writeFloat(payload.speedBps);
        buf.writeBoolean(payload.pantoRaised);
        buf.writeBoolean(payload.hvEnergized);
        buf.writeBoolean(payload.huntingActive);
        buf.writeFloat(payload.vvvfNotch);
    }

    private static SyncCarriageVisualPayload decode(RegistryFriendlyByteBuf buf) {
        return new SyncCarriageVisualPayload(
                buf.readUUID(),
                buf.readVarLong(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readFloat()
        );
    }
}
