package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.CatenaryTapStrategy;
import com.example.bullettrain.control.Phase0aOrchestrator;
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
 * Registers Phase 0B verification commands under {@code /btdebug phase0b ...} (Phase 0B §3.4).
 *
 * <p>Requires permission level 2 (OP / Dedicated Server console).
 */
public final class Phase0bCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase0bCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase0b")
                                // /btdebug phase0b start <test_id> <run_no>
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> {
                                                            String testId = StringArgumentType.getString(ctx, "test_id");
                                                            int runNo = IntegerArgumentType.getInteger(ctx, "run_no");
                                                            try {
                                                                Path file = orchestrator.startPhase0bRecording(
                                                                        ctx.getSource().getServer(),
                                                                        testId,
                                                                        runNo
                                                                );
                                                                ctx.getSource().sendSuccess(
                                                                        () -> Component.literal("[Phase0B] Recording started: " + file.toAbsolutePath()),
                                                                        true
                                                                );
                                                                return 1;
                                                            } catch (IOException e) {
                                                                ctx.getSource().sendFailure(
                                                                        Component.literal("[Phase0B] Failed to start recording: " + e.getMessage())
                                                                );
                                                                return 0;
                                                            }
                                                        }))))
                                // /btdebug phase0b stop
                                .then(Commands.literal("stop")
                                        .executes(ctx -> {
                                            long rows = orchestrator.phase0bTelemetryLogger().rowsWritten();
                                            Path closed = orchestrator.stopPhase0bRecording();
                                            if (closed == null) {
                                                ctx.getSource().sendSuccess(
                                                        () -> Component.literal("[Phase0B] No active recording session."),
                                                        false
                                                );
                                                return 0;
                                            }
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase0B] Recording stopped (" + rows + " rows): " + closed.toAbsolutePath()),
                                                    true
                                            );
                                            return 1;
                                        }))
                                // /btdebug phase0b delay_solver <ticks>
                                .then(Commands.literal("delay_solver")
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(0, 200))
                                                .executes(ctx -> {
                                                    int ticks = IntegerArgumentType.getInteger(ctx, "ticks");
                                                    int count = orchestrator.injectSolverDelayAll(ticks);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    ticks == 0
                                                                            ? "[Phase0B] Cleared artificial solver delay for " + count + " train(s)."
                                                                            : "[Phase0B] Injected non-blocking solver delay (" + ticks + " tick(s)) for " + count + " train(s)."
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0b force_disconnect <ticks>
                                .then(Commands.literal("force_disconnect")
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(0, 200))
                                                .executes(ctx -> {
                                                    int ticks = IntegerArgumentType.getInteger(ctx, "ticks");
                                                    int count = orchestrator.injectForceDisconnectAll(ticks);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    ticks == 0
                                                                            ? "[Phase0B] Cleared forced pantograph disconnect for " + count + " train(s)."
                                                                            : "[Phase0B] Injected forced pantograph disconnect (" + ticks + " tick(s)) for " + count + " train(s)."
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0b regen_inject <watts> [parallel_load|no_load]
                                .then(Commands.literal("regen_inject")
                                        .then(Commands.argument("watts", DoubleArgumentType.doubleArg(0.0, 20_000_000.0))
                                                .executes(ctx -> {
                                                    double watts = DoubleArgumentType.getDouble(ctx, "watts");
                                                    int count = orchestrator.setRegenInjectAll(watts, null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    watts <= 0.0
                                                                            ? "[Phase0B] Disabled test reverse-feed source for " + count + " train(s)."
                                                                            : String.format(Locale.ROOT, "[Phase0B] Enabled Norton test reverse-feed source (%.0f W) for %d train(s).", watts, count)
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })
                                                .then(Commands.literal("parallel_load")
                                                        .executes(ctx -> {
                                                            double watts = DoubleArgumentType.getDouble(ctx, "watts");
                                                            int count = orchestrator.setRegenInjectAll(watts, "regen_parallel_load");
                                                            ctx.getSource().sendSuccess(
                                                                    () -> Component.literal(String.format(
                                                                            Locale.ROOT,
                                                                            "[Phase0B] Enabled Norton test reverse-feed source (%.0f W, tag=regen_parallel_load) for %d train(s).",
                                                                            watts,
                                                                            count
                                                                    )),
                                                                    true
                                                            );
                                                            return count;
                                                        }))
                                                .then(Commands.literal("no_load")
                                                        .executes(ctx -> {
                                                            double watts = DoubleArgumentType.getDouble(ctx, "watts");
                                                            int count = orchestrator.setRegenInjectAll(watts, "regen_no_load");
                                                            ctx.getSource().sendSuccess(
                                                                    () -> Component.literal(String.format(
                                                                            Locale.ROOT,
                                                                            "[Phase0B] Enabled Norton test reverse-feed source (%.0f W, tag=regen_no_load) for %d train(s).",
                                                                            watts,
                                                                            count
                                                                    )),
                                                                    true
                                                            );
                                                            return count;
                                                        }))))
                                // /btdebug phase0b bench_load <target_bps|off>
                                .then(Commands.literal("bench_load")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    int count = orchestrator.setBenchLoadAll(null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0B] Disabled CEE bench_load propulsion for " + count + " train(s)."),
                                                            true
                                                    );
                                                    return count;
                                                }))
                                        .then(Commands.argument("target_bps", DoubleArgumentType.doubleArg(0.0, 200.0))
                                                .executes(ctx -> {
                                                    double target = DoubleArgumentType.getDouble(ctx, "target_bps");
                                                    int count = orchestrator.setBenchLoadAll(target > 0.0 ? target : null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    target <= 0.0
                                                                            ? "[Phase0B] Disabled CEE bench_load propulsion for " + count + " train(s)."
                                                                            : String.format(
                                                                                    Locale.ROOT,
                                                                                    "[Phase0B] Enabled CEE electric bench_load (target=%.1f b/s; uniform dv_world across carriage + GhostWheelBodies) for %d train(s).",
                                                                                    target,
                                                                                    count
                                                                            )
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0b bench_update <resist|topo|off> (0B-T4 update cost benchmark)
                                .then(Commands.literal("bench_update")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setBenchUpdate(ctx.getSource(), Phase0aOrchestrator.BenchUpdateMode.OFF)))
                                        .then(Commands.literal("resist")
                                                .executes(ctx -> setBenchUpdate(ctx.getSource(), Phase0aOrchestrator.BenchUpdateMode.RESIST)))
                                        .then(Commands.literal("topo")
                                                .executes(ctx -> setBenchUpdate(ctx.getSource(), Phase0aOrchestrator.BenchUpdateMode.TOPO))))
                                // /btdebug phase0b set_tap_strategy <span_cut|endpoint_tap>
                                .then(Commands.literal("set_tap_strategy")
                                        .then(Commands.literal("span_cut")
                                                .executes(ctx -> setTapStrategy(ctx.getSource(), CatenaryTapStrategy.Mode.SPAN_CUT)))
                                        .then(Commands.literal("endpoint_tap")
                                                .executes(ctx -> setTapStrategy(ctx.getSource(), CatenaryTapStrategy.Mode.ENDPOINT_TAP))))
                                // /btdebug phase0b set_tag <label|auto>
                                .then(Commands.literal("set_tag")
                                        .then(Commands.argument("label", StringArgumentType.word())
                                                .executes(ctx -> {
                                                    String label = StringArgumentType.getString(ctx, "label");
                                                    orchestrator.setManualBenchTag(label);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0B] bench_tag set to '" + label + "'."),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                // /btdebug phase0b status
                                .then(Commands.literal("status")
                                        .executes(ctx -> {
                                            String status = orchestrator.formatPhase0bStatus();
                                            ctx.getSource().sendSuccess(() -> Component.literal("[Phase0B] " + status), false);
                                            return 1;
                                        }))
                        )
        );
    }

    private int setBenchUpdate(CommandSourceStack source, Phase0aOrchestrator.BenchUpdateMode mode) {
        orchestrator.setBenchUpdateMode(mode);
        source.sendSuccess(
                () -> Component.literal("[Phase0B] bench_update mode set to " + mode.wireName()),
                true
        );
        return 1;
    }

    private int setTapStrategy(CommandSourceStack source, CatenaryTapStrategy.Mode mode) {
        orchestrator.setTapStrategyMode(mode);
        source.sendSuccess(
                () -> Component.literal("[Phase0B] Catenary tap strategy set to " + mode.wireName()),
                true
        );
        return 1;
    }
}
