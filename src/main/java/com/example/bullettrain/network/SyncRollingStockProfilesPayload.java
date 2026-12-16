package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.datapack.RollingStockProfileManager;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -&gt; Client datapack sync payload delivered on {@code OnDatapackSyncEvent} (player login and
 * {@code /reload}) carrying lightweight {@code rolling_stock_profiles} metadata and reload generation
 * (Phase 3 Stage 3C §1.1).
 */
public record SyncRollingStockProfilesPayload(
        long reloadGeneration,
        List<RollingStockProfileManager.ClientProfileSummary> profiles
) implements CustomPacketPayload {

    public static final Type<SyncRollingStockProfilesPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "sync_rolling_stock_profiles")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncRollingStockProfilesPayload> STREAM_CODEC =
            StreamCodec.of(SyncRollingStockProfilesPayload::encode, SyncRollingStockProfilesPayload::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void encode(RegistryFriendlyByteBuf buf, SyncRollingStockProfilesPayload payload) {
        buf.writeVarLong(payload.reloadGeneration);
        int count = Math.min(payload.profiles.size(), 512);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            RollingStockProfileManager.ClientProfileSummary s = payload.profiles.get(i);
            buf.writeResourceLocation(s.id());
            buf.writeUtf(s.displayName() != null ? s.displayName() : s.id().toString(), 96);
            buf.writeUtf(s.defaultVvvfProfile() != null ? s.defaultVvvfProfile() : "bullet_train:vvvf_sic_hsr", 64);
            buf.writeFloat(s.operationalMaxSpeedBps());
            buf.writeFloat(s.maxTiltDeg());
        }
    }

    private static SyncRollingStockProfilesPayload decode(RegistryFriendlyByteBuf buf) {
        long gen = buf.readVarLong();
        int count = Math.min(Math.max(0, buf.readVarInt()), 512);
        List<RollingStockProfileManager.ClientProfileSummary> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ResourceLocation id = buf.readResourceLocation();
            String displayName = buf.readUtf(96);
            String vvvf = buf.readUtf(64);
            float maxSpeed = buf.readFloat();
            float maxTilt = buf.readFloat();
            list.add(new RollingStockProfileManager.ClientProfileSummary(id, displayName, vvvf, maxSpeed, maxTilt));
        }
        return new SyncRollingStockProfilesPayload(gen, List.copyOf(list));
    }
}
