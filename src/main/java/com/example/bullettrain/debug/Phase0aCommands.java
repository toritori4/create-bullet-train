package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Registers Phase 0A verification commands under {@code /btdebug phase0a ...} (Phase 0A §2.6).
 *
 * <p>Requires permission level 2 (OP / Dedicated Server console).
 */
public final class Phase0aCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase0aCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase0a")
                                // /btdebug phase0a start <test_id> <run_no>
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> {
                                                            String testId = StringArgumentType.getString(ctx, "test_id");
                                                            int runNo = IntegerArgumentType.getInteger(ctx, "run_no");
                                                            try {
                                                                Path file = orchestrator.startRecording(
                                                                        ctx.getSource().getServer(),
                                                                        testId,
                                                                        runNo
                                                                );
                                                                ctx.getSource().sendSuccess(
                                                                        () -> Component.literal("[Phase0A] Recording started: " + file.toAbsolutePath()),
                                                                        true
                                                                );
                                                                return 1;
                                                            } catch (IOException e) {
                                                                ctx.getSource().sendFailure(
                                                                        Component.literal("[Phase0A] Failed to start recording: " + e.getMessage())
                                                                );
                                                                return 0;
                                                            }
                                                        }))))
                                // /btdebug phase0a stop
                                .then(Commands.literal("stop")
                                        .executes(ctx -> {
                                            long rows = orchestrator.telemetryLogger().rowsWritten();
                                            Path closed = orchestrator.stopRecording();
                                            if (closed == null) {
                                                ctx.getSource().sendSuccess(
                                                        () -> Component.literal("[Phase0A] No active recording session."),
                                                        false
                                                );
                                                return 0;
                                            }
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase0A] Recording stopped (" + rows + " rows): " + closed.toAbsolutePath()),
                                                    true
                                            );
                                            return 1;
                                        }))
                                // /btdebug phase0a freeze_permit <on|off>
                                .then(Commands.literal("freeze_permit")
                                        .then(Commands.literal("on")
                                                .executes(ctx -> {
                                                    int count = orchestrator.freezePermitAll(true);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0A] Forward permit extension FROZEN for " + count + " train(s)."),
                                                            true
                                                    );
                                                    return count;
                                                }))
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    int count = orchestrator.freezePermitAll(false);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0A] Forward permit extension RESUMED for " + count + " train(s)."),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0a drop_cmd <ticks>
                                .then(Commands.literal("drop_cmd")
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(1, 200))
                                                .executes(ctx -> {
                                                    int ticks = IntegerArgumentType.getInteger(ctx, "ticks");
                                                    int count = orchestrator.injectCommandDropAll(ticks);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0A] Injected command drop (" + ticks + " tick(s)) for " + count + " train(s)."),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0a bump_gen
                                .then(Commands.literal("bump_gen")
                                        .executes(ctx -> {
                                            Map<UUID, Long> bumped = orchestrator.bumpGenerationAll();
                                            if (bumped.isEmpty()) {
                                                ctx.getSource().sendFailure(Component.literal("[Phase0A] No active trains to bump generation."));
                                                return 0;
                                            }
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal(
                                                            "[Phase0A] Bumped carriageGeneration for " + bumped.size()
                                                                    + " train(s) -> " + bumped.values()
                                                                    + " (departure locked until /btdebug phase0a reestablish_gen after stop + valid permit)."
                                                    ),
                                                    true
                                            );
                                            return bumped.size();
                                        }))
                                // /btdebug phase0a reestablish_gen (0A-T4 post-stop generation re-establishment)
                                .then(Commands.literal("reestablish_gen")
                                        .executes(ctx -> {
                                            String summary = orchestrator.reestablishGenerationAll();
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase0A] " + summary),
                                                    true
                                            );
                                            return 1;
                                        }))
                                // /btdebug phase0a set_budget <max_effective_chunks>
                                .then(Commands.literal("set_budget")
                                        .then(Commands.argument("max_effective_chunks", IntegerArgumentType.integer(1, 100000))
                                                .executes(ctx -> {
                                                    int cap = IntegerArgumentType.getInteger(ctx, "max_effective_chunks");
                                                    orchestrator.setGlobalBudgetCap(cap);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    "[Phase0A] Global effective loaded chunk budget cap set to " + cap
                                                                            + " (current effective=" + orchestrator.preloader().getEffectiveLoadedChunks() + ")."
                                                            ),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                // /btdebug phase0a set_mode <uncontrolled|vanilla_brake|hsr_protection>
                                .then(Commands.literal("set_mode")
                                        .then(Commands.literal("uncontrolled")
                                                .executes(ctx -> setMode(ctx.getSource(), TrainPhysicsBridge.ControlMode.UNCONTROLLED)))
                                        .then(Commands.literal("vanilla_brake")
                                                .executes(ctx -> setMode(ctx.getSource(), TrainPhysicsBridge.ControlMode.VANILLA_BRAKE)))
                                        .then(Commands.literal("hsr_protection")
                                                .executes(ctx -> setMode(ctx.getSource(), TrainPhysicsBridge.ControlMode.HSR_PROTECTION))))
                                // /btdebug phase0a set_speed <speed_bps> (Step 2 deterministic initial-speed helper)
                                .then(Commands.literal("set_speed")
                                        .then(Commands.argument("speed_bps", DoubleArgumentType.doubleArg(-200.0, 200.0))
                                                .executes(ctx -> {
                                                    double speed = DoubleArgumentType.getDouble(ctx, "speed_bps");
                                                    int count = orchestrator.queueInitialSpeedAll(speed);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    "[Phase0A] Queued initial speed " + speed + " b/s for " + count
                                                                            + " train(s) (applied at next physics tick unless locked by HSR)."
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0a test_drive <speed_bps|off> (unmanned cruise / departure attempt helper)
                                .then(Commands.literal("test_drive")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    int count = orchestrator.setTestDriveAll(null);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Phase0A] Disabled virtual test_drive for " + count + " train(s)."),
                                                            true
                                                    );
                                                    return count;
                                                }))
                                        .then(Commands.argument("speed_bps", DoubleArgumentType.doubleArg(0.0, 200.0))
                                                .executes(ctx -> {
                                                    double speed = DoubleArgumentType.getDouble(ctx, "speed_bps");
                                                    int count = orchestrator.setTestDriveAll(speed);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal(
                                                                    "[Phase0A] Enabled virtual test_drive (" + speed + " b/s) for " + count
                                                                            + " train(s) (strictly overridden by HSR HIGH bypass on suppression/brake/lockout)."
                                                            ),
                                                            true
                                                    );
                                                    return count;
                                                })))
                                // /btdebug phase0a status
                                .then(Commands.literal("status")
                                        .executes(ctx -> {
                                            String status = orchestrator.formatStatus();
                                            ctx.getSource().sendSuccess(() -> Component.literal("[Phase0A] " + status), false);
                                            return 1;
                                        }))
                                // /btdebug phase0a flip_dir (flip travel lookahead direction while stopped)
                                .then(Commands.literal("flip_dir")
                                        .executes(ctx -> {
                                            int flipped = orchestrator.flipDirectionAll();
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Phase0A] Flipped travel direction for " + flipped + " stopped train(s)."),
                                                    true
                                            );
                                            return flipped;
                                        }))
                                // /btdebug phase0a build_track <length> (pre-test straight track world setup ONLY)
                                .then(Commands.literal("build_track")
                                        .then(Commands.argument("length", IntegerArgumentType.integer(16, 10000))
                                                .executes(ctx -> executeBuildTrack(
                                                        ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "length")
                                                ))))
                        )
        );
    }

    private int executeBuildTrack(CommandSourceStack source, int length) {
        // Safety guard (Guardrail #1): NEVER allow track world mutation during recording or train motion
        if (orchestrator.telemetryLogger().isRecording() || orchestrator.phase0bTelemetryLogger().isRecording()) {
            source.sendFailure(Component.literal(
                    "[Phase0A] Refused build_track: telemetry recording is active. Stop recording before world setup."
            ));
            return 0;
        }
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID trainId : orchestrator.activeTrainIds()) {
            double speed = orchestrator.physicsBridge().getLastMeasuredSpeedBps(trainId);
            if (speed > stopThreshold) {
                source.sendFailure(Component.literal(
                        String.format(
                                Locale.ROOT,
                                "[Phase0A] Refused build_track: train %s is moving (%.2f b/s). World edits are forbidden during motion.",
                                trainId.toString().substring(0, 8),
                                speed
                        )
                ));
                return 0;
            }
        }

        ServerLevel level = source.getLevel();
        BlockPos startPos = source.getEntity() != null
                ? BlockPos.containing(source.getPosition())
                : Phase0aTrackBuilder.resolveConsoleStartPos(level);

        try {
            Phase0aTrackBuilder.BuildResult result = Phase0aTrackBuilder.buildStraightTrackX(level, startPos, length);
            source.sendSuccess(
                    () -> Component.literal(String.format(
                            Locale.ROOT,
                            "[Phase0A] Built straight track (+X): start=(%d, %d, %d) end=(%d, %d, %d) | "
                                    + "blocks=%d pregen_chunks=%d ground_repaired=%d | "
                                    + "TrackGraph=%s nodes=%d total_edge_len=%.2f b continuous_x_len=%.2f b",
                            result.startPos().getX(), result.startPos().getY(), result.startPos().getZ(),
                            result.endPos().getX(), result.endPos().getY(), result.endPos().getZ(),
                            result.placedBlocks(),
                            result.pregeneratedChunks(),
                            result.groundBlocksRepaired(),
                            result.graphId() != null ? result.graphId().toString().substring(0, 8) : "NONE",
                            result.graphNodeCount(),
                            result.totalGraphEdgeLength(),
                            result.continuousStraightLength()
                    )),
                    true
            );
            return result.placedBlocks();
        } catch (Exception e) {
            source.sendFailure(Component.literal("[Phase0A] build_track failed: " + e.getMessage()));
            return 0;
        }
    }

    private int setMode(CommandSourceStack source, TrainPhysicsBridge.ControlMode mode) {
        orchestrator.setControlMode(mode);
        source.sendSuccess(
                () -> Component.literal("[Phase0A] Control mode set to " + mode.wireName()),
                true
        );
        return 1;
    }
}
