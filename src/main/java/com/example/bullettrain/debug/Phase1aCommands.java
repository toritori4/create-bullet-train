package com.example.bullettrain.debug;

import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Registers Phase 1 Stage 1A verification commands under {@code /btdebug phase1a ...}
 * (Phase 1 Instructions §3.1).
 *
 * <p>Requires permission level 2 (OP / Dedicated Server console).
 */
public final class Phase1aCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase1aCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase1a")
                                // /btdebug phase1a start <test_id> <run_no>
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> {
                                                            String testId = StringArgumentType.getString(ctx, "test_id");
                                                            int runNo = IntegerArgumentType.getInteger(ctx, "run_no");
                                                            try {
                                                                Path file = orchestrator.startPhase1aRecording(
                                                                        ctx.getSource().getServer(),
                                                                        testId,
                                                                        runNo
                                                                );
                                                                ctx.getSource().sendSuccess(
                                                                        () -> Component.literal("[Phase1A] Recording started: " + file.toAbsolutePath()),
                                                                        true
                                                                );
                                                                return 1;
                                                            } catch (IOException e) {
                                                                ctx.getSource().sendFailure(
                                                                        Component.literal("[Phase1A] Failed to start recording: " + e.getMessage())
                                                                );
                                                                return 0;
                                                            }
                                                        }))))
                                // /btdebug phase1a stop
                                .then(Commands.literal("stop")
                                        .executes(ctx -> {
                                            long rows = orchestrator.phase1aTelemetryLogger().rowsWritten();
                                            Path closed = orchestrator.stopPhase1aRecording();
                                            if (closed == null) {
                                                ctx.getSource().sendSuccess(
                                                        () -> Component.literal("[Phase1A] No active recording session."),
                                                        false
                                                );
                                                return 0;
                                            }
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase1A] Recording stopped (" + rows + " rows): " + closed.toAbsolutePath()),
                                                    true
                                            );
                                            return 1;
                                        }))
                                // /btdebug phase1a set_breaker <auto|open|close|tie_open>
                                .then(Commands.literal("set_breaker")
                                        .then(Commands.literal("auto")
                                                .executes(ctx -> executeSetBreaker(ctx.getSource(), HvBusCoupler.BreakerMode.AUTO)))
                                        .then(Commands.literal("open")
                                                .executes(ctx -> executeSetBreaker(ctx.getSource(), HvBusCoupler.BreakerMode.OPEN)))
                                        .then(Commands.literal("close")
                                                .executes(ctx -> executeSetBreaker(ctx.getSource(), HvBusCoupler.BreakerMode.CLOSE)))
                                        .then(Commands.literal("tie_open")
                                                .executes(ctx -> executeSetBreaker(ctx.getSource(), HvBusCoupler.BreakerMode.TIE_OPEN))))
                                // /btdebug phase1a bench_load <target_bps|off>
                                .then(Commands.literal("bench_load")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    int count = orchestrator.setBenchLoadAll(null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase1A] Disabled CEE electric propulsion bench load for " + count + " consist(s)."),
                                                            true
                                                    );
                                                    return count;
                                                }))
                                        .then(Commands.argument("target_bps", DoubleArgumentType.doubleArg(0.0, 200.0))
                                                .executes(ctx -> {
                                                    double target = DoubleArgumentType.getDouble(ctx, "target_bps");
                                                    int count = orchestrator.setBenchLoadAll(target <= 0.0 ? null : target);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    target <= 0.0
                                                                            ? "[Phase1A] Disabled CEE electric propulsion bench load for " + count + " consist(s)."
                                                                            : String.format(Locale.ROOT, "[Phase1A] Set CEE electric propulsion target %.2f b/s for %d consist(s).", target, count)
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase1a set_power_scale <scale|default>
                                .then(Commands.literal("set_power_scale")
                                        .then(Commands.literal("default")
                                                .executes(ctx -> {
                                                    Phase1Config.setRuntimePowerScaleOverride(null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(String.format(
                                                                    Locale.ROOT,
                                                                    "[Phase1A] Reset mechanical_power_scale override -> config default (%.2f).",
                                                                    Phase1Config.mechanicalPowerScale()
                                                            )),
                                                            true
                                                    );
                                                    return 1;
                                                }))
                                        .then(Commands.argument("scale", DoubleArgumentType.doubleArg(0.01, 1000.0))
                                                .executes(ctx -> {
                                                    double scale = DoubleArgumentType.getDouble(ctx, "scale");
                                                    Phase1Config.setRuntimePowerScaleOverride(scale);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(String.format(
                                                                    Locale.ROOT,
                                                                    "[Phase1A] Set runtime mechanical_power_scale = %.2f.",
                                                                    scale
                                                            )),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                // /btdebug phase1a set_chunk_opt <on|off>
                                .then(Commands.literal("set_chunk_opt")
                                        .then(Commands.literal("on")
                                                .executes(ctx -> {
                                                    Phase1Config.setRuntimeChunkOptOverride(true);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase1A] Enabled 3-point multi-car chunk compression (chunk_opt=on)."),
                                                            true
                                                    );
                                                    return 1;
                                                }))
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    Phase1Config.setRuntimeChunkOptOverride(false);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase1A] Disabled 3-point multi-car chunk compression (chunk_opt=off, Phase 0A/0B baseline)."),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                // /btdebug phase1a set_tag <label|auto>
                                .then(Commands.literal("set_tag")
                                        .then(Commands.argument("label", StringArgumentType.word())
                                                .executes(ctx -> {
                                                    String label = StringArgumentType.getString(ctx, "label");
                                                    orchestrator.setManualBenchTag(label);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase1A] Set bench_tag=" + label),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                // /btdebug phase1a status
                                .then(Commands.literal("status")
                                        .executes(ctx -> {
                                            String status = orchestrator.formatPhase1aStatus(ctx.getSource().getLevel());
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase1A] " + status),
                                                    false
                                            );
                                            return 1;
                                        }))));
    }

    private int executeSetBreaker(CommandSourceStack source, HvBusCoupler.BreakerMode mode) {
        int count = orchestrator.setBreakerModeAll(mode);
        source.sendSuccess(
                () -> Component.literal("[Phase1A] Set HV bus breaker mode=" + mode.wireName() + " for " + count + " consist(s)."),
                true
        );
        return count;
    }
}
