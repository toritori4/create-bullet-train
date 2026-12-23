package com.example.bullettrain.client.gui;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.client.visual.CantPreviewEffect;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.network.UpdateTrackCantPayload;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.ClientTrackCantCache;
import com.example.bullettrain.track.TrackEdgeKey;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.foundation.gui.AllIcons;
import com.simibubi.create.foundation.gui.widget.IconButton;
import com.simibubi.create.foundation.gui.widget.Label;
import com.simibubi.create.foundation.gui.widget.ScrollInput;
import com.simibubi.create.foundation.gui.widget.SelectionScrollInput;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.lib.visualization.VisualizationHelper;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;
import net.createmod.catnip.gui.AbstractSimiScreen;
import net.createmod.catnip.outliner.Outliner;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Create-style wrench configuration screen for {@code HighSpeedTrackBlock} continuous cant editing
 * (Spec v1.2 §4.2, Phase 1 Stage 1B §4.1, Probe Report §3.3).
 *
 * <p>Built on {@link AbstractSimiScreen} with {@code isPauseScreen() == false} so the player sees live
 * 2-layer preview in the world behind the dialog:
 * <ol>
 *   <li>Flywheel {@link CantPreviewEffect} showing tentative canted ties/rails/foundation skirt.</li>
 *   <li>Catnip {@link Outliner} highlighting track centerline, transition zone boundaries ({@code L_t}),
 *       and banked rail elevation vectors.</li>
 * </ol>
 */
public final class CantConfigScreen extends AbstractSimiScreen {
    private static final int WINDOW_W = 264;
    private static final int WINDOW_H = 166;

    private final Level level;
    private final BlockPos anchorPos;
    private final TrackEdgeKey edgeKey;
    @Nullable
    private final BezierConnection targetCurve;
    private final boolean isCanonBezier;
    private final double sampledMeanSignedCurv;
    private final double sampledSharpestAbsCurv;
    private final double sampledSignedCurvAtSharpest;
    private final double edgeLength;

    // Editable state (cant stored in half-degree integer ticks: -24..+24 -> -12.0 deg..+12.0 deg)
    private int cantHalfDeg;
    private int transitionLengthBlocks;
    private CantEdgeConfig.BoundaryMode boundaryMode;
    private boolean applyContinuousCurve = true;
    private boolean autoEquilibriumSelected = false;

    private ScrollInput cantScroll;
    private Label cantLabel;
    private ScrollInput transitionScroll;
    private Label transitionLabel;
    private SelectionScrollInput boundaryScroll;
    private Label boundaryLabel;
    private IconButton autoButton;
    private IconButton continuousButton;
    private IconButton confirmButton;
    private IconButton cancelButton;

    @Nullable
    private CantPreviewEffect previewEffect;

    public CantConfigScreen(
            Level level,
            BlockPos anchorPos,
            TrackEdgeKey edgeKey,
            @Nullable BezierConnection targetCurve
    ) {
        super(Component.translatable("gui.bullet_train.cant_config.title"));
        this.level = level;
        this.anchorPos = anchorPos;
        this.edgeKey = edgeKey;
        this.targetCurve = targetCurve;
        this.isCanonBezier = targetCurve == null || TrackEdgeKey.isBezierCanonicalDirection(level.dimension(), targetCurve);

        double meanK = 0.0;
        double sharpK = 0.0;
        double sharpSignedK = 0.0;
        double len = 16.0;
        if (targetCurve != null) {
            len = Math.max(1.0, targetCurve.getLength());
            double sum = 0.0;
            for (int i = 0; i <= 16; i++) {
                double k = CantMath.sampleBezierSignedCurvature(targetCurve, i / 16.0);
                // Convert into canonical edge orientation sign
                double canonK = this.isCanonBezier ? k : -k;
                sum += canonK;
                if (Math.abs(canonK) > sharpK) {
                    sharpK = Math.abs(canonK);
                    sharpSignedK = canonK;
                }
            }
            meanK = sum / 17.0;
        }
        this.sampledMeanSignedCurv = meanK;
        this.sampledSharpestAbsCurv = sharpK;
        this.sampledSignedCurvAtSharpest = sharpSignedK;
        this.edgeLength = len;

        CantEdgeConfig existing = ClientTrackCantCache.get(edgeKey);
        int maxHalfDeg = Math.max(2, (int) Math.round(Math.toDegrees(Phase1Config.cantMaxRad()) * 2.0));
        if (existing != null) {
            this.cantHalfDeg = Mth.clamp((int) Math.round(Math.toDegrees(existing.midCantRad()) * 2.0), -maxHalfDeg, maxHalfDeg);
            this.transitionLengthBlocks = Mth.clamp((int) Math.round(existing.transitionLength()), 2, 64);
            this.boundaryMode = existing.boundaryMode();
        } else {
            this.cantHalfDeg = 0;
            this.transitionLengthBlocks = Mth.clamp((int) Math.round(Phase1Config.cantDefaultTransitionLength()), 2, 64);
            this.boundaryMode = CantEdgeConfig.BoundaryMode.AUTO;
        }
    }

