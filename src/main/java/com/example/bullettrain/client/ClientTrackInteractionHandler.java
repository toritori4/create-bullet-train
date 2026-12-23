package com.example.bullettrain.client;

import com.example.bullettrain.client.gui.CantConfigScreen;
import com.example.bullettrain.item.CatenaryStringerItem;
import com.example.bullettrain.item.CatenaryStringerState;
import com.example.bullettrain.network.CatenaryStringerActionPayload;
import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.network.ClientCatenaryPreviewCache;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.registry.ModItems;
import com.example.bullettrain.client.visual.ClientVisualRollTracker;
import com.example.bullettrain.track.ClientTrackCantCache;
import com.example.bullettrain.track.HighSpeedTrackBlockEntity;
import com.example.bullettrain.track.TrackEdgeKey;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import com.simibubi.create.content.trains.track.TrackBlockOutline;
import dev.engine_room.flywheel.lib.visualization.VisualizationHelper;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.createmod.catnip.gui.ScreenOpener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;

/**
 * Client-side interaction &amp; Flywheel re-bake coordinator for {@code HighSpeedTrackBlock}
 * (Phase 1 Probe Report §2.3, §3.1):
 * <ul>
 *   <li>Intercepts non-shift wrench right-click on curved {@code HighSpeedTrackBlockEntity} spans via
 *       {@link InputEvent.InteractionKeyMappingTriggered} + {@link TrackBlockOutline#result} (ZERO Mixins).</li>
 *   <li>Opens {@link CantConfigScreen} for both direct block clicks and curved span clicks.</li>
 *   <li>Listens for {@link ClientTrackCantCache} sync updates and invokes {@link VisualizationHelper#queueUpdate}
 *       on affected {@link HighSpeedTrackBlockEntity} instances (zero BlockState mutations).</li>
 * </ul>
 */
public final class ClientTrackInteractionHandler {
    private static boolean registered;
    @Nullable
    private static Level lastClientLevel;

    private ClientTrackInteractionHandler() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(ClientTrackInteractionHandler::onInteractionInput);
        NeoForge.EVENT_BUS.addListener(ClientTrackInteractionHandler::onMouseScroll);
        NeoForge.EVENT_BUS.addListener(ClientTrackInteractionHandler::onClientTickPre);
        NeoForge.EVENT_BUS.addListener(ClientTrackInteractionHandler::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(ClientTrackInteractionHandler::onClientLogout);
        ClientTrackCantCache.setUpdateListener(ClientTrackInteractionHandler::onTrackCantSynced);
        registered = true;
    }

    public static void openCantConfig(Level level, BlockPos anchorPos, @Nullable BezierConnection preferredConnection) {
        if (level == null || !level.isClientSide) {
            return;
        }
        BlockEntity be = level.getBlockEntity(anchorPos);
        BezierConnection chosen = preferredConnection;
        if (chosen == null && be instanceof TrackBlockEntity tbe) {
            for (BezierConnection bc : tbe.getConnections().values()) {
                if (bc != null) {
                    chosen = bc;
                    if (bc.isPrimary()) {
                        break;
                    }
                }
            }
        }
        TrackEdgeKey key;
        if (chosen != null) {
            key = TrackEdgeKey.fromBezier(level.dimension(), chosen);
        } else {
            // Straight track block clicked without BezierConnection -> key centered on block pos
            key = new TrackEdgeKey(
                    level.dimension().location(),
                    anchorPos.getX() * 2, anchorPos.getY() * 2, anchorPos.getZ() * 2, 0,
                    anchorPos.getX() * 2, anchorPos.getY() * 2, anchorPos.getZ() * 2, 0
            );
        }
        ScreenOpener.open(new CantConfigScreen(level, anchorPos, key, chosen));
    }

    private static void onInteractionInput(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isUseItem()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        Level level = mc.level;
        if (player == null || level == null) {
            return;
        }
        // Stage 3B / B-29: Catenary Stringer curved Bezier midpoint selection (mainhand OR offhand, ZERO conflict with Wrench!)
        ItemStack heldStringer = findHeldStringer(player);
        boolean mainHandWrench = AllItems.WRENCH.isIn(player.getMainHandItem());
        if (!heldStringer.isEmpty() && !mainHandWrench && !player.isShiftKeyDown()) {
            TrackBlockOutline.BezierPointSelection selection = TrackBlockOutline.result;
            if (selection != null && selection.blockEntity() != null && selection.loc() != null) {
                event.setCanceled(true);
                event.setSwingHand(true);
                ModNetworking.sendCatenaryStringerActionToServer(
                        CatenaryStringerActionPayload.selectBezier(
                                selection.blockEntity().getBlockPos(),
                                selection.loc().curveTarget(),
                                selection.loc().segment(),
                                selection.vec()
                        )
                );
            }
            return;
        }
        if (player.isShiftKeyDown()) {
            return;
        }
        if (!AllItems.WRENCH.isIn(player.getMainHandItem())) {
            return;
        }
        TrackBlockOutline.BezierPointSelection selection = TrackBlockOutline.result;
        if (selection == null) {
            return;
        }
        TrackBlockEntity tbe = selection.blockEntity();
        if (!(tbe instanceof HighSpeedTrackBlockEntity)) {
            return;
        }
        BezierConnection bc = tbe.getConnections().get(selection.loc().curveTarget());
        if (bc == null) {
            return;
        }
        event.setCanceled(true);
        event.setSwingHand(true);
        openCantConfig(level, tbe.getBlockPos(), bc);
    }

