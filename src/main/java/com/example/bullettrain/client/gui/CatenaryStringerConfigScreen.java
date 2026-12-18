package com.example.bullettrain.client.gui;

import com.example.bullettrain.item.CatenaryStringerItem;
import com.example.bullettrain.item.CatenaryStringerState;
import com.example.bullettrain.network.CatenaryStringerActionPayload;
import com.example.bullettrain.network.ModNetworking;
import com.simibubi.create.foundation.gui.AllIcons;
import com.simibubi.create.foundation.gui.widget.IconButton;
import com.simibubi.create.foundation.gui.widget.Label;
import com.simibubi.create.foundation.gui.widget.SelectionScrollInput;
import java.util.ArrayList;
import java.util.List;
import net.createmod.catnip.gui.AbstractSimiScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Create-style configuration dialog for {@code bullet_train:catenary_stringer} (Phase 3 Stage 3B).
 *
 * <p>Allows configuring connection mode ({@code NORMAL / AIR_SECTION}), support mode
 * ({@code AUTO_TUNNEL / SINGLE_MAST / HOLDER_ONLY}), target wire height ({@code +5..+7 b}),
 * and triggering Undo of the player's most recent deployment.
 */
public final class CatenaryStringerConfigScreen extends AbstractSimiScreen {
    private static final int WINDOW_W = 248;
    private static final int WINDOW_H = 148;

    private CatenaryStringerState.ConnectionMode connectionMode;
    private CatenaryStringerState.SupportMode supportMode;
    private int wireHeightOffset;

    private Label connLabel;
    private Label supLabel;
    private Label heightLabel;

