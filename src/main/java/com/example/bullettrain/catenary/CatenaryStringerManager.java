package com.example.bullettrain.catenary;

import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.item.CatenaryStringerItem;
import com.example.bullettrain.item.CatenaryStringerState;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.network.SyncCatenaryPreviewPayload;
import com.example.bullettrain.registry.ModItems;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * Per-player server-side coordinator for {@code bullet_train:catenary_stringer}:
 * manages 2-point selection, tentative {@link TrackPathTracer.DeploymentPlan} previews,
 * deployment confirmation, and per-player recent Undo history (Phase 3 Stage 3B).
 */
public final class CatenaryStringerManager {
    private static final Map<UUID, TrackPathTracer.DeploymentPlan> PENDING_PLANS = new ConcurrentHashMap<>();
    private static final Map<UUID, CatenaryDeploymentService.UndoTransaction> LAST_TRANSACTIONS = new ConcurrentHashMap<>();
    @Nullable
    private static volatile CeeCircuitBridge ceeBridgeRef;

    private CatenaryStringerManager() {
    }

    public static void bindCeeBridge(CeeCircuitBridge bridge) {
        ceeBridgeRef = bridge;
    }

    @Nullable
    public static CeeCircuitBridge ceeBridge() {
        return ceeBridgeRef;
    }