    @Override
    protected void init() {
        setWindowSize(WINDOW_W, WINDOW_H);
        super.init();

        int x = guiLeft;
        int y = guiTop;
        int maxHalfDeg = Math.max(2, (int) Math.round(Math.toDegrees(Phase1Config.cantMaxRad()) * 2.0));

        // 1. Cant angle scroll input (-12.0 deg .. +12.0 deg in 0.5 deg steps)
        this.cantLabel = new Label(x + 124, y + 31, Component.empty()).withShadow();
        this.cantScroll = new ScrollInput(x + 118, y + 26, 76, 18)
                .withRange(-maxHalfDeg, maxHalfDeg + 1)
                .withShiftStep(4)
                .titled(Component.translatable("gui.bullet_train.cant_config.cant_angle.title"))
                .format(v -> Component.literal(String.format(Locale.ROOT, "%+.1f\u00B0", v * 0.5)))
                .writingTo(this.cantLabel)
                .calling(v -> {
                    this.cantHalfDeg = v;
                    this.autoEquilibriumSelected = false;
                    refreshPreview();
                });
        this.cantScroll.setState(this.cantHalfDeg);
        this.cantScroll.onChanged();

        // 2. Transition length Lt scroll input (2..64 blocks)
        this.transitionLabel = new Label(x + 124, y + 55, Component.empty()).withShadow();
        this.transitionScroll = new ScrollInput(x + 118, y + 50, 76, 18)
                .withRange(2, 65)
                .withShiftStep(4)
                .titled(Component.translatable("gui.bullet_train.cant_config.transition_length.title"))
                .format(v -> Component.literal(v + " b"))
                .writingTo(this.transitionLabel)
                .calling(v -> {
                    this.transitionLengthBlocks = v;
                    refreshPreview();
                });
        this.transitionScroll.setState(this.transitionLengthBlocks);
        this.transitionScroll.onChanged();

        // 3. Boundary continuity mode selector (AUTO / ZERO / CONTINUOUS)
        this.boundaryLabel = new Label(x + 124, y + 79, Component.empty()).withShadow();
        this.boundaryScroll = (SelectionScrollInput) new SelectionScrollInput(x + 118, y + 74, 134, 18)
                .forOptions(List.of(
                        Component.translatable("gui.bullet_train.cant_config.mode.auto"),
                        Component.translatable("gui.bullet_train.cant_config.mode.zero"),
                        Component.translatable("gui.bullet_train.cant_config.mode.continuous")
                ))
                .titled(Component.translatable("gui.bullet_train.cant_config.boundary_mode.title"))
                .writingTo(this.boundaryLabel)
                .calling(ord -> {
                    this.boundaryMode = CantEdgeConfig.BoundaryMode.fromOrdinalSafe(ord);
                    refreshPreview();
                });
        this.boundaryScroll.setState(this.boundaryMode.ordinal());
        this.boundaryScroll.onChanged();

        // 4. Auto equilibrium cant button
        this.autoButton = new IconButton(x + 200, y + 26, AllIcons.I_REFRESH);
        this.autoButton.setToolTip(Component.translatable(
                "gui.bullet_train.cant_config.auto_equilibrium",
                String.format(Locale.ROOT, "%.0f", Phase1Config.cantDesignSpeedBps())
        ));
        this.autoButton.withCallback(() -> {
            double eqRad = CantMath.equilibriumCantRad(
                    this.sampledMeanSignedCurv,
                    Phase1Config.cantDesignSpeedBps(),
                    Phase1Config.cantMaxRad()
            );
            int halfDeg = Mth.clamp((int) Math.round(Math.toDegrees(eqRad) * 2.0), -maxHalfDeg, maxHalfDeg);
            this.cantHalfDeg = halfDeg;
            this.cantScroll.setState(halfDeg);
            this.cantScroll.onChanged();
            // B-26: Set AFTER cantScroll.onChanged() because the scroll callback clears autoEquilibriumSelected
            this.autoEquilibriumSelected = true;
            refreshPreview();
        });

        // 5. Continuous curve batch-apply toggle button
        this.continuousButton = new IconButton(x + 200, y + 50, AllIcons.I_ACTIVE);
        this.continuousButton.green = this.applyContinuousCurve;
        updateContinuousTooltip();
        this.continuousButton.withCallback(() -> {
            this.applyContinuousCurve = !this.applyContinuousCurve;
            this.continuousButton.green = this.applyContinuousCurve;
            updateContinuousTooltip();
            refreshPreview();
        });

        // 6. Confirm / Cancel buttons
        this.confirmButton = new IconButton(x + WINDOW_W - 28, y + WINDOW_H - 26, AllIcons.I_CONFIRM);
        this.confirmButton.setToolTip(Component.translatable("gui.bullet_train.cant_config.confirm"));
        this.confirmButton.withCallback(this::confirmAndSend);

        this.cancelButton = new IconButton(x + WINDOW_W - 52, y + WINDOW_H - 26, AllIcons.I_CONFIG_DISCARD);
        this.cancelButton.setToolTip(Component.translatable("gui.bullet_train.cant_config.cancel"));
        this.cancelButton.withCallback(this::onClose);

        addRenderableWidgets(
                this.cantScroll,
                this.cantLabel,
                this.transitionScroll,
                this.transitionLabel,
                this.boundaryScroll,
                this.boundaryLabel,
                this.autoButton,
                this.continuousButton,
                this.confirmButton,
                this.cancelButton
        );

        attachPreviewEffect();
        refreshPreview();
    }

