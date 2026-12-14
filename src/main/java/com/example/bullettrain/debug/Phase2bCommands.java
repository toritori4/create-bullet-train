package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.RegenAbsorberDevice;
import com.example.bullettrain.client.sound.ClientVvvfSoundManager;
import com.example.bullettrain.client.sound.VvvfSoundProfile;
import com.example.bullettrain.client.sound.VvvfSoundState;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Debug &amp; automated verification commands under {@code /btdebug phase2b ...} (Phase 2 Stage 2B §4):
 * <ul>
 *   <li>{@code /btdebug phase2b start <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase2b stop}</li>
 *   <li>{@code /btdebug phase2b set_brake_demand <bps2|off>}</li>
 *   <li>{@code /btdebug phase2b set_eddy_temp <temp_c>}</li>
 *   <li>{@code /btdebug phase2b set_air_temp <temp_c>}</li>
 *   <li>{@code /btdebug phase2b set_absorber <on|off>}</li>
 *   <li>{@code /btdebug phase2b set_sound_profile <vvvf_sic_hsr|vvvf_gto_tilting>}</li>
 *   <li>{@code /btdebug phase2b set_vvvf_record <on|off> [run_no]}</li>
 *   <li>{@code /btdebug phase2b run_vvvf_cycle <run_no>}</li>
 *   <li>{@code /btdebug phase2b place_absorber <x> <y> <z> <cat_x> <cat_y> <cat_z>}</li>
 *   <li>{@code /btdebug phase2b build_tunnels [track_y] [track_z]}</li>
 *   <li>{@code /btdebug phase2b status}</li>
 * </ul>
 */
