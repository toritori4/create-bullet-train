package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.track.ClientTrackCantCache;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Registers NeoForge 1.21.1 {@code CustomPacketPayload} channels for Stage 1B track cant synchronization,
 * {@code CantConfigScreen} edits, and differential carriage visual sync.
 */
public final class ModNetworking {
    private static final String PROTOCOL_VERSION = "1";

    private ModNetworking() {
    }

    public static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(CreateBulletTrain.MODID).versioned(PROTOCOL_VERSION);

        registrar.playToClient(
                SyncTrackCantPayload.TYPE,
                SyncTrackCantPayload.STREAM_CODEC,
                ModNetworking::handleSyncTrackCant
        );
        registrar.playToClient(
                SyncCarriageVisualPayload.TYPE,
                SyncCarriageVisualPayload.STREAM_CODEC,
                ModNetworking::handleSyncCarriageVisual
        );
        registrar.playToServer(
                UpdateTrackCantPayload.TYPE,
                UpdateTrackCantPayload.STREAM_CODEC,
                ModNetworking::handleUpdateTrackCant
        );
    }

    private static void handleSyncTrackCant(SyncTrackCantPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientTrackCantCache.applySync(
                payload.fullReplace(),
                payload.replaceDimension(),
                payload.entries()
        ));
    }

    private static void handleSyncCarriageVisual(SyncCarriageVisualPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientCarriageVisualCache.apply(payload));
    }

    private static void handleUpdateTrackCant(UpdateTrackCantPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (!(player.level() instanceof ServerLevel serverLevel)) {
                return;
            }
            // Validate reasonable reach from anchor position (curved track spans can be up to ~64 blocks from anchor)
            if (player.blockPosition().distSqr(payload.anchorPos()) > 96.0 * 96.0) {
                return;
            }
            HighSpeedTrackSavedData data = HighSpeedTrackSavedData.get(serverLevel);
            data.applyGuiUpdate(serverLevel, payload);
        });
    }

    public static void sendToDimension(ServerLevel level, SyncTrackCantPayload payload) {
        if (level.players().isEmpty()) {
            return;
        }
        PacketDistributor.sendToPlayersInDimension(level, payload);
    }

    public static void sendToPlayer(ServerPlayer player, SyncTrackCantPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    public static void sendCarriageVisual(ServerLevel level, SyncCarriageVisualPayload payload) {
        if (level.players().isEmpty()) {
            return;
        }
        PacketDistributor.sendToPlayersInDimension(level, payload);
    }

    public static void sendUpdateTrackCantToServer(UpdateTrackCantPayload payload) {
        PacketDistributor.sendToServer(payload);
    }
}