    private static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            return;
        }
        LocalPlayer player = mc.player;
        if (player == null || !player.isShiftKeyDown()) {
            return;
        }
        ItemStack heldStringer = findHeldStringer(player);
        if (heldStringer.isEmpty()) {
            return;
        }
        double scrollY = event.getScrollDeltaY();
        int step = scrollY > 0.0 ? 1 : (scrollY < 0.0 ? -1 : 0);
        if (step == 0) {
            return;
        }
        event.setCanceled(true);
        CatenaryStringerState state = CatenaryStringerItem.getState(heldStringer);
        CatenaryStringerState.WireHeightPreset nextPreset = state.heightPreset().step(step);
        ModNetworking.sendCatenaryStringerActionToServer(
                CatenaryStringerActionPayload.updateSettings(
                        state.connectionMode(),
                        state.supportMode(),
                        nextPreset.encodedValue()
                )
        );
    }

    private static ItemStack findHeldStringer(LocalPlayer player) {
        ItemStack main = player.getMainHandItem();
        if (main.is(ModItems.CATENARY_STRINGER.get())) {
            return main;
        }
        ItemStack off = player.getOffhandItem();
        if (off.is(ModItems.CATENARY_STRINGER.get())) {
            return off;
        }
        return ItemStack.EMPTY;
    }

    private static void onTrackCantSynced(Set<TrackEdgeKey> updatedKeys) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) {
            return;
        }
        Map<BlockPos, TrackBlockEntity> tracksWithTurns = TrackBlockOutline.TRACKS_WITH_TURNS.get(level);
        if (tracksWithTurns == null || tracksWithTurns.isEmpty()) {
            return;
        }
        for (TrackBlockEntity tbe : tracksWithTurns.values()) {
            if (!(tbe instanceof HighSpeedTrackBlockEntity hstBe) || hstBe.isRemoved()) {
                continue;
            }
            boolean needsUpdate = updatedKeys.isEmpty();
            if (!needsUpdate) {
                for (BezierConnection bc : hstBe.getConnections().values()) {
                    if (bc != null && updatedKeys.contains(TrackEdgeKey.fromBezier(level.dimension(), bc))) {
                        needsUpdate = true;
                        break;
                    }
                }
            }
            if (needsUpdate) {
                VisualizationHelper.queueUpdate(hstBe);
            }
        }
    }

    private static void onClientTickPre(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level != lastClientLevel) {
            ClientCarriageVisualCache.clear();
            ClientVisualRollTracker.clear();
            ClientCatenaryPreviewCache.clear();
            lastClientLevel = level;
        }
        if (level == null || mc.isPaused()) {
            return;
        }
        ClientCarriageVisualCache.tickClient();

        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container != null && !ClientCarriageVisualCache.allEntries().isEmpty()) {
            List<UUID> stale = null;
            for (Map.Entry<UUID, ClientCarriageVisualCache.CarriageVisualState> entry : ClientCarriageVisualCache.allEntries().entrySet()) {
                UUID subId = entry.getKey();
                ClientCarriageVisualCache.CarriageVisualState st = entry.getValue();
                SubLevel sub = container.getSubLevel(subId);
                if (sub instanceof ClientSubLevel csl && !csl.isRemoved()) {
                    st.missingSubLevelTicks = 0;
                } else {
                    st.missingSubLevelTicks++;
                    if (st.missingSubLevelTicks >= 40) {
                        if (stale == null) {
                            stale = new ArrayList<>();
                        }
                        stale.add(subId);
                    }
                }
            }
            if (stale != null) {
                for (UUID subId : stale) {
                    ClientCarriageVisualCache.remove(subId);
                    ClientVisualRollTracker.remove(subId);
                }
            }
        }
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            ClientCarriageVisualCache.clear();
            ClientVisualRollTracker.clear();
            ClientCatenaryPreviewCache.clear();
            lastClientLevel = null;
        }
    }

    private static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientTrackCantCache.clear();
        ClientCarriageVisualCache.clear();
        ClientVisualRollTracker.clear();
        ClientCatenaryPreviewCache.clear();
        lastClientLevel = null;
    }
}