    public static void handleAnchorSelection(
            ServerPlayer player,
            ServerLevel level,
            ItemStack stack,
            CatenaryStringerState.AnchorSelection anchor
    ) {
        if (player.isSpectator() || !player.mayBuild()) {
            return;
        }
        CatenaryStringerState state = CatenaryStringerItem.getState(stack);

        // If a valid preview pair is ALREADY active in this dimension, a 3rd right-click confirms deployment!
        TrackPathTracer.DeploymentPlan pending = PENDING_PLANS.get(player.getUUID());
        if (pending != null && !level.dimension().equals(pending.dimension())) {
            PENDING_PLANS.remove(player.getUUID());
            pending = null;
        }
        if (state.hasPreviewPair() && pending != null) {
            handleConfirmDeploy(player, level, stack);
            return;
        }

        if (state.startAnchor().isEmpty() || !state.startAnchor().get().dimension().equals(anchor.dimension())) {
            CatenaryStringerState next = state.withStart(anchor);
            CatenaryStringerItem.setState(stack, next);
            PENDING_PLANS.remove(player.getUUID());
            sendEmptyPreview(player, level.dimension().location(), true, anchor.anchorPos());
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.start_selected",
                            anchor.anchorPos().toShortString()).withStyle(ChatFormatting.AQUA),
                    true
            );
            return;
        }

        // Second click -> trace path & sync preview
        CatenaryStringerState next = state.withEnd(anchor);
        CatenaryStringerItem.setState(stack, next);
        recomputeAndSyncPreview(player, level, stack, next);
    }

    public static void recomputeAndSyncPreview(
            ServerPlayer player,
            ServerLevel level,
            ItemStack stack,
            CatenaryStringerState state
    ) {
        ResourceLocation dimLoc = level.dimension().location();
        if (!state.hasPreviewPair()) {
            PENDING_PLANS.remove(player.getUUID());
            sendEmptyPreview(player, dimLoc, state.startAnchor().isPresent(),
                    state.startAnchor().map(CatenaryStringerState.AnchorSelection::anchorPos).orElse(BlockPos.ZERO));
            return;
        }

        Block mastBlock = CatenaryDeploymentService.resolveMastBlock(player);
        Block armBlock = CatenaryDeploymentService.resolveArmBlock();
        TrackPathTracer.DeploymentPlan plan = TrackPathTracer.planDeployment(
                level,
                state.startAnchor().orElseThrow(),
                state.endAnchor().orElseThrow(),
                state.connectionMode(),
                state.supportMode(),
                state.wireHeightOffset(),
                mastBlock,
                armBlock
        );

        if (!plan.isValid()) {
            PENDING_PLANS.remove(player.getUUID());
            if (!stack.isEmpty()) {
                CatenaryStringerState reverted = state.startAnchor()
                        .filter(a -> a.dimension().equals(dimLoc))
                        .map(state::withStart)
                        .orElseGet(state::clearSelection);
                CatenaryStringerItem.setState(stack, reverted);
            }
            ModNetworking.sendToPlayer(player, SyncCatenaryPreviewPayload.invalid(dimLoc, plan.status().name(), plan.message()));
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.error", plan.message()).withStyle(ChatFormatting.RED),
                    true
            );
            return;
        }

        PENDING_PLANS.put(player.getUUID(), plan);
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        CatenaryDeploymentService.MaterialCost cost = CatenaryDeploymentService.computeMaterialCost(plan, player, sd);
        ModNetworking.sendToPlayer(player, buildPreviewPayload(plan, cost));

        if (player.isCreative() || cost.hasAllMaterials()) {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.preview_ready",
                            String.format("%.1f", plan.totalLengthBlocks()),
                            plan.spans().size(),
                            plan.newHolderCount()).withStyle(ChatFormatting.GREEN),
                    true
            );
        } else {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.missing_materials",
                            cost.missingSummary()).withStyle(ChatFormatting.RED),
                    true
            );
        }
    }

    public static void handleConfirmDeploy(ServerPlayer player, ServerLevel level, ItemStack stack) {
        if (player.isSpectator() || !player.mayBuild()) {
            return;
        }
        CatenaryStringerState state = CatenaryStringerItem.getState(stack);
        TrackPathTracer.DeploymentPlan plan = PENDING_PLANS.get(player.getUUID());
        if (plan != null && !level.dimension().equals(plan.dimension())) {
            PENDING_PLANS.remove(player.getUUID());
            plan = null;
        }
        if (plan == null && state.hasPreviewPair()) {
            Block mastBlock = CatenaryDeploymentService.resolveMastBlock(player);
            Block armBlock = CatenaryDeploymentService.resolveArmBlock();
            plan = TrackPathTracer.planDeployment(
                    level,
                    state.startAnchor().orElseThrow(),
                    state.endAnchor().orElseThrow(),
                    state.connectionMode(),
                    state.supportMode(),
                    state.wireHeightOffset(),
                    mastBlock,
                    armBlock
            );
        }
        if (plan == null || !plan.isValid() || !level.dimension().equals(plan.dimension())) {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.no_preview").withStyle(ChatFormatting.YELLOW),
                    true
            );
            return;
        }

        CatenaryDeploymentService.DeployResult res = CatenaryDeploymentService.deploy(
                level, player, plan, ceeBridgeRef, false
        );
        if (!res.success()) {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.error", res.message()).withStyle(ChatFormatting.RED),
                    true
            );
            return;
        }

        if (res.undoTransaction() != null) {
            LAST_TRANSACTIONS.put(player.getUUID(), res.undoTransaction());
        }
        PENDING_PLANS.remove(player.getUUID());
        CatenaryStringerItem.setState(stack, state.clearSelection());
        sendEmptyPreview(player, level.dimension().location(), false, BlockPos.ZERO);
        player.displayClientMessage(
                Component.translatable("message.bullet_train.stringer.deployed",
                        res.holdersPlaced(), res.spansConnected(), res.supportBlocksPlaced()).withStyle(ChatFormatting.GREEN),
                true
        );
    }

    public static void handleCancelSelection(ServerPlayer player, ItemStack stack) {
        CatenaryStringerState state = CatenaryStringerItem.getState(stack);
        CatenaryStringerItem.setState(stack, state.clearSelection());
        PENDING_PLANS.remove(player.getUUID());
        sendEmptyPreview(player, player.level().dimension().location(), false, BlockPos.ZERO);
        player.displayClientMessage(
                Component.translatable("message.bullet_train.stringer.cancelled").withStyle(ChatFormatting.YELLOW),
                true
        );
    }

    public static void handleUpdateSettings(
            ServerPlayer player,
            ServerLevel level,
            CatenaryStringerState.ConnectionMode conn,
            CatenaryStringerState.SupportMode sup,
            int heightOffset
    ) {
        if (player.isSpectator()) {
            return;
        }
        ItemStack stack = findHeldStringer(player);
        if (stack.isEmpty()) {
            return;
        }
        CatenaryStringerState prev = CatenaryStringerItem.getState(stack);
        CatenaryStringerState next = prev.withSettings(conn, sup, heightOffset);
        CatenaryStringerItem.setState(stack, next);
        if (next.hasPreviewPair()) {
            recomputeAndSyncPreview(player, level, stack, next);
        }
        CatenaryStringerState.WireHeightPreset preset = next.heightPreset();
        player.displayClientMessage(
                Component.translatable(
                        "message.bullet_train.stringer.height_changed",
                        preset.formattedMeters(),
                        Component.translatable(preset.styleTranslationKey())
                ).withStyle(ChatFormatting.AQUA),
                true
        );
    }

    public static CatenaryDeploymentService.UndoResult handleUndo(ServerPlayer player, ServerLevel level) {
        if (player.isSpectator() || !player.mayBuild()) {
            return new CatenaryDeploymentService.UndoResult(false, "NO_PERMISSION", "You do not have permission to modify blocks here.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }
        CatenaryDeploymentService.UndoTransaction tx = LAST_TRANSACTIONS.get(player.getUUID());
        if (tx == null) {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.no_undo").withStyle(ChatFormatting.YELLOW),
                    true
            );
            return new CatenaryDeploymentService.UndoResult(false, "NO_TRANSACTION", "No recent deployment.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }
        CatenaryDeploymentService.UndoResult res = CatenaryDeploymentService.undo(level, player, tx, ceeBridgeRef);
        if (res.success()) {
            LAST_TRANSACTIONS.remove(player.getUUID());
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.undone",
                            res.spansRemoved(), res.holdersRemoved(), res.supportsRemoved()).withStyle(ChatFormatting.AQUA),
                    true
            );
        } else {
            player.displayClientMessage(
                    Component.translatable("message.bullet_train.stringer.error", res.message()).withStyle(ChatFormatting.RED),
                    true
            );
        }
        return res;
    }

    public static void recordExternalTransaction(UUID ownerKey, CatenaryDeploymentService.UndoTransaction tx) {
        LAST_TRANSACTIONS.put(ownerKey, tx);
    }

    @Nullable
    public static CatenaryDeploymentService.UndoTransaction popExternalTransaction(UUID ownerKey) {
        return LAST_TRANSACTIONS.remove(ownerKey);
    }

    @Nullable
    public static CatenaryDeploymentService.UndoTransaction peekTransaction(UUID ownerKey) {
        return LAST_TRANSACTIONS.get(ownerKey);
    }

    public static void onPlayerChangedDimension(ServerPlayer player) {
        if (player == null) {
            return;
        }
        PENDING_PLANS.remove(player.getUUID());
        sendEmptyPreview(player, player.level().dimension().location(), false, BlockPos.ZERO);
    }

    public static void clearPlayer(UUID playerId) {
        PENDING_PLANS.remove(playerId);
        LAST_TRANSACTIONS.remove(playerId);
    }

    public static void clearAll() {
        PENDING_PLANS.clear();
        LAST_TRANSACTIONS.clear();
    }

    public static ItemStack findHeldStringer(ServerPlayer player) {
        ItemStack main = player.getItemInHand(InteractionHand.MAIN_HAND);
        if (main.is(ModItems.CATENARY_STRINGER.get())) {
            return main;
        }
        ItemStack off = player.getItemInHand(InteractionHand.OFF_HAND);
        if (off.is(ModItems.CATENARY_STRINGER.get())) {
            return off;
        }
        return ItemStack.EMPTY;
    }

    private static void sendEmptyPreview(ServerPlayer player, ResourceLocation dimension, boolean hasStartOnly, BlockPos startPos) {
        ModNetworking.sendToPlayer(player, SyncCatenaryPreviewPayload.cleared(dimension, hasStartOnly, startPos));
    }

    private static SyncCatenaryPreviewPayload buildPreviewPayload(
            TrackPathTracer.DeploymentPlan plan,
            CatenaryDeploymentService.MaterialCost cost
    ) {
        List<BlockPos> newHolders = new ArrayList<>();
        List<BlockPos> reusedHolders = new ArrayList<>();
        for (TrackPathTracer.PlannedHolder h : plan.holders()) {
            if (h.reuseExisting()) {
                reusedHolders.add(h.pos());
            } else {
                newHolders.add(h.pos());
            }
        }
        List<SyncCatenaryPreviewPayload.WireSegment> segments = new ArrayList<>(plan.spans().size());
        for (TrackPathTracer.SpanPair sp : plan.spans()) {
            segments.add(new SyncCatenaryPreviewPayload.WireSegment(sp.wireA(), sp.wireB()));
        }
        Optional<SyncCatenaryPreviewPayload.WireSegment> airGap = plan.airSectionGap() != null
                ? Optional.of(new SyncCatenaryPreviewPayload.WireSegment(plan.airSectionGap().wireA(), plan.airSectionGap().wireB()))
                : Optional.empty();
        List<BlockPos> supports = new ArrayList<>(plan.supportPlacements().size());
        for (TrackPathTracer.SupportPlacement sp : plan.supportPlacements()) {
            supports.add(sp.pos());
        }

        return new SyncCatenaryPreviewPayload(
                plan.dimension().location(),
                true,
                true,
                false,
                BlockPos.ZERO,
                "OK",
                plan.totalLengthBlocks(),
                newHolders,
                reusedHolders,
                segments,
                airGap,
                supports,
                cost.requiredHolders(),
                cost.availableHolders(),
                cost.requiredCopperWires(),
                cost.availableCopperWires(),
                cost.requiredMastBlocks() + cost.requiredArmBlocks(),
                cost.availableMastBlocks() + cost.availableArmBlocks()
        );
    }
}
