package com.example.bullettrain.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Phase 3 Stage 3A parameters persisted at {@code config/bullet_train-phase3.toml}.
 *
 * <p>Calibrates MT-ratio traction/regen scaling per {@code bullet_train:traction_motor} block
 * (approved Step 0 defaults: {@code 275 kW} traction / {@code 220 kW} regen per motor, {@code 1.10 MW}
 * consist cap so 4M2T matches Phase 2's calibrated 6-car EMU 1:1), {@code NON_ELECTRIFIED} external-drive
 * 2-stage protection parameters, and physical block auto-detection authority.
 */
public final class Phase3Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Phase 3 Stage 3A (M/T Propulsion Split, Traction Motor, Pantograph, Non-Electrified Coexistence)"
        ).push("phase3");
    }

    public static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Enable Phase 3 Stage 3A propulsion mode separation, physical traction_motor/pantograph auto-detection, and MT-ratio scaling.")
            .define("enabled", true);

    public static final ModConfigSpec.DoubleValue MOTOR_RATED_POWER_W = BUILDER
            .comment("Rated electrical traction power per energized bullet_train:traction_motor block in Watts (default 275,000 W -> 4M2T = 1.10 MW, 2M4T = 550 kW).")
            .defineInRange("motor_rated_power_w", 275_000.0, 10_000.0, 5_000_000.0);

    public static final ModConfigSpec.DoubleValue MOTOR_RATED_REGEN_POWER_W = BUILDER
            .comment("Rated regenerative braking power per energized bullet_train:traction_motor block in Watts (default 220,000 W -> 4M2T = 880 kW).")
            .defineInRange("motor_rated_regen_power_w", 220_000.0, 10_000.0, 5_000_000.0);

    public static final ModConfigSpec.DoubleValue MAX_CONSIST_TRACTION_POWER_W = BUILDER
            .comment("Maximum total electrical traction power drawn by an ELECTRIFIED_EMU consist in Watts (default 1,100,000 W; safe margin below single 1.23 MW oil-immersed transformer).")
            .defineInRange("max_consist_traction_power_w", 1_100_000.0, 50_000.0, 50_000_000.0);

    public static final ModConfigSpec.BooleanValue NON_ELECTRIFIED_TARGET_SPEED_CLAMP = BUILDER
            .comment("Stage-1 smooth ceiling clamp for NON_ELECTRIFIED external-drive consists: clamps Loconautics targetSpeed to effectiveLimitBps during normal drive to prevent sawtooth chatter; Stage-2 hard hsrIntervening (powered=false + b_min=6.0) ALWAYS engages unconditionally on actual overspeed/envelope/ATC/EB triggers.")
            .define("non_electrified_target_speed_clamp", true);

    public static final ModConfigSpec.DoubleValue NON_ELECTRIFIED_OVERSPEED_BRAKE_MARGIN_BPS = BUILDER
            .comment("Overspeed margin (blocks/s) above effectiveLimitBps at which NON_ELECTRIFIED consists unconditionally trigger guaranteed braking b_min (default 0.25 b/s).")
            .defineInRange("non_electrified_overspeed_brake_margin_bps", 0.25, 0.05, 2.0);

    public static final ModConfigSpec.BooleanValue ALLOW_VIRTUAL_LEGACY_EMU_FALLBACK = BUILDER
            .comment("If true, consists with 0 physical traction_motor and 0 physical pantograph blocks fall back to legacy Phase 1/2 virtual EMU mode (default false: strictly physical block auto-detection).")
            .define("allow_virtual_legacy_emu_fallback", false);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private Phase3Config() {
    }

    public static boolean enabled() {
        return ENABLED.get();
    }

    public static double motorRatedPowerW() {
        return MOTOR_RATED_POWER_W.get();
    }

    public static double motorRatedRegenPowerW() {
        return MOTOR_RATED_REGEN_POWER_W.get();
    }

    public static double maxConsistTractionPowerW() {
        return MAX_CONSIST_TRACTION_POWER_W.get();
    }

    public static boolean nonElectrifiedTargetSpeedClamp() {
        return NON_ELECTRIFIED_TARGET_SPEED_CLAMP.get();
    }

    public static double nonElectrifiedOverspeedBrakeMarginBps() {
        return NON_ELECTRIFIED_OVERSPEED_BRAKE_MARGIN_BPS.get();
    }

    public static boolean allowVirtualLegacyEmuFallback() {
        return ALLOW_VIRTUAL_LEGACY_EMU_FALLBACK.get();
    }
}