    private void updateContinuousTooltip() {
        this.continuousButton.setToolTip(Component.translatable(
                this.applyContinuousCurve
                        ? "gui.bullet_train.cant_config.batch_on"
                        : "gui.bullet_train.cant_config.batch_off"
        ));
    }

    private CantEdgeConfig buildTentativePreviewConfig() {
        double midRad = Math.toRadians(this.cantHalfDeg * 0.5);
        CantEdgeConfig existing = ClientTrackCantCache.get(edgeKey);
        double startRad = (this.boundaryMode == CantEdgeConfig.BoundaryMode.ZERO)
                ? 0.0
                : (existing != null && existing.startCantRad() * midRad > 0.0 ? existing.startCantRad() : 0.0);
        double endRad = (this.boundaryMode == CantEdgeConfig.BoundaryMode.ZERO)
                ? 0.0
                : (existing != null && existing.endCantRad() * midRad > 0.0 ? existing.endCantRad() : 0.0);
        return new CantEdgeConfig(
                startRad,
                midRad,
                endRad,
                this.transitionLengthBlocks,
                this.boundaryMode,
                existing != null && existing.startTurnoutForcedZero(),
                existing != null && existing.endTurnoutForcedZero(),
                existing != null && existing.intersectionForcedZero(),
                this.sampledSharpestAbsCurv,
                this.edgeLength
        );
    }

    private void attachPreviewEffect() {
        if (this.targetCurve != null && VisualizationManager.supportsVisualization(this.level)) {
            this.previewEffect = new CantPreviewEffect(
                    this.level,
                    List.of(this.targetCurve),
                    buildTentativePreviewConfig()
            );
            VisualizationHelper.queueAdd(this.previewEffect);
        }
    }

    private void refreshPreview() {
        if (this.previewEffect != null) {
            this.previewEffect.setPreviewConfig(buildTentativePreviewConfig());
            VisualizationHelper.queueUpdate(this.previewEffect);
        }
    }

