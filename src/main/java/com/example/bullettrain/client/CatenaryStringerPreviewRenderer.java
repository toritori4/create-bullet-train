package com.example.bullettrain.client;

import com.example.bullettrain.network.ClientCatenaryPreviewCache;
import com.example.bullettrain.network.SyncCatenaryPreviewPayload;
import com.example.bullettrain.registry.ModItems;
import net.createmod.catnip.outliner.Outliner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client-side Catnip {@link Outliner} tentative preview renderer and material-cost HUD for
 * {@code bullet_train:catenary_stringer} (zero BlockState mutations, zero server tick overhead).
 */
public final class CatenaryStringerPreviewRenderer {
    private static boolean registered;

    private CatenaryStringerPreviewRenderer() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(CatenaryStringerPreviewRenderer::onClientTick);
        NeoForge.EVENT_BUS.addListener(CatenaryStringerPreviewRenderer::onRenderGui);
        registered = true;
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }
        if (!isHoldingStringer(player)) {
            return;
        }
        SyncCatenaryPreviewPayload preview = ClientCatenaryPreviewCache.current();
        if (preview == null || !preview.active() || !mc.level.dimension().location().equals(preview.dimension())) {
            return;
        }

        Outliner outliner = Outliner.getInstance();
        if (preview.startOnly()) {
            outliner.showAABB("bt_str_start", new AABB(preview.startMarkerPos()))
                    .colored(0x38D9FF)
                    .lineWidth(1.0f / 16.0f);
            return;
        }

        if (!preview.valid()) {
            return;
        }

        // 1. Span wire lines
        int spanIdx = 0;
        for (SyncCatenaryPreviewPayload.WireSegment seg : preview.spans()) {
            outliner.showLine("bt_str_span_" + spanIdx++, seg.start(), seg.end())
                    .colored(0x38D9FF)
                    .lineWidth(1.5f / 16.0f);
        }

        // 2. New holder markers (green) & reused holders (yellow)
        int hIdx = 0;
        for (BlockPos p : preview.newHolders()) {
            outliner.showAABB("bt_str_nh_" + hIdx++, new AABB(p))
                    .colored(0x55FF88)
                    .lineWidth(1.0f / 16.0f);
        }
        int rhIdx = 0;
        for (BlockPos p : preview.reusedHolders()) {
            outliner.showAABB("bt_str_rh_" + rhIdx++, new AABB(p))
                    .colored(0xFFE066)
                    .lineWidth(1.0f / 16.0f);
        }

        // 3. Air-section galvanic separation boundary (orange-red)
        preview.airSectionGap().ifPresent(gap -> {
            outliner.showLine("bt_str_air_gap", gap.start(), gap.end())
                    .colored(0xFF5544)
                    .lineWidth(2.0f / 16.0f);
            outliner.showAABB("bt_str_air_a", AABB.ofSize(gap.start(), 0.7, 0.7, 0.7))
                    .colored(0xFF5544)
                    .lineWidth(1.5f / 16.0f);
            outliner.showAABB("bt_str_air_b", AABB.ofSize(gap.end(), 0.7, 0.7, 0.7))
                    .colored(0xFF5544)
                    .lineWidth(1.5f / 16.0f);
        });

        // 4. Support masts / arms merged into a single lightweight Outliner cluster
        if (!preview.supportBlocks().isEmpty()) {
            outliner.showCluster("bt_str_supports", preview.supportBlocks())
                    .colored(0xB8C4CC)
                    .lineWidth(1.0f / 20.0f);
        }
    }

    private static void onRenderGui(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.screen != null || !isHoldingStringer(player)) {
            return;
        }
        SyncCatenaryPreviewPayload preview = ClientCatenaryPreviewCache.current();
        if (preview == null || !preview.active() || preview.startOnly()
                || !mc.level.dimension().location().equals(preview.dimension())) {
            return;
        }

        GuiGraphics g = event.getGuiGraphics();
        int x = 10;
        int y = 10;

        if (!preview.valid()) {
            int w = Math.max(180, mc.font.width(preview.statusMessage()) + 16);
            g.fill(x, y, x + w, y + 22, 0xC0201010);
            g.drawString(mc.font, preview.statusMessage(), x + 6, y + 7, 0xFF6666, true);
            return;
        }

        boolean creative = player.isCreative();
        boolean holdersOk = creative || preview.availableHolders() >= preview.requiredHolders();
        boolean wiresOk = creative || preview.availableCopperWires() >= preview.requiredCopperWires();
        boolean supportsOk = creative || preview.availableSupports() >= preview.requiredSupports();

        Component title = Component.translatable(
                "hud.bullet_train.stringer.summary",
                String.format("%.1f", preview.totalLengthBlocks()),
                preview.spans().size()
        );
        Component lineHolders = Component.translatable(
                "hud.bullet_train.stringer.holders",
                preview.requiredHolders(),
                creative ? "∞" : String.valueOf(preview.availableHolders())
        );
        Component lineWires = Component.translatable(
                "hud.bullet_train.stringer.wires",
                preview.requiredCopperWires(),
                creative ? "∞" : String.valueOf(preview.availableCopperWires())
        );
        Component lineSupports = Component.translatable(
                "hud.bullet_train.stringer.supports",
                preview.requiredSupports(),
                creative ? "∞" : String.valueOf(preview.availableSupports())
        );
        Component hint = Component.translatable("hud.bullet_train.stringer.confirm_hint");

        int w = Math.max(196, Math.max(mc.font.width(title), mc.font.width(hint)) + 16);
        int h = 68;
        g.fill(x, y, x + w, y + h, 0xB8101822);
        g.renderOutline(x, y, w, h, holdersOk && wiresOk && supportsOk ? 0xFF38D9FF : 0xFFFF5555);

        g.drawString(mc.font, title, x + 6, y + 6, 0xFFFFFF, true);
        g.drawString(mc.font, lineHolders, x + 6, y + 18, holdersOk ? 0x88FF99 : 0xFF6666, true);
        g.drawString(mc.font, lineWires, x + 6, y + 30, wiresOk ? 0x88FF99 : 0xFF6666, true);
        g.drawString(mc.font, lineSupports, x + 6, y + 42, supportsOk ? 0xCCCCCC : 0xFF6666, true);
        g.drawString(mc.font, hint, x + 6, y + 54, 0x99CCEE, true);
    }

    private static boolean isHoldingStringer(LocalPlayer player) {
        return player.getMainHandItem().is(ModItems.CATENARY_STRINGER.get())
                || player.getOffhandItem().is(ModItems.CATENARY_STRINGER.get());
    }
}
