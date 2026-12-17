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

    public static final ModConfigSpec.IntValue STRINGER_MAX_DEPLOY_DISTANCE_BLOCKS = BUILDER
            .comment("Stage 3B: Maximum route length in blocks for a single catenary stringer deployment (default 256, max 512).")
            .defineInRange("stringer_max_deploy_distance_blocks", 256, 16, 512);

    public static final ModConfigSpec.IntValue STRINGER_STRAIGHT_SPAN_BLOCKS = BUILDER
            .comment("Stage 3B: Nominal straight-track catenary span length in blocks (clamped to CEE maxCatenaryLength - 1; default 28).")
            .defineInRange("stringer_straight_span_blocks", 28, 8, 63);

    public static final ModConfigSpec.IntValue STRINGER_MIN_CURVE_SPAN_BLOCKS = BUILDER
            .comment("Stage 3B: Minimum adaptive span length in blocks on tight curves (default 6).")
            .defineInRange("stringer_min_curve_span_blocks", 6, 4, 16);

    public static final ModConfigSpec.DoubleValue STRINGER_MAX_SAGITTA_BLOCKS = BUILDER
            .comment("Stage 3B: Maximum chord-to-arc sagitta h = L^2/(8R) in blocks used for curve span shortening (default 0.35).")
            .defineInRange("stringer_max_sagitta_blocks", 0.35, 0.05, 1.0);

    public static final ModConfigSpec.DoubleValue STRINGER_MAX_SNAPPED_HORIZ_ERROR_BLOCKS = BUILDER
            .comment("Stage 3B: Post-snap maximum allowed horizontal distance (blocks) between snapped integer chord and curve centerline before auto-bisection (default 0.95; < 1.25 pantograph shoe half-width).")
            .defineInRange("stringer_max_snapped_horiz_error_blocks", 0.95, 0.25, 1.20);

    public static final ModConfigSpec.DoubleValue STRINGER_MAX_SNAPPED_VERT_ERROR_BLOCKS = BUILDER
            .comment("Stage 3B: Post-snap maximum allowed vertical distance (blocks) between snapped wire chord and rail target wire height on grades before auto-bisection (default 1.40; < 2.0 vertical reach).")
            .defineInRange("stringer_max_snapped_vert_error_blocks", 1.40, 0.30, 1.90);

    public static final ModConfigSpec.IntValue STRINGER_AIR_SECTION_GAP_BLOCKS = BUILDER
            .comment("Stage 3B: Unconnected galvanic separation gap width in blocks for AIR_SECTION mode (default 2, configurable 2..4).")
            .defineInRange("stringer_air_section_gap_blocks", 2, 2, 4);

    public static final ModConfigSpec.IntValue STRINGER_COPPER_WIRE_PER_SPAN = BUILDER
            .comment("Stage 3B: Survival copper_wire consumption per connected catenary span (default 4, matching CEE wiresPerSpool; copper_wire_spool is accepted as wiresPerSpool equivalent with empty_spool returned).")
            .defineInRange("stringer_copper_wire_per_span", 4, 1, 16);

    public static final ModConfigSpec.IntValue STRINGER_TUNNEL_CEILING_SCAN_BLOCKS = BUILDER
            .comment("Stage 3B: Upward scan distance (blocks above target wire Y) used by AUTO_TUNNEL mode to detect tunnel ceilings (default 3).")
            .defineInRange("stringer_tunnel_ceiling_scan_blocks", 3, 1, 6);

    public static final ModConfigSpec.ConfigValue<String> STRINGER_DEFAULT_MAST_BLOCK = BUILDER
            .comment("Stage 3B: Default mast block ID used by SINGLE_MAST / AUTO_TUNNEL (outdoor) when offhand holds no valid building block.")
            .define("stringer_default_mast_block", "minecraft:deepslate_brick_wall");

    public static final ModConfigSpec.ConfigValue<String> STRINGER_DEFAULT_ARM_BLOCK = BUILDER
            .comment("Stage 3B: Default cantilever arm block ID used when the selected mast block is not natively recognized as a CEE pole.")
            .define("stringer_default_arm_block", "minecraft:iron_bars");

    public static final ModConfigSpec.BooleanValue EXPERIMENTAL_PHYSICAL_ROLL = BUILDER
            .comment("Stage 3C (Experimental): Apply physical roll to Sable carriage sublevels via public PoseTweak + RailGlue.CONSTRAINTS at ForgeSablePrePhysicsTickEvent LOW. Default FALSE (visual-roll-only finalized safe default).")
            .define("experimental_physical_roll", false);

    public static final ModConfigSpec.DoubleValue EXPERIMENTAL_PHYSICAL_ROLL_MAX_DEG = BUILDER
            .comment("Stage 3C (Experimental): Maximum clamped physical roll magnitude in degrees when experimental_physical_roll is enabled (default 18.0 deg).")
            .defineInRange("experimental_physical_roll_max_deg", 18.0, 0.0, 20.0);

    public static final ModConfigSpec.BooleanValue AUTO_LOWER_PANTOGRAPH_NON_ELECTRIFIED = BUILDER
            .comment("Stage 3D-1: Automatically lower pantographs after continuous loss of catenary wire (non-electrified track) and auto-raise when entering electrified track.")
            .define("auto_lower_pantograph_non_electrified", true);

    public static final ModConfigSpec.IntValue AUTO_LOWER_NO_WIRE_DELAY_TICKS = BUILDER
            .comment("Stage 3D-1: Consecutive ticks without catenary wire before automatic pantograph lowering triggers (default 50 ticks = 2.5s; prevents false lowering at air sections).")
            .defineInRange("auto_lower_no_wire_delay_ticks", 50, 10, 200);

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

    public static int stringerMaxDeployDistanceBlocks() {
        return STRINGER_MAX_DEPLOY_DISTANCE_BLOCKS.get();
    }

    public static int stringerStraightSpanBlocks() {
        return STRINGER_STRAIGHT_SPAN_BLOCKS.get();
    }

    public static int stringerMinCurveSpanBlocks() {
        return STRINGER_MIN_CURVE_SPAN_BLOCKS.get();
    }

    public static double stringerMaxSagittaBlocks() {
        return STRINGER_MAX_SAGITTA_BLOCKS.get();
    }

    public static double stringerMaxSnappedHorizErrorBlocks() {
        return STRINGER_MAX_SNAPPED_HORIZ_ERROR_BLOCKS.get();
    }

    public static double stringerMaxSnappedVertErrorBlocks() {
        return STRINGER_MAX_SNAPPED_VERT_ERROR_BLOCKS.get();
    }

    public static int stringerAirSectionGapBlocks() {
        return STRINGER_AIR_SECTION_GAP_BLOCKS.get();
    }

    public static int stringerCopperWirePerSpan() {
        return STRINGER_COPPER_WIRE_PER_SPAN.get();
    }

    public static int stringerTunnelCeilingScanBlocks() {
        return STRINGER_TUNNEL_CEILING_SCAN_BLOCKS.get();
    }

    public static String stringerDefaultMastBlock() {
        return STRINGER_DEFAULT_MAST_BLOCK.get();
    }

    public static String stringerDefaultArmBlock() {
        return STRINGER_DEFAULT_ARM_BLOCK.get();
    }

    public static boolean experimentalPhysicalRoll() {
        return EXPERIMENTAL_PHYSICAL_ROLL.get();
    }

    public static double experimentalPhysicalRollMaxDeg() {
        return EXPERIMENTAL_PHYSICAL_ROLL_MAX_DEG.get();
    }

    public static boolean autoLowerPantographNonElectrified() {
        return AUTO_LOWER_PANTOGRAPH_NON_ELECTRIFIED.get();
    }

    public static int autoLowerNoWireDelayTicks() {
        return AUTO_LOWER_NO_WIRE_DELAY_TICKS.get();
    }
}
