package com.example.bullettrain.debug;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.control.TrainComputerMonitor;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.track.TransponderBlockEntity;
import com.example.bullettrain.track.TransponderEdgePoint;
import com.example.bullettrain.track.TransponderMode;
import com.simibubi.create.content.trains.track.TrackTargetingBlockItem;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.simibubi.create.content.trains.track.ITrackBlock;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Debug &amp; automated verification commands under {@code /btdebug phase2a ...} (Phase 2 Stage 2A §3.1):
 * <ul>
 *   <li>{@code /btdebug phase2a start <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase2a stop}</li>
 *   <li>{@code /btdebug phase2a set_ato <on|off>}</li>
 *   <li>{@code /btdebug phase2a set_station_target <distance_b|auto|clear>}</li>
 *   <li>{@code /btdebug phase2a cut_su <on|off|ticks> [immediate|drain]}</li>
 *   <li>{@code /btdebug phase2a restore_su_blip <ticks>}</li>
 *   <li>{@code /btdebug phase2a cut_comm <on|off|ticks>}</li>
 *   <li>{@code /btdebug phase2a reset_eb}</li>
 *   <li>{@code /btdebug phase2a set_virtual_computer <off|flywheel|ups|none_backup> [rpm]}</li>
 *   <li>{@code /btdebug phase2a clear_atc}</li>
 *   <li>{@code /btdebug phase2a place_transponder <x> <y> <z> <tsr|dead_section|ato_stop_pass|grade> [param]}</li>
 *   <li>{@code /btdebug phase2a set_transponder_redstone <x> <y> <z> <on|off>}</li>
 *   <li>{@code /btdebug phase2a select <prefix|all>}</li>
 *   <li>{@code /btdebug phase2a status}</li>
 * </ul>
 */