    private void confirmAndSend() {
        double midRad = Math.toRadians(this.cantHalfDeg * 0.5);
        ModNetworking.sendUpdateTrackCantToServer(new UpdateTrackCantPayload(
                this.anchorPos,
                this.edgeKey,
                midRad,
                this.transitionLengthBlocks,
                this.boundaryMode,
                this.applyContinuousCurve,
                this.autoEquilibriumSelected
        ));
        onClose();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.targetCurve != null) {
            emitOutlinerPreview(buildTentativePreviewConfig());
        }
    }

    private void emitOutlinerPreview(CantEdgeConfig cfg) {
        if (this.targetCurve == null) {
            return;
        }
        int steps = 16;
        Vec3 prev = null;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double s = t * this.edgeLength;
            double theta = cfg.evaluateDirectedCantRad(this.isCanonBezier, s);
            double lift = CantMath.innerRailLiftBlocks(theta);
            Vec3 p = this.targetCurve.getPosition(t).add(0.0, lift + 0.15, 0.0);
            if (prev != null) {
                boolean inTransition = s < cfg.transitionLength() || s > (this.edgeLength - cfg.transitionLength());
                int color = inTransition ? 0xFFAA00 : 0x33DDFF;
                Outliner.getInstance()
                        .showLine("bt_cant_preview_seg_" + i, prev, p)
                        .colored(color)
                        .lineWidth(1.0f / 12.0f);
            }
            prev = p;
        }
    }

    @Override
    public void removed() {
        super.removed();
        if (this.previewEffect != null) {
            VisualizationHelper.queueRemove(this.previewEffect);
            this.previewEffect = null;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void renderWindow(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
        int x = guiLeft;
        int y = guiTop;

        // Clean Create-styled dark slate panel with brass-accented header border
        graphics.fill(x, y, x + WINDOW_W, y + WINDOW_H, 0xE622262E);
        graphics.fill(x, y, x + WINDOW_W, y + 18, 0xFF333B4A);
        graphics.renderOutline(x, y, WINDOW_W, WINDOW_H, 0xFFCBA052);

        graphics.drawString(font, this.title, x + 8, y + 5, 0xFFF5E6C4, true);

        graphics.drawString(font, Component.translatable("gui.bullet_train.cant_config.cant_angle"), x + 10, y + 31, 0xFFD8DEE9, false);
        graphics.drawString(font, Component.translatable("gui.bullet_train.cant_config.transition_length"), x + 10, y + 55, 0xFFD8DEE9, false);
        graphics.drawString(font, Component.translatable("gui.bullet_train.cant_config.boundary_mode"), x + 10, y + 79, 0xFFD8DEE9, false);

        // Input box frames
        graphics.renderOutline(x + 118, y + 26, 76, 18, 0xFF6B778D);
        graphics.renderOutline(x + 118, y + 50, 76, 18, 0xFF6B778D);
        graphics.renderOutline(x + 118, y + 74, 134, 18, 0xFF6B778D);

        // Engineering telemetry summary
        CantEdgeConfig previewCfg = buildTentativePreviewConfig();
        double rollSpeedLim = previewCfg.rollRateSpeedLimitBps();
        double radius = this.sampledSharpestAbsCurv > CantMath.CURVATURE_EPS
                ? (1.0 / this.sampledSharpestAbsCurv)
                : Double.POSITIVE_INFINITY;
        double refCurv = Math.abs(this.sampledSignedCurvAtSharpest) > CantMath.CURVATURE_EPS
                ? this.sampledSignedCurvAtSharpest
                : this.sampledMeanSignedCurv;
        double sameSignCant = Math.abs(refCurv) > CantMath.CURVATURE_EPS
                ? (refCurv >= 0.0 ? previewCfg.midCantRad() : -previewCfg.midCantRad())
                : 0.0;
        double curveSpeedLim = CantMath.maxCurveSpeedBps(this.sampledSharpestAbsCurv, sameSignCant, 0.0, 0.0, true);
        double liftY = CantMath.innerRailLiftBlocks(previewCfg.midCantRad());

        int infoY = y + 101;
        Component radiusComp = Double.isFinite(radius)
                ? Component.literal(String.format(Locale.ROOT, "%.1fb", radius))
                : Component.translatable("gui.bullet_train.cant_config.straight");
        Component rollLimComp = Double.isFinite(rollSpeedLim)
                ? Component.literal(String.format(Locale.ROOT, "%.1f b/s", rollSpeedLim))
                : Component.translatable("gui.bullet_train.cant_config.unlimited");
        Component curveLimComp = Double.isFinite(curveSpeedLim)
                ? Component.literal(String.format(Locale.ROOT, "%.1f b/s", curveSpeedLim))
                : Component.translatable("gui.bullet_train.cant_config.unlimited");

        Component line1 = Component.translatable(
                "gui.bullet_train.cant_config.info_geom",
                radiusComp,
                String.format(Locale.ROOT, "%.1f", this.edgeLength),
                String.format(Locale.ROOT, "%.2f", liftY)
        );
        Component line2 = Component.translatable(
                "gui.bullet_train.cant_config.info_limits",
                rollLimComp,
                curveLimComp
        );
        graphics.drawString(font, line1, x + 10, infoY, 0xFF9BE7FF, false);
        graphics.drawString(font, line2, x + 10, infoY + 12, 0xFFFFD479, false);

        if (previewCfg.anyTurnoutOrIntersection()) {
            graphics.drawString(font, Component.translatable("gui.bullet_train.cant_config.turnout_warning"), x + 10, infoY + 26, 0xFFFF7B7B, false);
        } else {
            graphics.drawString(font, Component.translatable("gui.bullet_train.cant_config.hint"), x + 10, infoY + 26, 0xFFA5B1C2, false);
        }
    }
}
