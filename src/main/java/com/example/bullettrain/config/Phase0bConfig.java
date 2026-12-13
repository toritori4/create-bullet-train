package com.example.bullettrain.config;

import java.util.Locale;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Phase 0B parameters persisted at {@code config/bullet_train-phase0b.toml} (Phase 0B §3.4).
 *
 * <p>Initial CEE verification conditions remain locked to Phase 0A baselines:
 * 75.0 b/s cruise, 2 Sable substeps ({@code dt = 0.025 s}), +2 tick collider estimate,
 * and unchanged Phase 0A stopping protection constants.
 */
public final class Phase0bConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Phase 0B Async CEE Collection & Benchmark Parameters",
                "High-voltage reference band (10-15 kV) provides thermal headroom below CEE copper catenary 199.8 A break limit."
        ).push("phase0b");
    }

    public static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Enable Phase 0B CEE circuit bridge integration.")
            .define("enabled", true);

    public static final ModConfigSpec.IntValue MAX_RESULT_AGE_TICKS = BUILDER
            .comment("Maximum allowed age (obs_tick - solved_tick) in ticks before a CEE solver snapshot is treated as TTL-expired.")
            .defineInRange("max_result_age_ticks", 2, 1, 20);

    public static final ModConfigSpec.DoubleValue GROUND_RESISTANCE_OHM = BUILDER
            .comment("Grounding bogey resistance in Ohms (converted to Siemens 1.0/R for CircuitBuilder#ground).")
            .defineInRange("ground_resistance_ohm", 0.1, 0.001, 100.0);

    public static final ModConfigSpec.DoubleValue PANTO_CONTACT_RESISTANCE_OHM = BUILDER
            .comment("Pantograph collector shoe contact resistance in Ohms (strictly > 0).")
            .defineInRange("panto_contact_resistance_ohm", 0.05, 0.001, 100.0);

    public static final ModConfigSpec.DoubleValue PANTO_HEIGHT_ABOVE_RAIL_M = BUILDER
            .comment("Nominal pantograph collector head height above horizontal bogey/rail reference Y (blocks).")
            .defineInRange("panto_height_above_rail_m", 5.5, 0.5, 16.0);

    public static final ModConfigSpec.DoubleValue PANTO_SHOE_HALF_WIDTH_M = BUILDER
            .comment("Lateral half-width of the pantograph collector shoe (blocks).")
            .defineInRange("panto_shoe_half_width_m", 1.25, 0.1, 4.0);

    public static final ModConfigSpec.DoubleValue PANTO_VERTICAL_REACH_M = BUILDER
            .comment("Vertical tolerance (+/- blocks around nominal pantograph height) for catenary wire contact.")
            .defineInRange("panto_vertical_reach_m", 2.0, 0.2, 6.0);

    public static final ModConfigSpec.DoubleValue NOMINAL_BUS_VOLTAGE_V = BUILDER
            .comment("Nominal HV catenary bus voltage in Volts (default 12,000 V for 10-15 kV oil-transformer substation testing).")
            .defineInRange("nominal_bus_voltage_v", 12000.0, 500.0, 50000.0);

    public static final ModConfigSpec.DoubleValue MIN_OPERATING_VOLTAGE_V = BUILDER
            .comment("Minimum bus voltage magnitude (V) required to sustain traction.")
            .defineInRange("min_operating_voltage_v", 1500.0, 100.0, 25000.0);

    public static final ModConfigSpec.DoubleValue MAX_OPERATING_VOLTAGE_V = BUILDER
            .comment("Maximum bus voltage magnitude (V) before regenerative reverse-feed is curtailed for overvoltage protection.")
            .defineInRange("max_operating_voltage_v", 20000.0, 1000.0, 100000.0);

    public static final ModConfigSpec.DoubleValue IDLE_AUX_RESISTANCE_OHM = BUILDER
            .comment("High-impedance voltage-sense / auxiliary resistance (Ohms) used when traction demand is zero.")
            .defineInRange("idle_aux_resistance_ohm", 100000.0, 100.0, 1.0e7);

    public static final ModConfigSpec.DoubleValue MIN_LOAD_RESISTANCE_OHM = BUILDER
            .comment("Safety floor for virtual traction load resistance in Ohms (strictly > 0).")
            .defineInRange("min_load_resistance_ohm", 1.0, 0.05, 1000.0);

    public static final ModConfigSpec.DoubleValue MOTOR_EFFICIENCY = BUILDER
            .comment("Electrical-to-mechanical traction drivetrain efficiency (0.1..1.0).")
            .defineInRange("motor_efficiency", 0.90, 0.1, 1.0);

    public static final ModConfigSpec.DoubleValue MECHANICAL_POWER_SCALE = BUILDER
            .comment("Scale factor converting Sable mass * accel * max(v, v_base) into Watts for Phase 0B bench calibration.")
            .defineInRange("mechanical_power_scale", 1.0, 1.0e-4, 1.0e4);

    public static final ModConfigSpec.DoubleValue BASE_POWER_SPEED_BPS = BUILDER
            .comment("Minimum effective speed floor (blocks/s) in P = M * a * max(v, v_base) to prevent standstill singularity.")
            .defineInRange("base_power_speed_bps", 5.0, 0.5, 30.0);

    public static final ModConfigSpec.DoubleValue MAX_TRACTION_POWER_W = BUILDER
            .comment("Maximum electrical traction draw limit in Watts (default 2.0 MW; below 12 kV * 199.8 A = 2.40 MW copper wire ceiling).")
            .defineInRange("max_traction_power_w", 2_000_000.0, 1000.0, 50_000_000.0);

    public static final ModConfigSpec.DoubleValue MAX_TRACTION_ACCEL_BPS2 = BUILDER
            .comment("Maximum commanded electrical traction acceleration in blocks/s^2 (must exceed 0.09 * 75 = 6.75 b/s^2 Sable universal drag).")
            .defineInRange("max_traction_accel_bps2", 12.0, 0.5, 40.0);

    public static final ModConfigSpec.DoubleValue CRUISE_SPEED_KP = BUILDER
            .comment("Proportional gain (1/s) for bench_load closed-loop speed tracking around Sable universal drag feedforward.")
            .defineInRange("cruise_speed_kp", 2.0, 0.1, 20.0);

    public static final ModConfigSpec.DoubleValue UNIVERSAL_DRAG_COEFF = BUILDER
            .comment("Sable 2.0.6 DimensionPhysics.DEFAULT_UNIVERSAL_DRAG baseline damping coefficient (1/s).")
            .defineInRange("universal_drag_coeff", 0.09, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue MAX_SPEED_CAP_BPS = BUILDER
            .comment("Hard safety speed cap (blocks/s) for electric propulsion (raised to 90.0 b/s in Phase 2 while ATC/protection enforces 80.0 b/s operational ceiling).")
            .defineInRange("max_speed_cap_bps", 90.0, 10.0, 200.0);

    public static final ModConfigSpec.DoubleValue REGEN_SOURCE_RESISTANCE_OHM = BUILDER
            .comment("Internal Norton shunt resistance (Ohms) for the Phase 0B test reverse-feed source (/btdebug phase0b regen_inject).")
            .defineInRange("regen_source_resistance_ohm", 500.0, 1.0, 100000.0);

    public static final ModConfigSpec.DoubleValue REGEN_MAX_CURRENT_A = BUILDER
            .comment("Maximum injected current clamp (A) for test reverse-feed source (kept below copper catenary 199.8 A break limit).")
            .defineInRange("regen_max_current_a", 180.0, 1.0, 500.0);

    public static final ModConfigSpec.ConfigValue<String> TAP_STRATEGY = BUILDER
            .comment("Catenary electrical tap strategy: 'SPAN_CUT' (Path A: InWorldNodeConnection createCut on span entry only, no per-tick relocateCut) "
                    + "or 'ENDPOINT_TAP' (Path B: direct CircuitBuilder endpoint tap with zero WireSimulationState mutation).")
            .define("tap_strategy", "SPAN_CUT");

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private Phase0bConfig() {
    }

    public static boolean enabled() {
        return ENABLED.get();
    }

    public static int maxResultAgeTicks() {
        return MAX_RESULT_AGE_TICKS.get();
    }

    public static double groundResistanceOhm() {
        return GROUND_RESISTANCE_OHM.get();
    }

    public static double groundConductanceSiemens() {
        return 1.0 / Math.max(1.0e-4, GROUND_RESISTANCE_OHM.get());
    }

    public static double pantoContactResistanceOhm() {
        return PANTO_CONTACT_RESISTANCE_OHM.get();
    }

    public static double pantoHeightAboveRailM() {
        return PANTO_HEIGHT_ABOVE_RAIL_M.get();
    }

    public static double pantoShoeHalfWidthM() {
        return PANTO_SHOE_HALF_WIDTH_M.get();
    }

    public static double pantoVerticalReachM() {
        return PANTO_VERTICAL_REACH_M.get();
    }

    public static double nominalBusVoltageV() {
        return NOMINAL_BUS_VOLTAGE_V.get();
    }

    public static double minOperatingVoltageV() {
        return MIN_OPERATING_VOLTAGE_V.get();
    }

    public static double maxOperatingVoltageV() {
        return MAX_OPERATING_VOLTAGE_V.get();
    }

    public static double idleAuxResistanceOhm() {
        return IDLE_AUX_RESISTANCE_OHM.get();
    }

    public static double minLoadResistanceOhm() {
        return MIN_LOAD_RESISTANCE_OHM.get();
    }

    public static double motorEfficiency() {
        return MOTOR_EFFICIENCY.get();
    }

    public static double mechanicalPowerScale() {
        return MECHANICAL_POWER_SCALE.get();
    }

    public static double basePowerSpeedBps() {
        return BASE_POWER_SPEED_BPS.get();
    }

    public static double maxTractionPowerW() {
        return MAX_TRACTION_POWER_W.get();
    }

    public static double maxTractionAccelBps2() {
        return MAX_TRACTION_ACCEL_BPS2.get();
    }

    public static double cruiseSpeedKp() {
        return CRUISE_SPEED_KP.get();
    }

    public static double universalDragCoeff() {
        return UNIVERSAL_DRAG_COEFF.get();
    }

    public static double maxSpeedCapBps() {
        return MAX_SPEED_CAP_BPS.get();
    }

    public static double regenSourceResistanceOhm() {
        return REGEN_SOURCE_RESISTANCE_OHM.get();
    }

    public static double regenMaxCurrentA() {
        return REGEN_MAX_CURRENT_A.get();
    }

    public static String tapStrategyRaw() {
        String raw = TAP_STRATEGY.get();
        return raw == null ? "SPAN_CUT" : raw.trim().toUpperCase(Locale.ROOT);
    }
}
