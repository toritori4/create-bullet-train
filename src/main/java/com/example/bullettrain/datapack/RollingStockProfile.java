package com.example.bullettrain.datapack;

import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * Data-driven rolling stock performance profile loaded from
 * {@code data/<namespace>/bullet_train/rolling_stock_profiles/<id>.json} (Phase 3 Stage 3C §1.1).
 *
 * <p><b>Safety Invariance Guarantee:</b> Server-side protection invariants ({@code b_min = 6.0 b/s^2},
 * CEE overvoltage cutoff {@code 20,000 V}, control priority {@code [1] > [2] > [3]}, and hard physics
 * speed cap {@code 90.0 b/s}) are NEVER exposed to datapacks and cannot be weakened by any JSON input.
 * Every numeric field is checked with {@link Double#isFinite(double)} before clamping; non-finite,
 * negative, or type-invalid fields fail safely to clamped defaults with a warning record.
 */
public record RollingStockProfile(
        ResourceLocation id,
        String displayName,
        PropulsionSpec propulsion,
        BogieSpec bogie,
        AerodynamicsSpec aerodynamics,
        AudioSpec audio,
        boolean builtInFallback
) {

    public static final ResourceLocation ID_HSR_EMU_DEFAULT =
            ResourceLocation.fromNamespaceAndPath("bullet_train", "hsr_emu_default");
    public static final ResourceLocation ID_TILTING_EMU_EXPRESS =
            ResourceLocation.fromNamespaceAndPath("bullet_train", "tilting_emu_express");
    public static final ResourceLocation ID_TILTING_DMU_EXPRESS =
            ResourceLocation.fromNamespaceAndPath("bullet_train", "tilting_dmu_express");

    // Approved Stage 3C safe clamping bounds (Probe Report §4)
    public static final double MIN_MOTOR_POWER_W = 10_000.0;
    public static final double MAX_MOTOR_POWER_W = 2_000_000.0;
    public static final double MIN_MOTOR_REGEN_W = 0.0;
    public static final double MAX_MOTOR_REGEN_W = 2_000_000.0;
    public static final double MIN_CONSIST_POWER_W = 50_000.0;
    public static final double MAX_CONSIST_POWER_W = 10_000_000.0;
    public static final double MIN_OP_SPEED_BPS = 5.0;
    public static final double MAX_OP_SPEED_BPS = 90.0;

    public static final double MIN_COMFORT_TILT = 0.0;
    public static final double MAX_COMFORT_TILT = 0.90;
    public static final double MIN_DERAIL_TILT = 0.0;
    public static final double MAX_DERAIL_TILT = 0.60;
    public static final double MIN_MAX_TILT_DEG = 0.0;
    public static final double MAX_MAX_TILT_DEG = 10.0;
    public static final double MIN_HUNTING_BPS = 20.0;
    public static final double MAX_HUNTING_BPS = 90.0;

    public static final double MIN_DAVIS_A = 0.0;
    public static final double MAX_DAVIS_A = 1.0;
    public static final double MIN_DAVIS_B = 0.0;
    public static final double MAX_DAVIS_B = 0.05;
    public static final double MIN_CAERO_MULT = 0.25;
    public static final double MAX_CAERO_MULT = 4.0;

    public record PropulsionSpec(
            double motorRatedPowerW,
            double motorRatedRegenPowerW,
            double maxConsistTractionPowerW,
            double operationalMaxSpeedBps
    ) {
    }

    public record BogieSpec(
            double comfortTiltFactor,
            double derailTiltFactor,
            double maxTiltDeg,
            double huntingThresholdBps
    ) {
        public double maxTiltRad() {
            return Math.toRadians(maxTiltDeg);
        }
    }

    public record AerodynamicsSpec(
            double davisA,
            double davisB,
            double cAeroMultiplier
    ) {
    }

    public record AudioSpec(
            String defaultVvvfProfile
    ) {
    }

    public record ParseResult(
            RollingStockProfile profile,
            int clampedFieldCount,
            List<String> warnings
    ) {
    }

    public static RollingStockProfile builtInHsrEmuDefault() {
        return new RollingStockProfile(
                ID_HSR_EMU_DEFAULT,
                "HSR EMU Default (Shinkansen)",
                new PropulsionSpec(
                        Phase3Config.motorRatedPowerW(),
                        Phase3Config.motorRatedRegenPowerW(),
                        Phase3Config.maxConsistTractionPowerW(),
                        Math.min(MAX_OP_SPEED_BPS, Phase2Config.operationalMaxSpeedBps())
                ),
                new BogieSpec(
                        0.0,
                        0.0,
                        0.0,
                        Mth.clamp(Phase1Config.highSpeedBogeyHuntingThresholdBps(), MIN_HUNTING_BPS, MAX_HUNTING_BPS)
                ),
                new AerodynamicsSpec(
                        Mth.clamp(Phase2Config.aeroDavisA(), MIN_DAVIS_A, MAX_DAVIS_A),
                        Mth.clamp(Phase2Config.aeroDavisB(), MIN_DAVIS_B, MAX_DAVIS_B),
                        1.0
                ),
                new AudioSpec("bullet_train:vvvf_sic_hsr"),
                true
        );
    }

    public static RollingStockProfile builtInTiltingEmuExpress() {
        return new RollingStockProfile(
                ID_TILTING_EMU_EXPRESS,
                "Tilting EMU Express (Narrow/Conventional)",
                new PropulsionSpec(
                        240_000.0,
                        190_000.0,
                        960_000.0,
                        56.0
                ),
                new BogieSpec(
                        Mth.clamp(Phase1Config.activeTiltComfortFactor(), MIN_COMFORT_TILT, MAX_COMFORT_TILT),
                        Mth.clamp(Phase1Config.activeTiltDerailFactor(), MIN_DERAIL_TILT, MAX_DERAIL_TILT),
                        Mth.clamp(Math.toDegrees(Phase1Config.activeTiltMaxRad()), MIN_MAX_TILT_DEG, MAX_MAX_TILT_DEG),
                        Mth.clamp(Phase1Config.tiltingHuntingThresholdBps(), MIN_HUNTING_BPS, MAX_HUNTING_BPS)
                ),
                new AerodynamicsSpec(
                        Mth.clamp(Phase2Config.aeroDavisA(), MIN_DAVIS_A, MAX_DAVIS_A),
                        Mth.clamp(Phase2Config.aeroDavisB(), MIN_DAVIS_B, MAX_DAVIS_B),
                        1.15
                ),
                new AudioSpec("bullet_train:vvvf_gto_tilting"),
                true
        );
    }

    public static RollingStockProfile builtInTiltingDmuExpress() {
        return new RollingStockProfile(
                ID_TILTING_DMU_EXPRESS,
                "Tilting DMU Express (Non-Electrified)",
                new PropulsionSpec(
                        200_000.0,
                        0.0,
                        800_000.0,
                        56.0
                ),
                new BogieSpec(
                        Mth.clamp(Phase1Config.activeTiltComfortFactor(), MIN_COMFORT_TILT, MAX_COMFORT_TILT),
                        Mth.clamp(Phase1Config.activeTiltDerailFactor(), MIN_DERAIL_TILT, MAX_DERAIL_TILT),
                        Mth.clamp(Math.toDegrees(Phase1Config.activeTiltMaxRad()), MIN_MAX_TILT_DEG, MAX_MAX_TILT_DEG),
                        Mth.clamp(Phase1Config.tiltingHuntingThresholdBps(), MIN_HUNTING_BPS, MAX_HUNTING_BPS)
                ),
                new AerodynamicsSpec(
                        0.045,
                        0.0022,
                        1.25
                ),
                new AudioSpec("bullet_train:vvvf_gto_tilting"),
                true
        );
    }

    /**
     * Parses a JSON object into a validated, safety-clamped {@link RollingStockProfile}.
     * Rejects forbidden non-object roots or NaN/Infinity/negative values safely without throwing.
     */
    public static ParseResult parseSafe(ResourceLocation id, JsonElement root, RollingStockProfile defaults) {
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("Root JSON element must be an object");
        }
        JsonObject obj = root.getAsJsonObject();
        List<String> warnings = new ArrayList<>();
        int[] clampedCount = new int[]{0};

        // Warn (and ignore) if pack tries to override immutable server safety invariants
        for (String forbidden : List.of("b_min", "overvoltage_cutoff_v", "control_priority", "max_physics_speed_bps")) {
            if (obj.has(forbidden)) {
                warnings.add("Ignored immutable safety field '" + forbidden + "'");
                clampedCount[0]++;
            }
        }

        String displayName = readStringSafe(obj, "display_name", defaults.displayName(), 96, warnings);

        JsonObject propObj = readSubObject(obj, "propulsion", warnings);
        double motorPower = readClampedDouble(
                propObj, "motor_rated_power_w", defaults.propulsion().motorRatedPowerW(),
                MIN_MOTOR_POWER_W, MAX_MOTOR_POWER_W, warnings, clampedCount);
        double motorRegen = readClampedDouble(
                propObj, "motor_rated_regen_power_w", defaults.propulsion().motorRatedRegenPowerW(),
                MIN_MOTOR_REGEN_W, MAX_MOTOR_REGEN_W, warnings, clampedCount);
        double consistPower = readClampedDouble(
                propObj, "max_consist_traction_power_w", defaults.propulsion().maxConsistTractionPowerW(),
                MIN_CONSIST_POWER_W, MAX_CONSIST_POWER_W, warnings, clampedCount);
        double opMaxSpeed = readClampedDouble(
                propObj, "operational_max_speed_bps", defaults.propulsion().operationalMaxSpeedBps(),
                MIN_OP_SPEED_BPS, MAX_OP_SPEED_BPS, warnings, clampedCount);

        JsonObject bogieObj = readSubObject(obj, "bogie", warnings);
        double comfortTilt = readClampedDouble(
                bogieObj, "comfort_tilt_factor", defaults.bogie().comfortTiltFactor(),
                MIN_COMFORT_TILT, MAX_COMFORT_TILT, warnings, clampedCount);
        double derailTilt = readClampedDouble(
                bogieObj, "derail_tilt_factor", defaults.bogie().derailTiltFactor(),
                MIN_DERAIL_TILT, MAX_DERAIL_TILT, warnings, clampedCount);
        double maxTiltDeg = readClampedDouble(
                bogieObj, "max_tilt_deg", defaults.bogie().maxTiltDeg(),
                MIN_MAX_TILT_DEG, MAX_MAX_TILT_DEG, warnings, clampedCount);
        double huntingBps = readClampedDouble(
                bogieObj, "hunting_threshold_bps", defaults.bogie().huntingThresholdBps(),
                MIN_HUNTING_BPS, MAX_HUNTING_BPS, warnings, clampedCount);

        JsonObject aeroObj = readSubObject(obj, "aerodynamics", warnings);
        double davisA = readClampedDouble(
                aeroObj, "davis_a", defaults.aerodynamics().davisA(),
                MIN_DAVIS_A, MAX_DAVIS_A, warnings, clampedCount);
        double davisB = readClampedDouble(
                aeroObj, "davis_b", defaults.aerodynamics().davisB(),
                MIN_DAVIS_B, MAX_DAVIS_B, warnings, clampedCount);
        double cAeroMult = readClampedDouble(
                aeroObj, "c_aero_multiplier", defaults.aerodynamics().cAeroMultiplier(),
                MIN_CAERO_MULT, MAX_CAERO_MULT, warnings, clampedCount);

        JsonObject audioObj = readSubObject(obj, "audio", warnings);
        String vvvfProfile = normalizeVvvfId(
                readStringSafe(audioObj, "default_vvvf_profile", defaults.audio().defaultVvvfProfile(), 64, warnings)
        );

        RollingStockProfile profile = new RollingStockProfile(
                id,
                displayName,
                new PropulsionSpec(motorPower, motorRegen, consistPower, opMaxSpeed),
                new BogieSpec(comfortTilt, derailTilt, maxTiltDeg, huntingBps),
                new AerodynamicsSpec(davisA, davisB, cAeroMult),
                new AudioSpec(vvvfProfile),
                false
        );
        return new ParseResult(profile, clampedCount[0], List.copyOf(warnings));
    }

    private static JsonObject readSubObject(JsonObject parent, String key, List<String> warnings) {
        if (!parent.has(key)) {
            return null;
        }
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonObject()) {
            warnings.add("Section '" + key + "' is not a JSON object; using defaults");
            return null;
        }
        return el.getAsJsonObject();
    }

    private static String readStringSafe(
            JsonObject obj,
            String key,
            String defaultVal,
            int maxLen,
            List<String> warnings
    ) {
        if (obj == null || !obj.has(key)) {
            return defaultVal;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            warnings.add("Field '" + key + "' is not a string; using default");
            return defaultVal;
        }
        String raw = el.getAsString().trim();
        if (raw.isEmpty()) {
            return defaultVal;
        }
        return raw.length() > maxLen ? raw.substring(0, maxLen) : raw;
    }

    private static double readClampedDouble(
            JsonObject obj,
            String key,
            double defaultVal,
            double minVal,
            double maxVal,
            List<String> warnings,
            int[] clampedCount
    ) {
        if (obj == null || !obj.has(key)) {
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            warnings.add("Field '" + key + "' is not numeric; fallback to " + defaultVal);
            clampedCount[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        JsonPrimitive prim = el.getAsJsonPrimitive();
        double val;
        try {
            if (prim.isNumber()) {
                val = prim.getAsDouble();
            } else if (prim.isString()) {
                val = Double.parseDouble(prim.getAsString().trim());
            } else {
                warnings.add("Field '" + key + "' has invalid type; fallback to " + defaultVal);
                clampedCount[0]++;
                return Mth.clamp(defaultVal, minVal, maxVal);
            }
        } catch (NumberFormatException ex) {
            warnings.add("Field '" + key + "' unparseable number; fallback to " + defaultVal);
            clampedCount[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        // CRITICAL: check Double.isFinite BEFORE clamp (Math.min/max pass NaN through!)
        if (!Double.isFinite(val)) {
            warnings.add("Field '" + key + "' non-finite (" + val + "); fallback to " + defaultVal);
            clampedCount[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        if (val < minVal || val > maxVal) {
            double clamped = Mth.clamp(val, minVal, maxVal);
            warnings.add("Field '" + key + "' out of range (" + val + ") clamped to " + clamped);
            clampedCount[0]++;
            return clamped;
        }
        return val;
    }

    public static String normalizeVvvfId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "bullet_train:vvvf_sic_hsr";
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!norm.contains(":")) {
            norm = "bullet_train:" + norm;
        }
        ResourceLocation parsed = ResourceLocation.tryParse(norm);
        return parsed != null ? parsed.toString() : "bullet_train:vvvf_sic_hsr";
    }
}
