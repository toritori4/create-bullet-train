package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.catenary.CatenaryStringerManager;
import com.example.bullettrain.datapack.RollingStockProfileManager;
import com.example.bullettrain.item.CatenaryStringerState;
import com.example.bullettrain.track.ClientTrackCantCache;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Registers NeoForge 1.21.1 {@code CustomPacketPayload} channels for Stage 1B track cant synchronization,
 * {@code CantConfigScreen} edits, differential carriage visual sync, and Stage 3B catenary stringer
 * selection / preview synchronization.
 */
public final class ModNetworking {
    private static final String PROTOCOL_VERSION = "5";

    @Nullable
    private static volatile Consumer<ServerPlayer> togglePantographHandler;

    private ModNetworking() {
    }

    public static void setTogglePantographHandler(@Nullable Consumer<ServerPlayer> handler) {
        togglePantographHandler = handler;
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
        registrar.playToClient(
                SyncCatenaryPreviewPayload.TYPE,
                SyncCatenaryPreviewPayload.STREAM_CODEC,
                ModNetworking::handleSyncCatenaryPreview
        );
        registrar.playToClient(
                SyncRollingStockProfilesPayload.TYPE,
                SyncRollingStockProfilesPayload.STREAM_CODEC,
                ModNetworking::handleSyncRollingStockProfiles
        );
        registrar.playToServer(
                UpdateTrackCantPayload.TYPE,
                UpdateTrackCantPayload.STREAM_CODEC,
                ModNetworking::handleUpdateTrackCant
        );
        registrar.playToServer(
                CatenaryStringerActionPayload.TYPE,
                CatenaryStringerActionPayload.STREAM_CODEC,
                ModNetworking::handleCatenaryStringerAction
        );
        registrar.playToServer(
                TogglePantographPayload.TYPE,
                TogglePantographPayload.STREAM_CODEC,
                ModNetworking::handleTogglePantograph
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

    private static void handleSyncCatenaryPreview(SyncCatenaryPreviewPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientCatenaryPreviewCache.apply(payload));
    }

    private static void handleSyncRollingStockProfiles(SyncRollingStockProfilesPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> RollingStockProfileManager.applyClientSync(payload));
    }

    private static void handleUpdateTrackCant(UpdateTrackCantPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (player.isSpectator() || !player.mayBuild()) {
                return;
            }
            if (!(player.level() instanceof ServerLevel serverLevel)) {
                return;
            }
            if (payload.edgeKey() == null || !payload.edgeKey().dimension().equals(serverLevel.dimension().location())) {
                return;
            }
            if (!Double.isFinite(payload.midCantRad()) || !Double.isFinite(payload.transitionLength())) {
                return;
            }
            // Validate reasonable reach from anchor position (curved track spans can be up to ~64 blocks from anchor)
            if (player.blockPosition().distSqr(payload.anchorPos()) > 96.0 * 96.0) {
                return;
            }
            HighSpeedTrackSavedData data = HighSpeedTrackSavedData.get(serverLevel);
            data.applyGuiUpdate(serverLevel, player, payload);
        });
    }

    private static void handleCatenaryStringerAction(CatenaryStringerActionPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (player.isSpectator()) {
                return;
            }
            if (!(player.level() instanceof ServerLevel serverLevel)) {
                return;
            }
            boolean mutating = payload.action() == CatenaryStringerActionPayload.Action.SELECT_BEZIER_POINT
                    || payload.action() == CatenaryStringerActionPayload.Action.CONFIRM_DEPLOY
                    || payload.action() == CatenaryStringerActionPayload.Action.UNDO_LAST;
            if (mutating && !player.mayBuild()) {
                return;
            }
            ItemStack stack = CatenaryStringerManager.findHeldStringer(player);
            if (stack.isEmpty() && payload.action() != CatenaryStringerActionPayload.Action.UNDO_LAST) {
                return;
            }
            switch (payload.action()) {
                case SELECT_BEZIER_POINT -> {
                    if (!Double.isFinite(payload.hitX()) || !Double.isFinite(payload.hitY()) || !Double.isFinite(payload.hitZ())) {
                        return;
                    }
                    if (payload.curveSegment() < 0 || payload.curveSegment() > 4096) {
                        return;
                    }
                    // Reach validation (Bezier curves can extend up to ~96 blocks from anchor BE)
                    if (player.position().distanceToSqr(payload.hitX(), payload.hitY(), payload.hitZ()) > 16.0 * 16.0) {
                        return;
                    }
                    if (player.blockPosition().distSqr(payload.anchorPos()) > 128.0 * 128.0
                            || player.blockPosition().distSqr(payload.curveTarget()) > 128.0 * 128.0) {
                        return;
                    }
                    CatenaryStringerState.AnchorSelection anchor = CatenaryStringerState.AnchorSelection.bezierPoint(
                            serverLevel.dimension().location(),
                            payload.anchorPos(),
                            payload.curveTarget(),
                            payload.curveSegment(),
                            new Vec3(payload.hitX(), payload.hitY(), payload.hitZ())
                    );
                    CatenaryStringerManager.handleAnchorSelection(player, serverLevel, stack, anchor);
                }
                case UPDATE_SETTINGS -> CatenaryStringerManager.handleUpdateSettings(
                        player,
                        serverLevel,
                        payload.connectionMode(),
                        payload.supportMode(),
                        payload.wireHeightOffset()
                );
                case CONFIRM_DEPLOY -> CatenaryStringerManager.handleConfirmDeploy(player, serverLevel, stack);
                case CANCEL_SELECTION -> CatenaryStringerManager.handleCancelSelection(player, stack);
                case UNDO_LAST -> CatenaryStringerManager.handleUndo(player, serverLevel);
            }
        });
    }

    private static void handleTogglePantograph(TogglePantographPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (player.isSpectator()) {
                return;
            }
            Consumer<ServerPlayer> handler = togglePantographHandler;
            if (handler != null) {
                handler.accept(player);
            }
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

    public static void sendToPlayer(ServerPlayer player, SyncCatenaryPreviewPayload payload) {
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

    public static void sendCatenaryStringerActionToServer(CatenaryStringerActionPayload payload) {
        PacketDistributor.sendToServer(payload);
    }

    public static void sendTogglePantographToServer() {
        PacketDistributor.sendToServer(TogglePantographPayload.INSTANCE);
    }
}