public final class Phase2aCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase2aCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase2a")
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
                                .then(Commands.literal("set_ato")
                                        .then(Commands.argument("state", StringArgumentType.word())
                                                .executes(ctx -> setAto(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "state")
                                                ))))
                                .then(Commands.literal("set_station_target")
                                        .then(Commands.literal("auto")
                                                .executes(ctx -> clearStationTarget(ctx.getSource())))
                                        .then(Commands.literal("clear")
                                                .executes(ctx -> clearStationTarget(ctx.getSource())))
                                        .then(Commands.argument("distance_b", DoubleArgumentType.doubleArg(1.0, 5000.0))
                                                .executes(ctx -> setStationTargetDistance(
                                                        ctx.getSource(),
                                                        DoubleArgumentType.getDouble(ctx, "distance_b")
                                                ))))
                                .then(Commands.literal("cut_su")
                                        .then(Commands.argument("arg", StringArgumentType.word())
                                                .executes(ctx -> cutSu(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "arg"),
                                                        "drain"
                                                ))
                                                .then(Commands.argument("mode", StringArgumentType.word())
                                                        .executes(ctx -> cutSu(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "arg"),
                                                                StringArgumentType.getString(ctx, "mode")
                                                        )))))
                                .then(Commands.literal("restore_su_blip")
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(1, 200))
                                                .executes(ctx -> restoreSuBlip(
                                                        ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "ticks")
                                                ))))
                                .then(Commands.literal("cut_comm")
                                        .then(Commands.argument("arg", StringArgumentType.word())
                                                .executes(ctx -> cutComm(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "arg")
                                                ))))
                                .then(Commands.literal("reset_eb")
                                        .executes(ctx -> resetEb(ctx.getSource())))
                                .then(Commands.literal("set_virtual_computer")
                                        .then(Commands.argument("mode", StringArgumentType.word())
                                                .executes(ctx -> setVirtualComputer(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "mode"),
                                                        128.0
                                                ))
                                                .then(Commands.argument("rpm", DoubleArgumentType.doubleArg(0.0, 256.0))
                                                        .executes(ctx -> setVirtualComputer(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "mode"),
                                                                DoubleArgumentType.getDouble(ctx, "rpm")
                                                        )))))
                                .then(Commands.literal("clear_atc")
                                        .executes(ctx -> clearAtc(ctx.getSource())))
                                .then(Commands.literal("place_transponder")
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("mode", StringArgumentType.word())
                                                                        .executes(ctx -> placeTransponder(
                                                                                ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                StringArgumentType.getString(ctx, "mode"),
                                                                                Double.NaN,
                                                                                "forward"
                                                                        ))
                                                                        .then(Commands.argument("param", DoubleArgumentType.doubleArg(0.0, 2000.0))
                                                                                .executes(ctx -> placeTransponder(
                                                                                        ctx.getSource(),
                                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                                        IntegerArgumentType.getInteger(ctx, "z"),
                                                                                        StringArgumentType.getString(ctx, "mode"),
                                                                                        DoubleArgumentType.getDouble(ctx, "param"),
                                                                                        "forward"
                                                                                ))
                                                                                .then(Commands.argument("direction", StringArgumentType.word())
                                                                                        .executes(ctx -> placeTransponder(
                                                                                                ctx.getSource(),
                                                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                                StringArgumentType.getString(ctx, "mode"),
                                                                                                DoubleArgumentType.getDouble(ctx, "param"),
                                                                                                StringArgumentType.getString(ctx, "direction")
                                                                                        )))))))))
                                .then(Commands.literal("inspect_transponder")
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .executes(ctx -> inspectTransponder(
                                                                        ctx.getSource(),
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z")
                                                                ))))))
                                .then(Commands.literal("set_transponder_redstone")
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("state", StringArgumentType.word())
                                                                        .executes(ctx -> setTransponderRedstone(
                                                                                ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                StringArgumentType.getString(ctx, "state")
                                                                        )))))))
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

    private int startRecording(CommandSourceStack src, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase2aRecording(src.getServer(), testId, runNo);
            src.sendSuccess(() -> Component.literal("[Phase2A] Recording started: " + file.toAbsolutePath()), true);
            return 1;
        } catch (IOException e) {
            src.sendFailure(Component.literal("[Phase2A] Failed to start recording: " + e.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack src) {
        Path closed = orchestrator.stopPhase2aRecording();
        if (closed == null) {
            src.sendSuccess(() -> Component.literal("[Phase2A] No active Phase 2A recording."), false);
            return 0;
        }
        src.sendSuccess(() -> Component.literal("[Phase2A] Recording stopped: " + closed.toAbsolutePath()), true);
        return 1;
    }

    private int setAto(CommandSourceStack src, String state) {
        boolean on = "on".equalsIgnoreCase(state) || "true".equalsIgnoreCase(state) || "1".equals(state);
        boolean off = "off".equalsIgnoreCase(state) || "false".equalsIgnoreCase(state) || "0".equals(state);
        if (!on && !off) {
            src.sendFailure(Component.literal("[Phase2A] Expected on|off, got: " + state));
            return 0;
        }
        int n = orchestrator.setAtoEnabledAll(on);
        src.sendSuccess(() -> Component.literal("[Phase2A] ATO=" + (on ? "ON" : "OFF") + " for " + n + " consist(s)."), true);
        return 1;
    }

    private int setStationTargetDistance(CommandSourceStack src, double distanceB) {
        int n = orchestrator.setStationTargetDistanceAll(distanceB);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2A] Set ATO station stop target %.2f blocks ahead for %d consist(s).",
                distanceB, n
        )), true);
        return 1;
    }

    private int clearStationTarget(CommandSourceStack src) {
        int n = orchestrator.clearStationTargetAll();
        src.sendSuccess(() -> Component.literal("[Phase2A] Reverted ATO station target to automatic GlobalStation discovery for " + n + " consist(s)."), true);
        return 1;
    }

    private int cutSu(CommandSourceStack src, String arg, String modeStr) {
        int ticks;
        if ("on".equalsIgnoreCase(arg)) {
            ticks = -1;
        } else if ("off".equalsIgnoreCase(arg)) {
            ticks = 0;
        } else {
            try {
                ticks = Math.max(0, Integer.parseInt(arg));
            } catch (NumberFormatException e) {
                src.sendFailure(Component.literal("[Phase2A] Expected on|off|<ticks>, got: " + arg));
                return 0;
            }
        }
        boolean immediate = "immediate".equalsIgnoreCase(modeStr) || "now".equalsIgnoreCase(modeStr);
        int n = orchestrator.injectSuCutAll(ticks, immediate);
        src.sendSuccess(() -> Component.literal("[Phase2A] Injected SU cutout=" + arg + " (immediateDrain=" + immediate + ") on " + n + " consist(s)."), true);
        return 1;
    }

    private int restoreSuBlip(CommandSourceStack src, int ticks) {
        int n = orchestrator.injectSuRestoreBlipAll(ticks);
        src.sendSuccess(() -> Component.literal("[Phase2A] Injected momentary SU restore blip (" + ticks + " ticks) on " + n + " consist(s)."), true);
        return 1;
    }

    private int cutComm(CommandSourceStack src, String arg) {
        int ticks;
        if ("on".equalsIgnoreCase(arg)) {
            ticks = -1;
        } else if ("off".equalsIgnoreCase(arg)) {
            ticks = 0;
        } else {
            try {
                ticks = Math.max(0, Integer.parseInt(arg));
            } catch (NumberFormatException e) {
                src.sendFailure(Component.literal("[Phase2A] Expected on|off|<ticks>, got: " + arg));
                return 0;
            }
        }
        int n = orchestrator.injectCommCutAll(ticks);
        src.sendSuccess(() -> Component.literal("[Phase2A] Injected control comm cut=" + arg + " on " + n + " consist(s)."), true);
        return 1;
    }

    private int resetEb(CommandSourceStack src) {
        String msg = orchestrator.resetEmergencyBrakeAll();
        src.sendSuccess(() -> Component.literal("[Phase2A] " + msg), true);
        return 1;
    }

    private int setVirtualComputer(CommandSourceStack src, String modeStr, double rpm) {
        TrainComputerMonitor.VirtualBackupMode mode = TrainComputerMonitor.VirtualBackupMode.parse(modeStr);
        if (mode == null) {
            src.sendFailure(Component.literal("[Phase2A] Unknown virtual computer mode: " + modeStr + " (use off|flywheel|ups|none_backup)"));
            return 0;
        }
        int n = orchestrator.setVirtualComputerAll(mode, rpm);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2A] Set virtual TrainComputer mode=%s rpm=%.1f for %d consist(s) (overridden automatically if physical block installed).",
                mode.name(), rpm, n
        )), true);
        return 1;
    }

    private int clearAtc(CommandSourceStack src) {
        int n = orchestrator.clearAtcDirectivesAll();
        src.sendSuccess(() -> Component.literal("[Phase2A] Cleared active ATC transponder directives for " + n + " consist(s)."), true);
        return 1;
    }

    private int placeTransponder(CommandSourceStack src, int x, int y, int z, String modeStr, double param, String dirStr) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        TransponderMode mode = TransponderMode.parse(modeStr);
        if (mode == null) {
            src.sendFailure(Component.literal("[Phase2A] Unknown transponder mode: " + modeStr + " (use tsr|dead_section|ato_stop_pass|grade)"));
            return 0;
        }
        ServerLevel level = src.getLevel();
        BlockPos trackPos = new BlockPos(x, y, z);
        BlockState trackState = level.getBlockState(trackPos);
        if (!(trackState.getBlock() instanceof ITrackBlock)) {
            src.sendFailure(Component.literal("[Phase2A] Block at " + trackPos.toShortString() + " is not a Create track (" + trackState.getBlock() + ")."));
            return 0;
        }

        String dirNorm = dirStr == null ? "forward" : dirStr.trim().toLowerCase(Locale.ROOT);
        boolean placeForward;
        boolean placeReverse;
        switch (dirNorm) {
            case "forward", "neg", "east", "false" -> {
                placeForward = true;
                placeReverse = false;
            }
            case "reverse", "pos", "west", "true" -> {
                placeForward = false;
                placeReverse = true;
            }
            case "both", "dual" -> {
                placeForward = true;
                placeReverse = true;
            }
            default -> {
                src.sendFailure(Component.literal("[Phase2A] Unknown direction: " + dirStr + " (use forward|reverse|both)"));
                return 0;
            }
        }

        double resolvedParam = Double.isFinite(param) ? param : mode.defaultParamValue();
        StringBuilder summary = new StringBuilder();
        if (placeForward) {
            // TargetDirection=false (AxisDirection.NEGATIVE) corresponds to +X travel on XO straight tracks
            TransponderBlockEntity tbe = placeSingleTransponder(level, trackPos, trackPos.offset(0, 0, 2), false, mode, resolvedParam);
            if (tbe == null) {
                src.sendFailure(Component.literal("[Phase2A] Failed creating forward TransponderBlockEntity at " + trackPos.offset(0, 0, 2).toShortString()));
                return 0;
            }
            summary.append(String.format(Locale.ROOT, "fwd@%s(overlay=%s,ep=%s)",
                    tbe.getBlockPos().toShortString(), tbe.getOverlayState().name(),
                    tbe.edgePoint.getEdgePoint() != null ? "BOUND" : "PENDING"));
        }
        if (placeReverse) {
            // TargetDirection=true (AxisDirection.POSITIVE) corresponds to -X travel on XO straight tracks
            TransponderBlockEntity tbe = placeSingleTransponder(level, trackPos, trackPos.offset(0, 0, -2), true, mode, resolvedParam);
            if (tbe == null) {
                src.sendFailure(Component.literal("[Phase2A] Failed creating reverse TransponderBlockEntity at " + trackPos.offset(0, 0, -2).toShortString()));
                return 0;
            }
            if (!summary.isEmpty()) {
                summary.append(" + ");
            }
            summary.append(String.format(Locale.ROOT, "rev@%s(overlay=%s,ep=%s)",
                    tbe.getBlockPos().toShortString(), tbe.getOverlayState().name(),
                    tbe.edgePoint.getEdgePoint() != null ? "BOUND" : "PENDING"));
        }

        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2A] Placed Transponder -> track %s (mode=%s, param=%.1f, %s)",
                trackPos.toShortString(), mode.wireName(), resolvedParam, summary
        )), true);
        return 1;
    }

    private static TransponderBlockEntity placeSingleTransponder(
            ServerLevel level,
            BlockPos trackPos,
            BlockPos bePos,
            boolean targetFront,
            TransponderMode mode,
            double param
    ) {
        level.setBlock(bePos, ModBlocks.TRANSPONDER.get().defaultBlockState(), 3);
        if (!(level.getBlockEntity(bePos) instanceof TransponderBlockEntity tbe)) {
            return null;
        }
        CompoundTag bindTag = new CompoundTag();
        bindTag.putUUID("Id", UUID.randomUUID());
        bindTag.put("TargetTrack", NbtUtils.writeBlockPos(trackPos.subtract(bePos)));
        bindTag.putBoolean("TargetDirection", targetFront);
        bindTag.putBoolean("Ortho", false);
        tbe.edgePoint.read(bindTag, level.registryAccess(), false);
        tbe.edgePoint.createEdgePoint();
        tbe.configure(mode, param);
        return tbe;
    }

    private int inspectTransponder(CommandSourceStack src, int x, int y, int z) {
        ServerLevel level = src.getLevel();
        BlockPos trackPos = new BlockPos(x, y, z);
        StringBuilder sb = new StringBuilder();
        sb.append("[TransponderInspect] track=").append(trackPos.toShortString());

        org.apache.commons.lang3.mutable.MutableObject<TrackTargetingBlockItem.OverlapResult> posRes =
                new org.apache.commons.lang3.mutable.MutableObject<>();
        org.apache.commons.lang3.mutable.MutableObject<TrackTargetingBlockItem.OverlapResult> negRes =
                new org.apache.commons.lang3.mutable.MutableObject<>();
        TrackTargetingBlockItem.withGraphLocation(level, trackPos, true, null, TransponderEdgePoint.TYPE, (r, l) -> posRes.setValue(r));
        TrackTargetingBlockItem.withGraphLocation(level, trackPos, false, null, TransponderEdgePoint.TYPE, (r, l) -> negRes.setValue(r));
        sb.append(" overlap(pos=").append(posRes.getValue()).append(",neg=").append(negRes.getValue()).append(")");

        BlockPos fwdPos = trackPos.offset(0, 0, 2);
        BlockPos revPos = trackPos.offset(0, 0, -2);
        if (level.getBlockEntity(fwdPos) instanceof TransponderBlockEntity tbe) {
            TransponderEdgePoint ep = tbe.edgePoint.getEdgePoint();
            sb.append(" fwdBe=").append(fwdPos.toShortString())
                    .append("[overlay=").append(tbe.getOverlayState())
                    .append(",mode=").append(tbe.getMode().wireName())
                    .append(",param=").append(tbe.getParamValue())
                    .append(",epId=").append(ep != null && ep.id != null ? ep.id.toString().substring(0, 8) : "null")
                    .append(",dual=").append(ep != null && ep.isDual())
                    .append("]");
        }
        if (level.getBlockEntity(revPos) instanceof TransponderBlockEntity tbe) {
            TransponderEdgePoint ep = tbe.edgePoint.getEdgePoint();
            sb.append(" revBe=").append(revPos.toShortString())
                    .append("[overlay=").append(tbe.getOverlayState())
                    .append(",mode=").append(tbe.getMode().wireName())
                    .append(",param=").append(tbe.getParamValue())
                    .append(",epId=").append(ep != null && ep.id != null ? ep.id.toString().substring(0, 8) : "null")
                    .append(",dual=").append(ep != null && ep.isDual())
                    .append("]");
        }
        src.sendSuccess(() -> Component.literal(sb.toString()), false);
        return 1;
    }

    private int setTransponderRedstone(CommandSourceStack src, int x, int y, int z, String stateStr) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        boolean on = "on".equalsIgnoreCase(stateStr) || "true".equalsIgnoreCase(stateStr) || "1".equals(stateStr);
        boolean off = "off".equalsIgnoreCase(stateStr) || "false".equalsIgnoreCase(stateStr) || "0".equals(stateStr);
        if (!on && !off) {
            src.sendFailure(Component.literal("[Phase2A] Expected on|off, got: " + stateStr));
            return 0;
        }
        ServerLevel level = src.getLevel();
        BlockPos pos = new BlockPos(x, y, z);
        if (!(level.getBlockEntity(pos) instanceof TransponderBlockEntity)) {
            // Also check z+2 if the user passed the track position instead of the side block position
            BlockPos side = pos.offset(0, 0, 2);
            if (level.getBlockEntity(side) instanceof TransponderBlockEntity) {
                pos = side;
            } else {
                src.sendFailure(Component.literal("[Phase2A] No TransponderBlockEntity at " + pos.toShortString() + " or " + side.toShortString()));
                return 0;
            }
        }
        BlockPos rsPos = pos.offset(0, 0, 1);
        level.setBlock(rsPos, on ? Blocks.REDSTONE_BLOCK.defaultBlockState() : Blocks.AIR.defaultBlockState(), 3);
        BlockPos finalPos = pos;
        src.sendSuccess(() -> Component.literal("[Phase2A] Set Redstone=" + (on ? "ON" : "OFF") + " at " + rsPos.toShortString() + " for transponder " + finalPos.toShortString()), true);
        return 1;
    }

    private int selectConsist(CommandSourceStack src, String prefix) {
        String msg = orchestrator.selectTargetConsist(prefix);
        src.sendSuccess(() -> Component.literal("[Phase2A] " + msg), true);
        return 1;
    }

    private int showStatus(CommandSourceStack src) {
        src.sendSuccess(() -> Component.literal("[Phase2A] " + orchestrator.formatPhase2aStatus(src.getLevel())), false);
        return 1;
    }

    private boolean verifySafeOfflineWorldEdit(CommandSourceStack src) {
        if (orchestrator.isAnyRecordingActive()) {
            src.sendFailure(Component.literal("[Phase2A] REFUSED: cannot edit world blocks while telemetry recording is active."));
            return false;
        }
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : orchestrator.activeTrainIds()) {
            double v = orchestrator.physicsBridge().getLastMeasuredSpeedBps(id);
            if (v > stopThreshold) {
                src.sendFailure(Component.literal(String.format(
                        Locale.ROOT,
                        "[Phase2A] REFUSED: train %s is moving (v=%.2f b/s); stop all trains first.",
                        id.toString().substring(0, 8), v
                )));
                return false;
            }
        }
        return true;
    }
}
