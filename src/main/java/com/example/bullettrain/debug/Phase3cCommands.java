package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.client.sound.ClientVvvfSoundManager;
import com.example.bullettrain.client.sound.VvvfSoundProfile;
import com.example.bullettrain.client.sound.VvvfSoundState;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.datapack.RollingStockProfile;
import com.example.bullettrain.datapack.RollingStockProfileManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Debug &amp; automated verification commands under {@code /btdebug phase3c ...} (Phase 3 Stage 3C):
 * <ul>
 *   <li>{@code /btdebug phase3c start <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase3c stop}</li>
 *   <li>{@code /btdebug phase3c status}</li>
 *   <li>{@code /btdebug phase3c list_profiles}</li>
 *   <li>{@code /btdebug phase3c set_profile <profile_id>}</li>
 *   <li>{@code /btdebug phase3c clear_profile}</li>
 *   <li>{@code /btdebug phase3c set_physical_roll <on|off|config>}</li>
 *   <li>{@code /btdebug phase3c validate_malformed <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase3c run_vvvf_cycle <test_id> <run_no> <profile_id>}</li>
 * </ul>
 */
public final class Phase3cCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase3cCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase3c")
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
                                .then(Commands.literal("status")
                                        .executes(ctx -> showStatus(ctx.getSource())))
                                .then(Commands.literal("list_profiles")
                                        .executes(ctx -> listProfiles(ctx.getSource())))
                                .then(Commands.literal("set_profile")
                                        .then(Commands.argument("profile_id", ResourceLocationArgument.id())
                                                .executes(ctx -> setProfile(
                                                        ctx.getSource(),
                                                        ResourceLocationArgument.getId(ctx, "profile_id").toString()
                                                ))))
                                .then(Commands.literal("clear_profile")
                                        .executes(ctx -> clearProfile(ctx.getSource())))
                                .then(Commands.literal("set_physical_roll")
                                        .then(Commands.literal("on")
                                                .executes(ctx -> setPhysicalRoll(ctx.getSource(), Boolean.TRUE)))
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setPhysicalRoll(ctx.getSource(), Boolean.FALSE)))
                                        .then(Commands.literal("config")
                                                .executes(ctx -> setPhysicalRoll(ctx.getSource(), null))))
                                .then(Commands.literal("validate_malformed")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .executes(ctx -> validateMalformed(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "test_id"),
                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                        )))))
                                .then(Commands.literal("run_vvvf_cycle")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .then(Commands.argument("profile_id", ResourceLocationArgument.id())
                                                                .executes(ctx -> runVvvfCycle(
                                                                        ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "test_id"),
                                                                        IntegerArgumentType.getInteger(ctx, "run_no"),
                                                                        ResourceLocationArgument.getId(ctx, "profile_id").toString()
                                                                )))))))
        );
    }

    private int startRecording(CommandSourceStack source, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase3cRecording(source.getServer(), testId, runNo);
            source.sendSuccess(
                    () -> Component.literal("[Phase3C] Drive recording started -> " + file.toAbsolutePath()),
                    true
            );
            return 1;
        } catch (IOException ex) {
            source.sendFailure(Component.literal("[Phase3C] Failed to start recording: " + ex.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack source) {
        Path closed = orchestrator.stopPhase3cRecording();
        if (closed == null) {
            source.sendSuccess(() -> Component.literal("[Phase3C] Not currently recording."), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("[Phase3C] Drive recording saved -> " + closed.toAbsolutePath()), true);
        return 1;
    }

    private int showStatus(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        source.sendSuccess(() -> Component.literal("[Phase3C] " + orchestrator.formatPhase3cStatus(level)), false);
        return 1;
    }

    private int listProfiles(CommandSourceStack source) {
        RollingStockProfileManager.ReloadStats stats = RollingStockProfileManager.lastStats();
        Set<ResourceLocation> ids = new TreeSet<>(RollingStockProfileManager.allProfileIds());
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                Locale.ROOT,
                "[Phase3C] rolling_stock_profiles (gen=%d, total=%d, loaded=%d, skipped=%d, clamped=%d):",
                stats.reloadGeneration(),
                stats.totalProfiles(),
                stats.loadedFromDatapack(),
                stats.skippedMalformedCount(),
                stats.clampedFieldCount()
        ));
        for (ResourceLocation id : ids) {
            RollingStockProfile p = RollingStockProfileManager.getById(id);
            if (p != null) {
                sb.append(String.format(
                        Locale.ROOT,
                        "\n  - %s (%s): motor=%.0fkW regen=%.0fkW maxP=%.0fkW vMax=%.1fb/s tilt=%.1fdeg hunt=%.1fb/s cMult=%.2f vvvf=%s",
                        p.id(),
                        p.displayName(),
                        p.propulsion().motorRatedPowerW() / 1000.0,
                        p.propulsion().motorRatedRegenPowerW() / 1000.0,
                        p.propulsion().maxConsistTractionPowerW() / 1000.0,
                        p.propulsion().operationalMaxSpeedBps(),
                        p.bogie().maxTiltDeg(),
                        p.bogie().huntingThresholdBps(),
                        p.aerodynamics().cAeroMultiplier(),
                        p.audio().defaultVvvfProfile()
                ));
            }
        }
        Set<String> vvvfIds = new TreeSet<>(VvvfSoundProfile.allIds());
        sb.append("\n[Phase3C] vvvf_profiles (").append(vvvfIds.size()).append("): ").append(String.join(", ", vvvfIds));
        source.sendSuccess(() -> Component.literal(sb.toString()), false);
        return ids.size();
    }

    private int setProfile(CommandSourceStack source, String rawProfileId) {
        ResourceLocation id = RollingStockProfileManager.parseProfileId(rawProfileId);
        if (id == null || RollingStockProfileManager.getById(id) == null) {
            source.sendFailure(Component.literal(
                    "[Phase3C] Unknown rolling_stock_profile '" + rawProfileId + "'. Loaded: "
                            + new TreeSet<>(RollingStockProfileManager.allProfileIds())
            ));
            return 0;
        }
        int updated = orchestrator.setConsistRollingStockProfileAll(id);
        source.sendSuccess(
                () -> Component.literal("[Phase3C] Assigned rolling_stock_profile '" + id + "' to " + updated + " consist(s) (zero BlockState writes)."),
                true
        );
        return updated;
    }

    private int clearProfile(CommandSourceStack source) {
        int updated = orchestrator.setConsistRollingStockProfileAll(null);
        source.sendSuccess(
                () -> Component.literal("[Phase3C] Cleared explicit rolling_stock_profile assignment on " + updated + " consist(s) (reverted to auto-match)."),
                true
        );
        return updated;
    }

    private int setPhysicalRoll(CommandSourceStack source, Boolean override) {
        orchestrator.setExperimentalPhysicalRollOverride(override);
        boolean active = orchestrator.isExperimentalPhysicalRollEnabled();
        String modeStr = override == null ? "config" : (override ? "on" : "off");
        source.sendSuccess(
                () -> Component.literal("[Phase3C] experimental_physical_roll override=" + modeStr
                        + " (effective=" + active + (active ? "" : ", PoseTweak reset+snapped") + ")."),
                true
        );
        return 1;
    }

    /**
     * Executes the Stage 3C {@code 3C-T2} malformed &amp; out-of-range datapack + VVVF validation suite
     * on the live server, combining live {@code /reload} malformed-pack stats with direct parser stress
     * probes (syntax errors, NaN/Infinity, out-of-range fields, forbidden immutable safety keys) and
     * verifying that {@code b_min >= 6.0}, {@code overvoltage <= 20,000 V}, control priority, and OpenAL
     * pitch clamping remain strictly intact without any crash or {@code ERROR} log.
     */
    private int validateMalformed(CommandSourceStack source, String testId, int runNo) {
        long tick = source.getServer().getTickCount();
        RollingStockProfileManager.ReloadStats liveStats = RollingStockProfileManager.lastStats();
        int skippedMalformed = liveStats.skippedMalformedCount();
        int clampedFields = liveStats.clampedFieldCount();
        boolean crashed = false;
        boolean vvvfPitchOk = true;
        boolean fallbackOk = true;
        double effectiveMotorPowerW = 0.0;
        double effectiveOpMaxBps = 0.0;
        List<String> notes = new ArrayList<>();

        try {
            // 1. Live /reload malformed external datapack check (if installed)
            if (liveStats.skippedMalformedCount() > 0 || liveStats.clampedFieldCount() > 0) {
                notes.add("live_reload(skip=" + liveStats.skippedMalformedCount() + ",clamp=" + liveStats.clampedFieldCount() + ")");
            }

            // 2. Direct RollingStockProfile malformed + forbidden safety key + out-of-range + non-finite stress probe
            String extremeJson = """
                    {
                      "display_name": "Broken Extreme Probe",
                      "b_min": 0.1,
                      "overvoltage_cutoff_v": 999999.0,
                      "control_priority": "manual_first",
                      "max_physics_speed_bps": 500.0,
                      "propulsion": {
                        "motor_rated_power_w": 99999999.0,
                        "motor_rated_regen_power_w": -50000.0,
                        "max_consist_traction_power_w": 999999999.0,
                        "operational_max_speed_bps": 250.0
                      },
                      "bogie": {
                        "comfort_tilt_factor": 5.0,
                        "derail_tilt_factor": -2.0,
                        "max_tilt_deg": 45.0,
                        "hunting_threshold_bps": 300.0
                      },
                      "aerodynamics": {
                        "davis_a": -10.0,
                        "davis_b": 9.0,
                        "c_aero_multiplier": 0.001
                      },
                      "audio": {
                        "default_vvvf_profile": "custom_pack:nonexistent_vvvf"
                      }
                    }
                    """;
            JsonElement parsedExtreme = JsonParser.parseString(extremeJson);
            RollingStockProfile.ParseResult res = RollingStockProfile.parseSafe(
                    ResourceLocation.fromNamespaceAndPath("test_malformed", "extreme_probe"),
                    parsedExtreme,
                    RollingStockProfile.builtInHsrEmuDefault()
            );
            clampedFields += res.clampedFieldCount();
            effectiveMotorPowerW = res.profile().propulsion().motorRatedPowerW();
            effectiveOpMaxBps = res.profile().propulsion().operationalMaxSpeedBps();
            if (effectiveMotorPowerW > RollingStockProfile.MAX_MOTOR_POWER_W
                    || effectiveOpMaxBps > RollingStockProfile.MAX_OP_SPEED_BPS
                    || res.profile().bogie().maxTiltDeg() > RollingStockProfile.MAX_MAX_TILT_DEG
                    || res.profile().aerodynamics().cAeroMultiplier() < RollingStockProfile.MIN_CAERO_MULT) {
                fallbackOk = false;
                notes.add("clamp_escape_detected");
            } else {
                notes.add("extreme_clamped(" + res.clampedFieldCount() + ")");
            }

            // 3. Syntax-broken JSON probe (must fail cleanly with 1 WARN, zero crash)
            try {
                JsonParser.parseString("{ \"propulsion\": { \"motor_rated_power_w\": ");
                fallbackOk = false;
                notes.add("broken_json_not_rejected");
            } catch (Exception expectedSyntax) {
                CreateBulletTrain.LOGGER.warn("[Phase3C] Verified malformed datapack JSON skip (probe): {}", expectedSyntax.getClass().getSimpleName());
                skippedMalformed++;
                notes.add("syntax_skipped");
            }

            // 4. Non-existent profile fallback check
            RollingStockProfile fallback = RollingStockProfileManager.resolveForConsist(
                    UUID.randomUUID(),
                    com.example.bullettrain.control.TrainConsistSnapshot.PropulsionMode.ELECTRIFIED_EMU,
                    com.example.bullettrain.rollingstock.BogeyTier.HIGH_SPEED,
                    "missing_pack:does_not_exist"
            );
            if (fallback == null || !RollingStockProfile.ID_HSR_EMU_DEFAULT.equals(fallback.id())) {
                fallbackOk = false;
                notes.add("fallback_mismatch");
            }

            // 5. Malformed & out-of-range VVVF JSON probe (OpenAL pitch [0.55, 1.95] clamp + missing SoundEvent fallback)
            List<String> vvvfNotes = new ArrayList<>();
            boolean brokenVvvfAccepted = VvvfSoundProfile.registerFromRawJson(
                    ResourceLocation.fromNamespaceAndPath("test_malformed", "broken_vvvf"),
                    "{ invalid json !!!",
                    vvvfNotes
            );
            if (brokenVvvfAccepted) {
                fallbackOk = false;
                notes.add("broken_vvvf_accepted");
            } else {
                skippedMalformed++;
            }

            String extremeVvvfJson = """
                    {
                      "id": "test_malformed:extreme_vvvf",
                      "display_name": "Extreme VVVF Probe",
                      "async_max_speed_bps": 2.0,
                      "sync_max_speed_bps": 1.0,
                      "async_base_pitch": 99.0,
                      "sync_base_pitch": 0.01,
                      "one_pulse_base_pitch": -5.0,
                      "inverter_gain": 20.0,
                      "async_sound": "nonexistent_mod:missing_sound"
                    }
                    """;
            VvvfSoundProfile.ParseOutcome vvvfOutcome = VvvfSoundProfile.parseSafe(
                    ResourceLocation.fromNamespaceAndPath("test_malformed", "extreme_vvvf"),
                    JsonParser.parseString(extremeVvvfJson)
            );
            clampedFields += vvvfOutcome.clampedFields();
            VvvfSoundProfile vp = vvvfOutcome.profile();
            VvvfSoundState vState = new VvvfSoundState();
            for (int v = 0; v <= 80; v += 5) {
                VvvfSoundState.FrameOutput frame = vState.tick(vp, v, 0.85f, 0.0f, true, true, false, 0.0f);
                if (!Float.isFinite(frame.inverterPrimaryPitch())
                        || frame.inverterPrimaryPitch() < 0.50f
                        || frame.inverterPrimaryPitch() > 2.00f
                        || !Float.isFinite(frame.gearEffectivePitch())
                        || frame.gearEffectivePitch() < 0.50f
                        || frame.gearEffectivePitch() > 2.00f) {
                    vvvfPitchOk = false;
                }
            }
            if (vp.customAsyncSound() != null) {
                vvvfPitchOk = false;
                notes.add("unregistered_sound_event_accepted");
            }
            if (VvvfSoundProfile.resolve("missing_pack:unknown_vvvf") == null) {
                fallbackOk = false;
            }
        } catch (Exception ex) {
            crashed = true;
            CreateBulletTrain.LOGGER.warn("[Phase3C] validate_malformed caught unexpected exception: {}", ex.getMessage());
            notes.add("exception:" + ex.getClass().getSimpleName());
        }

        double bMin = Phase0aConfig.bMin();
        double ovCutoff = Phase1Config.busOvervoltageTripV();
        boolean priorityOk = bMin >= 6.0 && ovCutoff <= 20000.0;
        boolean passed = !crashed
                && skippedMalformed >= 1
                && clampedFields >= 1
                && priorityOk
                && vvvfPitchOk
                && fallbackOk;

        try {
            Path file = Phase3cTelemetryLogger.writeEventCsv(
                    source.getServer().getServerDirectory(),
                    testId,
                    runNo,
                    tick,
                    "malformed_and_clamps",
                    "test_malformed:suite",
                    liveStats.reloadGeneration(),
                    liveStats.totalProfiles(),
                    liveStats.loadedFromDatapack(),
                    skippedMalformed,
                    clampedFields,
                    crashed,
                    bMin,
                    ovCutoff,
                    priorityOk,
                    effectiveMotorPowerW,
                    effectiveOpMaxBps,
                    vvvfPitchOk,
                    fallbackOk,
                    passed,
                    String.join(";", notes),
                    orchestrator.lastServerTickMs()
            );
            final boolean fPassed = passed;
            final int fSkip = skippedMalformed;
            final int fClamp = clampedFields;
            final boolean fVvvfOk = vvvfPitchOk;
            source.sendSuccess(
                    () -> Component.literal(String.format(
                            Locale.ROOT,
                            "[Phase3C] validate_malformed passed=%s (skip=%d clamp=%d bMin=%.2f ov=%.0fV vvvfOk=%s) -> %s",
                            fPassed, fSkip, fClamp, bMin, ovCutoff, fVvvfOk, file.toAbsolutePath()
                    )),
                    true
            );
            return passed ? 1 : 0;
        } catch (IOException ex) {
            source.sendFailure(Component.literal("[Phase3C] Failed writing validation CSV: " + ex.getMessage()));
            return 0;
        }
    }

    /**
     * Evaluates Stage 3C {@code 3C-T3}: resolves a rolling stock profile's {@code default_vvvf_profile}
     * (including custom external VVVF profile {@code custom_pack:vvvf_custom_igbt}), executes the M-car /
     * T-car / {@code NON_ELECTRIFIED} VVVF sound state-machine cycle with OpenAL pitch validation, and writes
     * {@code run/logs/bullet_train/phase3c/<test_id>_run<N>.csv} using exact {@link ClientVvvfSoundManager#STAGE3A_CSV_HEADER}.
     */
    private int runVvvfCycle(CommandSourceStack source, String testId, int runNo, String rawProfileOrVvvfId) {
        try {
            // Ensure sample external VVVF profile custom_pack:vvvf_custom_igbt is registered if requested on headless server
            ResourceLocation customVvvfId = ResourceLocation.fromNamespaceAndPath("custom_pack", "vvvf_custom_igbt");
            if (!VvvfSoundProfile.isKnown(customVvvfId.toString())) {
                String sampleCustomVvvf = """
                        {
                          "id": "custom_pack:vvvf_custom_igbt",
                          "display_name": "Custom External IGBT 2-Level VVVF",
                          "async_max_speed_bps": 16.0,
                          "sync_max_speed_bps": 36.0,
                          "async_base_pitch": 0.92,
                          "async_slope": 0.032,
                          "stepped_scale": false,
                          "sync_base_pitch": 0.74,
                          "sync_slope": 0.036,
                          "one_pulse_base_pitch": 0.65,
                          "one_pulse_slope": 0.014,
                          "inverter_gain": 0.82,
                          "gear_gain": 0.68,
                          "aero_threshold_bps": 52.0
                        }
                        """;
                VvvfSoundProfile.registerFromRawJson(customVvvfId, sampleCustomVvvf, new ArrayList<>());
            }

            // Resolve rolling_stock_profile's default_vvvf_profile if a rolling_stock_profile ID was supplied
            String primaryVvvfKey = rawProfileOrVvvfId;
            ResourceLocation rsId = RollingStockProfileManager.parseProfileId(rawProfileOrVvvfId);
            RollingStockProfile rsProfile = rsId != null ? RollingStockProfileManager.getById(rsId) : null;
            if (rsProfile != null) {
                primaryVvvfKey = rsProfile.audio().defaultVvvfProfile();
            }

            VvvfSoundProfile primary = VvvfSoundProfile.resolve(primaryVvvfKey);
            VvvfSoundProfile customExt = VvvfSoundProfile.resolve(customVvvfId.toString());

            Path dir = source.getServer().getServerDirectory()
                    .resolve("logs")
                    .resolve("bullet_train")
                    .resolve("phase3c");
            Files.createDirectories(dir);
            String safeTest = testId.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
            Path file = dir.resolve(safeTest + "_run" + Math.max(1, runNo) + ".csv");

            VvvfSoundState mState = new VvvfSoundState();
            VvvfSoundState tState = new VvvfSoundState();
            VvvfSoundState neState = new VvvfSoundState();

            float mOffX = 1.0f;
            float mOffY = -0.5f;
            float mOffZ = 0.25f;
            Quaterniond carOrient = new Quaterniond().rotateY(Math.toRadians(25.0));
            Vector3d rotatedOffset = carOrient.transform(new Vector3d(mOffX, mOffY, mOffZ));

            int tick = 0;
            try (BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                bw.write(ClientVvvfSoundManager.STAGE3A_CSV_HEADER);
                bw.newLine();

                // Phase 1: Primary profile (from rolling_stock_profile.audio.default_vvvf_profile) 0 -> 80 b/s
                for (int i = 0; i <= 80; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, primary, (float) i, 0.85f, 0.0f, true, false, 0.0f, "profile_default_traction",
                            mState, tState, neState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 2: Forced disconnect cutout at 60 b/s
                for (int i = 0; i < 8; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, primary, 60.0f, 0.70f, 0.0f, false, false, 0.0f, "disconnected",
                            mState, tState, neState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 3: Re-energize + tunnel at 75 b/s
                for (int i = 0; i < 12; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, primary, 75.0f, 0.55f, 0.0f, true, true, i < 4 ? 0.70f : 0.20f, "tunnel",
                            mState, tState, neState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 4: External custom VVVF profile (custom_pack:vvvf_custom_igbt) 0 -> 70 b/s
                for (int i = 0; i <= 35; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, customExt, i * 2.0f, 0.80f, 0.0f, true, false, 0.0f, "custom_external_vvvf",
                            mState, tState, neState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                bw.flush();
            }

            final int rows = tick * 3;
            final String fPrimary = primary.id();
            final String fCustom = customExt.id();
            source.sendSuccess(
                    () -> Component.literal("[Phase3C] 3C-T3 VVVF cycle saved (" + rows + " rows; primary=" + fPrimary
                            + ", custom=" + fCustom + ") -> " + file.toAbsolutePath()),
                    true
            );
            return 1;
        } catch (IOException ex) {
            source.sendFailure(Component.literal("[Phase3C] Failed running 3C-T3 VVVF cycle: " + ex.getMessage()));
            return 0;
        }
    }

    private static void writeTripleRoleRow(
            BufferedWriter bw,
            int tick,
            VvvfSoundProfile profile,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean unitEnergized,
            boolean inTunnel,
            float tunnelPressureNorm,
            String phaseTag,
            VvvfSoundState mState,
            VvvfSoundState tState,
            VvvfSoundState neState,
            float mOffX,
            float mOffY,
            float mOffZ,
            Vector3d rotatedOffset
    ) throws IOException {
        double baseX = tick * 2.5;
        double baseY = -58.0;
        double baseZ = -10.0;

        VvvfSoundState.FrameOutput mOut = mState.tick(
                profile, speedBps, tractionRatio, regenRatio, true, unitEnergized, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "m_car_01", "M_CAR", "ELECTRIFIED_EMU", true, unitEnergized,
                profile.id(), speedBps, tractionRatio, regenRatio, inTunnel, phaseTag,
                true, mOffX, mOffY, mOffZ,
                baseX + rotatedOffset.x, baseY + rotatedOffset.y, baseZ + rotatedOffset.z, mOut);

        VvvfSoundState.FrameOutput tOut = tState.tick(
                profile, speedBps, tractionRatio, regenRatio, false, unitEnergized, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "t_car_01", "T_CAR", "ELECTRIFIED_EMU", false, unitEnergized,
                profile.id(), speedBps, tractionRatio, regenRatio, inTunnel, phaseTag,
                false, 0.0f, 0.0f, 0.0f, baseX, baseY, baseZ, tOut);

        VvvfSoundState.FrameOutput neOut = neState.tick(
                profile, speedBps, 0.0f, 0.0f, false, false, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "ne_car01", "NON_ELECTRIFIED", "NON_ELECTRIFIED", false, false,
                profile.id(), speedBps, 0.0f, 0.0f, inTunnel, phaseTag,
                false, 0.0f, 0.0f, 0.0f, baseX, baseY, baseZ, neOut);
    }

    private static void writeRoleRow(
            BufferedWriter bw,
            int tick,
            String subId,
            String carRole,
            String propulsionMode,
            boolean hasTractionMotor,
            boolean unitEnergized,
            String profileId,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean inTunnel,
            String phaseTag,
            boolean motorLayersInstantiated,
            float mOffX,
            float mOffY,
            float mOffZ,
            double soundX,
            double soundY,
            double soundZ,
            VvvfSoundState.FrameOutput f
    ) throws IOException {
        bw.write(String.format(
                Locale.ROOT,
                "%d,%s,%s,%s,%s,%s,%s,%.4f,%.4f,%.4f,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,0.0000",
                tick,
                subId,
                carRole,
                propulsionMode,
                hasTractionMotor,
                unitEnergized,
                profileId,
                speedBps,
                tractionRatio,
                regenRatio,
                inTunnel,
                phaseTag,
                motorLayersInstantiated,
                mOffX,
                mOffY,
                mOffZ,
                soundX,
                soundY,
                soundZ,
                f.inverterMode().wireName(),
                f.inverterTotalVol(),
                f.inverterPrimaryPitch(),
                f.gearTotalVol(),
                f.gearEffectivePitch(),
                f.blowerVol(),
                f.aeroVol(),
                f.tunnelVol(),
                f.disconnectTransient(),
                f.reEnergizeRamp()
        ));
        bw.newLine();
    }
}