public final class Phase2bCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase2bCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase2b")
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
                                .then(Commands.literal("set_brake_demand")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setBrakeDemand(ctx.getSource(), null)))
                                        .then(Commands.argument("bps2", DoubleArgumentType.doubleArg(0.0, 12.0))
                                                .executes(ctx -> setBrakeDemand(
                                                        ctx.getSource(),
                                                        DoubleArgumentType.getDouble(ctx, "bps2")
                                                ))))
                                .then(Commands.literal("set_eddy_temp")
                                        .then(Commands.argument("temp_c", DoubleArgumentType.doubleArg(25.0, 900.0))
                                                .executes(ctx -> setEddyTemp(
                                                        ctx.getSource(),
                                                        DoubleArgumentType.getDouble(ctx, "temp_c")
                                                ))))
                                .then(Commands.literal("set_air_temp")
                                        .then(Commands.argument("temp_c", DoubleArgumentType.doubleArg(25.0, 900.0))
                                                .executes(ctx -> setAirTemp(
                                                        ctx.getSource(),
                                                        DoubleArgumentType.getDouble(ctx, "temp_c")
                                                ))))
                                .then(Commands.literal("set_absorber")
                                        .then(Commands.argument("state", StringArgumentType.word())
                                                .executes(ctx -> setAbsorber(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "state")
                                                ))))
                                .then(Commands.literal("set_sound_profile")
                                        .then(Commands.argument("profile", StringArgumentType.word())
                                                .executes(ctx -> setSoundProfile(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "profile")
                                                ))))
                                .then(Commands.literal("set_vvvf_record")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setVvvfRecord(ctx.getSource(), 0)))
                                        .then(Commands.literal("on")
                                                .executes(ctx -> setVvvfRecord(ctx.getSource(), 1))
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .executes(ctx -> setVvvfRecord(
                                                                ctx.getSource(),
                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                        )))))
                                .then(Commands.literal("run_vvvf_cycle")
                                        .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                .executes(ctx -> runVvvfCycle(
                                                        ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "run_no")
                                                ))))
                                .then(Commands.literal("place_absorber")
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("cat_x", IntegerArgumentType.integer())
                                                                        .then(Commands.argument("cat_y", IntegerArgumentType.integer())
                                                                                .then(Commands.argument("cat_z", IntegerArgumentType.integer())
                                                                                        .executes(ctx -> placeAbsorber(
                                                                                                ctx.getSource(),
                                                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                                IntegerArgumentType.getInteger(ctx, "cat_x"),
                                                                                                IntegerArgumentType.getInteger(ctx, "cat_y"),
                                                                                                IntegerArgumentType.getInteger(ctx, "cat_z")
                                                                                        )))))))))
                                .then(Commands.literal("build_tunnels")
                                        .executes(ctx -> buildTunnels(ctx.getSource(), -60, -10))
                                        .then(Commands.argument("track_y", IntegerArgumentType.integer())
                                                .then(Commands.argument("track_z", IntegerArgumentType.integer())
                                                        .executes(ctx -> buildTunnels(
                                                                ctx.getSource(),
                                                                IntegerArgumentType.getInteger(ctx, "track_y"),
                                                                IntegerArgumentType.getInteger(ctx, "track_z")
                                                        )))))
                                .then(Commands.literal("set_high_z_feeder")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setHighZFeeder(ctx.getSource(), false, 0.0)))
                                        .then(Commands.literal("on")
                                                .executes(ctx -> setHighZFeeder(ctx.getSource(), true, 350.0))
                                                .then(Commands.argument("ohm", DoubleArgumentType.doubleArg(10.0, 5000.0))
                                                        .executes(ctx -> setHighZFeeder(
                                                                ctx.getSource(),
                                                                true,
                                                                DoubleArgumentType.getDouble(ctx, "ohm")
                                                        )))))
                                .then(Commands.literal("build_part2_corridors")
                                        .executes(ctx -> buildPart2Corridors(ctx.getSource(), 2500))
                                        .then(Commands.argument("length_b", IntegerArgumentType.integer(200, 10000))
                                                .executes(ctx -> buildPart2Corridors(
                                                        ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "length_b")
                                                ))))
                                .then(Commands.literal("extend_ungen_corridors")
                                        .then(Commands.argument("start_x", IntegerArgumentType.integer(100, 100000))
                                                .then(Commands.argument("length_b", IntegerArgumentType.integer(200, 30000))
                                                        .executes(ctx -> extendUngenCorridors(
                                                                ctx.getSource(),
                                                                IntegerArgumentType.getInteger(ctx, "start_x"),
                                                                IntegerArgumentType.getInteger(ctx, "length_b")
                                                        )))))
                                .then(Commands.literal("pregen_box")
                                        .then(Commands.argument("min_x", IntegerArgumentType.integer())
                                                .then(Commands.argument("max_x", IntegerArgumentType.integer())
                                                        .then(Commands.argument("min_z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("max_z", IntegerArgumentType.integer())
                                                                        .executes(ctx -> pregenBox(
                                                                                ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "min_x"),
                                                                                IntegerArgumentType.getInteger(ctx, "max_x"),
                                                                                IntegerArgumentType.getInteger(ctx, "min_z"),
                                                                                IntegerArgumentType.getInteger(ctx, "max_z")
                                                                        )))))))
                                .then(Commands.literal("status")
                                        .executes(ctx -> showStatus(ctx.getSource()))))
        );
    }

    private int startRecording(CommandSourceStack src, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase2bRecording(src.getServer(), testId, runNo);
            src.sendSuccess(() -> Component.literal("[Phase2B] Recording started: " + file.toAbsolutePath()), true);
            return 1;
        } catch (IOException e) {
            src.sendFailure(Component.literal("[Phase2B] Failed to start recording: " + e.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack src) {
        Path closed = orchestrator.stopPhase2bRecording();
        if (closed == null) {
            src.sendSuccess(() -> Component.literal("[Phase2B] No active Phase 2B recording."), false);
            return 0;
        }
        src.sendSuccess(() -> Component.literal("[Phase2B] Recording stopped: " + closed.toAbsolutePath()), true);
        return 1;
    }

    private int setBrakeDemand(CommandSourceStack src, Double bps2) {
        int n = orchestrator.setServiceBrakeDemandAll(bps2 != null && bps2 > 0.0 ? bps2 : null);
        src.sendSuccess(() -> Component.literal(
                bps2 == null || bps2 <= 0.0
                        ? "[Phase2B] Cleared manual service brake demand for " + n + " consist(s)."
                        : String.format(Locale.ROOT, "[Phase2B] Set blended service brake demand %.2f b/s^2 for %d consist(s).", bps2, n)
        ), true);
        return 1;
    }

    private int setEddyTemp(CommandSourceStack src, double tempC) {
        int n = orchestrator.setEddyTemperatureAll(tempC);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2B] Set eddy-current brake temperature = %.1f C for %d consist(s).",
                tempC, n
        )), true);
        return 1;
    }

    private int setAirTemp(CommandSourceStack src, double tempC) {
        int n = orchestrator.setAirTemperatureAll(tempC);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2B] Set service air-friction brake temperature = %.1f C for %d consist(s).",
                tempC, n
        )), true);
        return 1;
    }

    private int setAbsorber(CommandSourceStack src, String state) {
        boolean on = "on".equalsIgnoreCase(state) || "true".equalsIgnoreCase(state) || "1".equals(state);
        boolean off = "off".equalsIgnoreCase(state) || "false".equalsIgnoreCase(state) || "0".equals(state);
        if (!on && !off) {
            src.sendFailure(Component.literal("[Phase2B] Expected on|off, got: " + state));
            return 0;
        }
        RegenAbsorberDevice.setGlobalEnabled(on);
        src.sendSuccess(() -> Component.literal("[Phase2B] bullet_train:regen_absorber global enabled=" + on), true);
        return 1;
    }

    private int setSoundProfile(CommandSourceStack src, String profile) {
        if (!VvvfSoundProfile.isKnown(profile)) {
            src.sendFailure(Component.literal("[Phase2B] Unknown VVVF sound profile '" + profile + "' (use vvvf_sic_hsr | vvvf_gto_tilting)."));
            return 0;
        }
        int n = orchestrator.setSoundProfileAll(profile);
        src.sendSuccess(() -> Component.literal("[Phase2B] Set VVVF sound profile=" + profile + " for " + n + " consist(s)."), true);
        return 1;
    }

    private int setVvvfRecord(CommandSourceStack src, int runNo) {
        orchestrator.setVvvfClientRecordRunNo(runNo);
        src.sendSuccess(() -> Component.literal(
                runNo > 0
                        ? "[Phase2B] Enabled live client VVVF telemetry recording (run=" + runNo + ")."
                        : "[Phase2B] Stopped live client VVVF telemetry recording."
        ), true);
        return 1;
    }

    /**
     * Drives the exact shared {@link VvvfSoundState} state machine across a complete Stage 2B {@code 2B-T3}
     * cycle (traction 0-&gt;80 b/s -&gt; coast -&gt; regen -&gt; force disconnect -&gt; re-energize -&gt; tunnel -&gt;
     * profile switch {@code vvvf_sic_hsr -> vvvf_gto_tilting}) and writes {@code 2b_t3_vvvf_run<N>.csv}.
     */
    private int runVvvfCycle(CommandSourceStack src, int runNo) {
        try {
            Path dir = src.getServer().getServerDirectory()
                    .resolve("logs")
                    .resolve("bullet_train")
                    .resolve("phase2b");
            Files.createDirectories(dir);
            Path file = dir.resolve("2b_t3_vvvf_run" + runNo + ".csv");

            VvvfSoundState state = new VvvfSoundState();
            VvvfSoundProfile sic = VvvfSoundProfile.resolve(VvvfSoundProfile.ID_SIC_HSR);
            VvvfSoundProfile gto = VvvfSoundProfile.resolve(VvvfSoundProfile.ID_GTO_TILTING);

            long tick = 0L;
            try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                w.write(ClientVvvfSoundManager.CSV_HEADER);
                w.newLine();

                // 1. Traction 0 -> 80 b/s (SiC HSR profile)
                for (int i = 0; i <= 80; i++) {
                    writeVvvfSample(w, ++tick, sic, (float) i, 0.85f, 0.0f, true, false, 0.0f, "traction", state);
                }
                // 2. Coast at 80 b/s (inverter MUST immediately drop to 0.0; gear stays proportional)
                for (int i = 0; i < 20; i++) {
                    writeVvvfSample(w, ++tick, sic, 80.0f - i * 0.25f, 0.0f, 0.0f, true, false, 0.0f, "coast", state);
                }
                // 3. Regen braking 75 -> 45 b/s
                for (int i = 0; i < 30; i++) {
                    writeVvvfSample(w, ++tick, sic, 75.0f - i, 0.0f, 0.75f, true, false, 0.0f, "regen", state);
                }
                // 4. Forced CEE disconnect / regen loss at 45 b/s (inverter MUST immediately drop to 0.0)
                for (int i = 0; i < 15; i++) {
                    writeVvvfSample(w, ++tick, sic, 45.0f - i * 0.2f, 0.0f, 0.75f, false, false, 0.0f, "disconnected", state);
                }
                // 5. Re-energize & traction up to 75 b/s
                for (int i = 0; i < 35; i++) {
                    writeVvvfSample(w, ++tick, sic, 42.0f + i * 0.95f, 0.80f, 0.0f, true, false, 0.0f, "re_energize", state);
                }
                // 6. Tunnel entry at 75 b/s
                for (int i = 0; i < 25; i++) {
                    float pressure = i < 10 ? (1.0f - i * 0.08f) : 0.2f;
                    writeVvvfSample(w, ++tick, sic, 75.0f, 0.65f, 0.0f, true, true, pressure, "tunnel", state);
                }
                // 7. Profile switch -> GTO Tilting stepped scale (0 -> 40 b/s)
                for (int i = 0; i <= 40; i++) {
                    writeVvvfSample(w, ++tick, gto, (float) i, 0.90f, 0.0f, true, false, 0.0f, "profile_gto", state);
                }
            }

            long totalRows = tick;
            src.sendSuccess(() -> Component.literal(String.format(
                    Locale.ROOT,
                    "[Phase2B] Completed VVVF 4-layer state-transition cycle (%d rows): %s",
                    totalRows,
                    file.toAbsolutePath()
            )), true);
            return 1;
        } catch (IOException ex) {
            src.sendFailure(Component.literal("[Phase2B] Failed VVVF cycle export: " + ex.getMessage()));
            return 0;
        }
    }

    private static void writeVvvfSample(
            BufferedWriter w,
            long tick,
            VvvfSoundProfile profile,
            float speedBps,
            float traction,
            float regen,
            boolean energized,
            boolean inTunnel,
            float pressureNorm,
            String phaseTag,
            VvvfSoundState state
    ) throws IOException {
        VvvfSoundState.FrameOutput f = state.tick(profile, speedBps, traction, regen, energized, inTunnel, pressureNorm);
        w.write(String.format(
                Locale.ROOT,
                "%d,cycle_01,%s,%.4f,%.4f,%.4f,%s,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,0.0000",
                tick,
                f.soundProfileId(),
                speedBps,
                traction,
                regen,
                energized,
                inTunnel,
                phaseTag,
                f.inverterMode().wireName(),
                f.inverterTotalVol(),
                f.inverterPrimaryPitch(),
                f.gearTotalVol(),
                f.gearEffectivePitch(),
                f.blowerAeroVol(),
                f.tunnelVol(),
                f.disconnectTransient(),
                f.reEnergizeRamp()
        ));
        w.newLine();
    }

    private int placeAbsorber(CommandSourceStack src, int x, int y, int z, int catX, int catY, int catZ) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        ServerLevel level = src.getLevel();
        Phase2bWorldBuilder.AbsorberPlacementResult r = Phase2bWorldBuilder.placeAndWireAbsorber(
                level,
                new BlockPos(x, y, z),
                new BlockPos(catX, catY, catZ)
        );
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2B] Placed bullet_train:regen_absorber at %s (GND rod %s) wired to catenary %s (HV=%s, GND=%s)",
                r.absorberPos().toShortString(),
                r.groundRodPos().toShortString(),
                r.catenaryTerminalPos().toShortString(),
                r.wiredHv(),
                r.wiredGnd()
        )), true);
        return 1;
    }

    private int buildTunnels(CommandSourceStack src, int trackY, int trackZ) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        ServerLevel level = src.getLevel();
        Phase2bWorldBuilder.TunnelBuildResult r = Phase2bWorldBuilder.buildTestTunnels(level, trackY, trackZ);
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2B] Built Stage 2B test tunnels along y=%d, z=%d (%d blocks): Plain=[%d..%d], Hooded=[%d..%d] (flared+slatted hoods at 900..919 & 1041..1060)",
                trackY, trackZ, r.blocksPlaced(), r.plainStartX(), r.plainEndX(), r.hoodStartX(), r.hoodEndX()
        )), true);
        return 1;
    }

    private int setHighZFeeder(CommandSourceStack src, boolean enable, double ohm) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        String msg = Phase2bWorldBuilder.setHighZFeederSection(
                src.getLevel(),
                new BlockPos(1505, -54, -10),
                new BlockPos(1545, -54, -10),
                enable,
                ohm
        );
        src.sendSuccess(() -> Component.literal("[Phase2B] " + msg), true);
        return 1;
    }

    private int buildPart2Corridors(CommandSourceStack src, int length) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        ServerLevel level = src.getLevel();
        Phase2bWorldBuilder.ParallelLineResult line2 = Phase2bWorldBuilder.buildPart2ParallelLine(
                level, 2, 0, length, -60, 10, Blocks.GOLD_BLOCK
        );
        Phase2bWorldBuilder.ParallelLineResult line3 = Phase2bWorldBuilder.buildPart2ParallelLine(
                level, 3, 0, length, -60, 30, Blocks.DIAMOND_BLOCK
        );
        src.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase2B] Built Part 2 parallel corridors (length=%db, y=-60):\n"
                        + "  Line 2 (z=%d): track %s->%s | catenary=%d spans (feeder=%s) | Substation2 terminal=%s (GOLD marker) | Absorber=%s\n"
                        + "  Line 3 (z=%d): track %s->%s | catenary=%d spans (feeder=%s) | Substation3 terminal=%s (DIAMOND marker) | Absorber=%s",
                length,
                line2.trackZ(), line2.trackStart().toShortString(), line2.trackEnd().toShortString(),
                line2.catenarySpans(), line2.feederId(), line2.substationTerminal().toShortString(), line2.absorberPos().toShortString(),
                line3.trackZ(), line3.trackStart().toShortString(), line3.trackEnd().toShortString(),
                line3.catenarySpans(), line3.feederId(), line3.substationTerminal().toShortString(), line3.absorberPos().toShortString()
        )), true);
        return 1;
    }

    private int extendUngenCorridors(CommandSourceStack src, int startX, int length) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        String msg = Phase2bWorldBuilder.extendUngenCorridors(src.getLevel(), startX, length, -60);
        src.sendSuccess(() -> Component.literal("[Phase2B] " + msg), true);
        return 1;
    }

    private int pregenBox(CommandSourceStack src, int minX, int maxX, int minZ, int maxZ) {
        if (!verifySafeOfflineWorldEdit(src)) {
            return 0;
        }
        String msg = Phase2bWorldBuilder.pregenBoxChunks(src.getLevel(), minX, maxX, minZ, maxZ);
        src.sendSuccess(() -> Component.literal("[Phase2B] " + msg), true);
        return 1;
    }

    private int showStatus(CommandSourceStack src) {
        src.sendSuccess(() -> Component.literal("[Phase2B] " + orchestrator.formatPhase2bStatus(src.getLevel())), false);
        return 1;
    }

    private boolean verifySafeOfflineWorldEdit(CommandSourceStack src) {
        if (orchestrator.isAnyRecordingActive()) {
            src.sendFailure(Component.literal("[Phase2B] REFUSED: cannot mutate world blocks while telemetry recording is active."));
            return false;
        }
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();
        for (UUID id : orchestrator.activeTrainIds()) {
            double v = orchestrator.physicsBridge().getLastMeasuredSpeedBps(id);
            if (v > stopThreshold) {
                src.sendFailure(Component.literal(String.format(
                        Locale.ROOT,
                        "[Phase2B] REFUSED: train %s is moving (v=%.2f b/s); stop all trains first.",
                        id.toString().substring(0, 8), v
                )));
                return false;
            }
        }
        return true;
    }
}
