package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -&gt; Client differential carriage visual &amp; VVVF audio sync payload (Spec v1.2 §2.1, §3.2, §4.2, §4.7).
 *
 * <p>Synchronizes purely visual roll angles ({@code cantRad}, {@code tiltRad}), inner-rail pivot lift,
 * pantograph state, HV energization, hunting oscillation flag, and Stage 2B 4-layer VVVF client audio
 * parameters ({@code tractionRatio}, {@code regenRatio}, {@code inTunnel}, {@code tunnelPressureNorm},
 * {@code soundProfile}, {@code vvvfRecordRunNo}) with ZERO server audio overhead and ZERO {@code BlockState} writes.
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
        float vvvfNotch,
        float tractionRatio,
        float regenRatio,
        boolean inTunnel,
        float tunnelPressureNorm,
        String soundProfile,
        int vvvfRecordRunNo,
        boolean hasTractionMotor,
        boolean unitEnergized,
        float motorOffsetX,
        float motorOffsetY,
        float motorOffsetZ,
        boolean physicalRollApplied,
        float pantoExtension,
        float pantoWireWorldY
) implements CustomPacketPayload {

    public SyncCarriageVisualPayload(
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
            float vvvfNotch,
            float tractionRatio,
            float regenRatio,
            boolean inTunnel,
            float tunnelPressureNorm,
            String soundProfile,
            int vvvfRecordRunNo,
            boolean hasTractionMotor,
            boolean unitEnergized,
            float motorOffsetX,
            float motorOffsetY,
            float motorOffsetZ
    ) {
        this(
                subLevelId, serverTick, cantRad, tiltRad, innerRailLift, worldFwdX, worldFwdZ,
                speedBps, pantoRaised, hvEnergized, huntingActive, vvvfNotch, tractionRatio, regenRatio,
                inTunnel, tunnelPressureNorm, soundProfile, vvvfRecordRunNo,
                hasTractionMotor, unitEnergized, motorOffsetX, motorOffsetY, motorOffsetZ,
                false, pantoRaised ? 1.0f : 0.0f, Float.NaN
        );
    }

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
        buf.writeFloat(payload.tractionRatio);
        buf.writeFloat(payload.regenRatio);
        buf.writeBoolean(payload.inTunnel);
        buf.writeFloat(payload.tunnelPressureNorm);
        buf.writeUtf(payload.soundProfile != null ? payload.soundProfile : "vvvf_sic_hsr", 64);
        buf.writeVarInt(payload.vvvfRecordRunNo);
        buf.writeBoolean(payload.hasTractionMotor);
        buf.writeBoolean(payload.unitEnergized);
        buf.writeFloat(payload.motorOffsetX);
        buf.writeFloat(payload.motorOffsetY);
        buf.writeFloat(payload.motorOffsetZ);
        buf.writeBoolean(payload.physicalRollApplied);
        buf.writeFloat(payload.pantoExtension);
        buf.writeFloat(payload.pantoWireWorldY);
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
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readBoolean(),
                buf.readFloat(),
                buf.readUtf(64),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readBoolean(),
                buf.readFloat(),
                buf.readFloat()
        );
    }
}