    public CatenaryStringerConfigScreen(ItemStack stack) {
        super(Component.translatable("gui.bullet_train.stringer.title"));
        CatenaryStringerState state = CatenaryStringerItem.getState(stack);
        this.connectionMode = state.connectionMode();
        this.supportMode = state.supportMode();
        this.wireHeightOffset = state.wireHeightOffset();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        setWindowSize(WINDOW_W, WINDOW_H);
        super.init();

        int x = guiLeft;
        int y = guiTop;

        // 1. Connection Mode (NORMAL / AIR_SECTION)
        connLabel = new Label(x + 114, y + 32, Component.empty()).withShadow();
        SelectionScrollInput connScroll = (SelectionScrollInput) new SelectionScrollInput(x + 108, y + 26, 126, 18)
                .forOptions(List.of(
                        Component.translatable("gui.bullet_train.stringer.conn.normal"),
                        Component.translatable("gui.bullet_train.stringer.conn.air_section")
                ))
                .titled(Component.translatable("gui.bullet_train.stringer.conn.title"))
                .writingTo(connLabel)
                .calling(idx -> this.connectionMode = CatenaryStringerState.ConnectionMode.values()[idx])
                .setState(this.connectionMode.ordinal());
        connScroll.onChanged();
        addRenderableWidget(connScroll);
        addRenderableWidget(connLabel);

        // 2. Support Mode (AUTO_TUNNEL / SINGLE_MAST / HOLDER_ONLY)
        supLabel = new Label(x + 114, y + 58, Component.empty()).withShadow();
        SelectionScrollInput supScroll = (SelectionScrollInput) new SelectionScrollInput(x + 108, y + 52, 126, 18)
                .forOptions(List.of(
                        Component.translatable("gui.bullet_train.stringer.sup.auto_tunnel"),
                        Component.translatable("gui.bullet_train.stringer.sup.single_mast"),
                        Component.translatable("gui.bullet_train.stringer.sup.holder_only")
                ))
                .titled(Component.translatable("gui.bullet_train.stringer.sup.title"))
                .writingTo(supLabel)
                .calling(idx -> this.supportMode = CatenaryStringerState.SupportMode.values()[idx])
                .setState(this.supportMode.ordinal());
        supScroll.onChanged();
        addRenderableWidget(supScroll);
        addRenderableWidget(supLabel);

        // 3. Target Wire Height (6 real CEE node height presets: +5.03 b LOW .. +7.38 b STD)
        heightLabel = new Label(x + 114, y + 84, Component.empty()).withShadow();
        CatenaryStringerState.WireHeightPreset[] presets = CatenaryStringerState.WireHeightPreset.values();
        List<Component> heightOptions = new ArrayList<>(presets.length);
        for (CatenaryStringerState.WireHeightPreset preset : presets) {
            heightOptions.add(Component.translatable(
                    "gui.bullet_train.stringer.height.option",
                    preset.formattedMeters(),
                    Component.translatable(preset.styleTranslationKey())
            ));
        }
        SelectionScrollInput heightScroll = (SelectionScrollInput) new SelectionScrollInput(x + 108, y + 78, 126, 18)
                .forOptions(heightOptions)
                .titled(Component.translatable("gui.bullet_train.stringer.height.title"))
                .writingTo(heightLabel)
                .calling(idx -> this.wireHeightOffset = presets[idx].encodedValue())
                .setState(CatenaryStringerState.WireHeightPreset.fromEncoded(this.wireHeightOffset).ordinal());
        heightScroll.onChanged();
        addRenderableWidget(heightScroll);
        addRenderableWidget(heightLabel);

        // Undo Last Deployment button
        IconButton undoBtn = new IconButton(x + 14, y + WINDOW_H - 28, AllIcons.I_REFRESH);
        undoBtn.withCallback(() -> {
            ModNetworking.sendCatenaryStringerActionToServer(CatenaryStringerActionPayload.undoLast());
            onClose();
        });
        undoBtn.setToolTip(Component.translatable("gui.bullet_train.stringer.undo"));
        addRenderableWidget(undoBtn);

        // Cancel button
        IconButton cancelBtn = new IconButton(x + WINDOW_W - 54, y + WINDOW_H - 28, AllIcons.I_TRASH);
        cancelBtn.withCallback(this::onClose);
        cancelBtn.setToolTip(Component.translatable("gui.bullet_train.cant_config.cancel"));
        addRenderableWidget(cancelBtn);

        // Confirm / Apply Settings button
        IconButton confirmBtn = new IconButton(x + WINDOW_W - 30, y + WINDOW_H - 28, AllIcons.I_CONFIRM);
        confirmBtn.withCallback(() -> {
            ModNetworking.sendCatenaryStringerActionToServer(
                    CatenaryStringerActionPayload.updateSettings(connectionMode, supportMode, wireHeightOffset)
            );
            onClose();
        });
        confirmBtn.setToolTip(Component.translatable("gui.bullet_train.cant_config.confirm"));
        addRenderableWidget(confirmBtn);
    }

    @Override
    protected void renderWindow(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
        int x = guiLeft;
        int y = guiTop;

        graphics.fill(x, y, x + WINDOW_W, y + WINDOW_H, 0xE618202B);
        graphics.renderOutline(x, y, WINDOW_W, WINDOW_H, 0xFF38D9FF);
        graphics.fill(x + 1, y + 1, x + WINDOW_W - 1, y + 20, 0xFF1F2D3D);

        graphics.drawCenteredString(font, title, x + WINDOW_W / 2, y + 6, 0xFFFFFF);
        graphics.drawString(font, Component.translatable("gui.bullet_train.stringer.conn.label"), x + 12, y + 31, 0xD0D8E0, false);
        graphics.drawString(font, Component.translatable("gui.bullet_train.stringer.sup.label"), x + 12, y + 57, 0xD0D8E0, false);
        graphics.drawString(font, Component.translatable("gui.bullet_train.stringer.height.label"), x + 12, y + 83, 0xD0D8E0, false);
        graphics.drawString(font, Component.translatable("gui.bullet_train.stringer.undo_hint"), x + 38, y + WINDOW_H - 23, 0x99CCEE, false);
    }
}
