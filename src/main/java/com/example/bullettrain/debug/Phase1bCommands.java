package com.example.bullettrain.debug;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.example.bullettrain.track.CantEdgeConfig;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Debug &amp; automated verification commands under {@code /btdebug phase1b ...}:
 * <ul>
 *   <li>{@code /btdebug phase1b start <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase1b stop}</li>
 *   <li>{@code /btdebug phase1b set_bogey <standard|high_speed|passive|active|auto>}</li>
 *   <li>{@code /btdebug phase1b set_cant <degrees> <transition_len> [auto|zero|continuous]}</li>
 *   <li>{@code /btdebug phase1b build_hsr_course [cant_deg] [lt_blocks]}</li>
 *   <li>{@code /btdebug phase1b build_conv_course}</li>
 *   <li>{@code /btdebug phase1b status}</li>
 * </ul>
 */
public final class Phase1bCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase1bCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase1b")
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .executes(ctx -> startRecording(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "test_id"),
                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                        )))))
                                .then(Commands.literal("stop")
                                        .executes(ctx -> stopRecording(ctx.getSource())))
                                .then(Commands.literal("set_bogey")
                                        .then(Commands.argument("tier", StringArgumentType.word())
                                                .executes(ctx -> setBogeyTier(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "tier")
                                                ))))
                                .then(Commands.literal("set_cant")
                                        .then(Commands.argument("degrees", DoubleArgumentType.doubleArg(-15.0, 15.0))
                                                .then(Commands.argument("transition_len", DoubleArgumentType.doubleArg(2.0, 128.0))
                                                        .executes(ctx -> setCantAllHsrCurves(
                                                                ctx.getSource(),
                                                                DoubleArgumentType.getDouble(ctx, "degrees"),
                                                                DoubleArgumentType.getDouble(ctx, "transition_len"),
                                                                "auto"
                                                        ))
                                                        .then(Commands.argument("mode", StringArgumentType.word())
                                                                .executes(ctx -> setCantAllHsrCurves(
                                                                        ctx.getSource(),
                                                                        DoubleArgumentType.getDouble(ctx, "degrees"),
                                                                        DoubleArgumentType.getDouble(ctx, "transition_len"),
                                                                        StringArgumentType.getString(ctx, "mode")
                                                                ))))))
                                .then(Commands.literal("build_hsr_course")
                                        .executes(ctx -> buildHsrCourse(ctx.getSource(), 10.0, 32.0))
                                        .then(Commands.argument("cant_deg", DoubleArgumentType.doubleArg(0.0, 12.0))
                                                .then(Commands.argument("lt_blocks", DoubleArgumentType.doubleArg(2.0, 64.0))
                                                        .executes(ctx -> buildHsrCourse(
                                                                ctx.getSource(),
                                                                DoubleArgumentType.getDouble(ctx, "cant_deg"),
                                                                DoubleArgumentType.getDouble(ctx, "lt_blocks")
                                                        )))))
                                .then(Commands.literal("build_conv_course")
                                        .executes(ctx -> buildConvCourse(ctx.getSource())))
                                .then(Commands.literal("select")
                                        .then(Commands.argument("consist", StringArgumentType.word())
                                                .executes(ctx -> selectConsist(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "consist")
                                                ))))
                                .then(Commands.literal("status")
                                        .executes(ctx -> showStatus(ctx.getSource()))))
        );
    }

    private int selectConsist(CommandSourceStack src, String prefix) {
        String msg = orchestrator.selectTargetConsist(prefix);
        src.sendSuccess(() -> Component.literal("[Phase1B] " + msg), true);
        return 1;
    }

    private int startRecording(CommandSourceStack src, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase1bRecording(src.getServer(), testId, runNo);
            src.sendSuccess(() -> Component.literal("[Phase1B] Recording started: " + file.toAbsolutePath()), true);
            return 1;
        } catch (IOException e) {
            src.sendFailure(Component.literal("[Phase1B] Failed to start recording: " + e.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack src) {
        Path closed = orchestrator.stopPhase1bRecording();
        if (closed == null) {
            src.sendSuccess(() -> Component.literal("[Phase1B] No active Phase 1B recording."), false);
            return 0;
        }
        src.sendSuccess(() -> Component.literal("[Phase1B] Recording stopped: " + closed.toAbsolutePath()), true);
        return 1;
    }

    private int setBogeyTier(CommandSourceStack src, String rawTier) {
        if ("auto".equalsIgnoreCase(rawTier) || "clear".equalsIgnoreCase(rawTier)) {
            int n = orchestrator.setBogeyTierOverrideAll(null);
            src.sendSuccess(() -> Component.literal("[Phase1B] Cleared bogey tier override (auto block detection) for " + n + " consist(s)."), true);
            return 1;
        }
        BogeyTier tier = BogeyTier.parseSafe(rawTier);
        int n = orchestrator.setBogeyTierOverrideAll(tier);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase1B] Set bogey tier override=%s (comfort=%.2f, derail=%.2f, maxTilt=%.1fdeg, hunting>%.1fb/s) for %d consist(s).",
                tier.wireName(),
                tier.comfortTiltFactor(),
                tier.derailTiltFactor(),
                Math.toDegrees(tier.maxTiltRad()),
                tier.huntingThresholdBps(),
                n
        )), true);
        return 1;
    }

    private int setCantAllHsrCurves(CommandSourceStack src, double degrees, double lt, String modeStr) {
        ServerLevel level = src.getLevel();
        CantEdgeConfig.BoundaryMode mode = CantEdgeConfig.BoundaryMode.parseSafe(modeStr);
        int updated = Phase1bTrackBuilder.updateAllHighSpeedCurvesCant(level, degrees, lt, mode);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase1B] Updated cant=%.2f deg, L_t=%.1f b, mode=%s across %d HSR curve edge(s) (1-hop recalculated & synced).",
                degrees, lt, mode.wireName(), updated
        )), true);
        return 1;
    }

    private int buildHsrCourse(CommandSourceStack src, double cantDeg, double lt) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        ServerLevel level = src.getLevel();
        BlockPos origin = new BlockPos(0, -60, 120);
        Phase1bTrackBuilder.CourseResult res = Phase1bTrackBuilder.buildHsrCurveTurnoutCourse(level, origin, cantDeg, lt);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase1B] Built HSR Curve+Turnout course: start=%s midJunction=%s turnout=%s end=%s curveEdges=%d oneHop=%d nodes=%d",
                res.startPos().toShortString(),
                res.curveMidJunctionPos().toShortString(),
                res.turnoutPos().toShortString(),
                res.endPos().toShortString(),
                res.curveEdgesConfigured(),
                res.oneHopUpdatedEdges(),
                res.graphNodeCount()
        )), true);
        return 1;
    }

    private int buildConvCourse(CommandSourceStack src) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        ServerLevel level = src.getLevel();
        BlockPos origin = new BlockPos(0, -60, 360);
        Phase1bTrackBuilder.CourseResult res = Phase1bTrackBuilder.buildConventionalCurveCourse(level, origin);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase1B] Built Conventional Tight Curve course (R~=32b, 0 deg cant): start=%s mid=%s end=%s nodes=%d",
                res.startPos().toShortString(),
                res.curveMidJunctionPos().toShortString(),
                res.endPos().toShortString(),
                res.graphNodeCount()
        )), true);
        return 1;
    }

    private boolean verifySafeOfflineWorldEdit(CommandSourceStack src) {
        if (orchestrator.isAnyRecordingActive()) {
            src.sendFailure(Component.literal("[Phase1B] REFUSED: cannot edit tracks while telemetry recording is active."));
            return false;
        }
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : orchestrator.activeTrainIds()) {
            double v = orchestrator.physicsBridge().getLastMeasuredSpeedBps(id);
            if (v > stopThreshold) {
                src.sendFailure(Component.literal(String.format(
                        Locale.ROOT,
                        "[Phase1B] REFUSED: train %s is moving (v=%.2f b/s); stop all trains before building test tracks.",
                        id.toString().substring(0, 8), v
                )));
                return false;
            }
        }
        return true;
    }

    private int showStatus(CommandSourceStack src) {
        src.sendSuccess(() -> Component.literal("[Phase1B] " + orchestrator.formatPhase1bStatus(src.getLevel())), false);
        return 1;
    }
}
