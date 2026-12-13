package com.example.bullettrain.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Phase 2 Stage 2A / 2B parameters persisted at {@code config/bullet_train-phase2.toml}.
 *
 * <p>Stage 2A defaults follow the approved Step 0 calibration:
 * <ul>
 *   <li>{@code sub_level_substeps_per_tick = 3} ({@code dt = 0.05/3 s}, Loconautics slide ceiling {@code 120.0 b/s})</li>
 *   <li>Operational ATC / envelope ceiling {@code 80.0 b/s} (with {@code Phase0bConfig.max_speed_cap_bps = 90.0 b/s})</li>
 *   <li>{@code TrainComputer} 3-axis requirements: {@code 4.0 SU/RPM}, ATC {@code >= 32 RPM}, ATO {@code >= 128 RPM},
 *       backup {@code create:flywheel = 12.0 s} / {@code compact_ups|accumulator = 10.0 s}, EB latch stable recovery {@code 40 ticks}</li>
 *   <li>Stage 2B {@code bullet_train:regen_absorber} thresholds reserved ({@code 15.5 kV / 18.0 kV})</li>
 * </ul>
 */
public final class Phase2Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Phase 2 (ATC/ATO, TrainComputer, Transponders, Blended Regen, Aero, VVVF) Parameters"
        ).push("phase2");
    }

    public static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Enable Phase 2 Stage 2A TrainComputer, Digital ATC, ATO, and Transponder subsystems.")
            .define("enabled", true);

    public static final ModConfigSpec.DoubleValue OPERATIONAL_MAX_SPEED_BPS = BUILDER
            .comment("Operational high-speed line speed limit enforced by Digital ATC and Server Protection (blocks/s).")
            .defineInRange("operational_max_speed_bps", 80.0, 10.0, 120.0);

    // -------------------------------------------------------------------------
    // TrainComputer 3-axis parameters (Spec v1.2 §3.3, §4.4 & Phase 1 1B-T4)
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.DoubleValue COMPUTER_STRESS_IMPACT_PER_RPM = BUILDER
            .comment("Create rotational stress impact per RPM for bullet_train:train_computer (SU/RPM; default 4.0 -> 128 SU @ 32 RPM, 512 SU @ 128 RPM).")
            .defineInRange("computer_stress_impact_per_rpm", 4.0, 0.25, 64.0);

    public static final ModConfigSpec.DoubleValue COMPUTER_MIN_RPM_ATC = BUILDER
            .comment("Minimum RPM required on TrainComputer for Digital ATC operation.")
            .defineInRange("computer_min_rpm_atc", 32.0, 1.0, 256.0);

    public static final ModConfigSpec.DoubleValue COMPUTER_MIN_RPM_ATO = BUILDER
            .comment("Minimum RPM required on TrainComputer for ATO and Active Tilting control.")
            .defineInRange("computer_min_rpm_ato", 128.0, 16.0, 256.0);

    public static final ModConfigSpec.DoubleValue BACKUP_FLYWHEEL_SECONDS = BUILDER
            .comment("Power-loss backup duration (seconds) when System A (create:flywheel on the same KineticNetwork) is present.")
            .defineInRange("backup_flywheel_seconds", 12.0, 1.0, 60.0);

    public static final ModConfigSpec.DoubleValue BACKUP_UPS_SECONDS = BUILDER
            .comment("Power-loss backup duration (seconds) when System B (adjacent bullet_train:compact_ups or charged CEE accumulator) is present.")
            .defineInRange("backup_ups_seconds", 10.0, 1.0, 60.0);

    public static final ModConfigSpec.IntValue EB_LATCH_STABLE_RECOVERY_TICKS = BUILDER
            .comment("Consecutive healthy ticks required before a driver reset can release a latched server-side Emergency Brake (default 40 ticks = 2.0 s).")
            .defineInRange("eb_latch_stable_recovery_ticks", 40, 5, 400);

    // -------------------------------------------------------------------------
    // Digital ATC & ATO parameters (Stage 2A §3.1)
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.DoubleValue ATC_SERVICE_DECEL_BPS2 = BUILDER
            .comment("Reference service deceleration used to compute Digital ATC braking patterns (blocks/s^2).")
            .defineInRange("atc_service_decel_bps2", 3.5, 0.5, 10.0);

    public static final ModConfigSpec.DoubleValue ATC_BLOCK_SAFETY_MARGIN_B = BUILDER
            .comment("Minimum standoff distance (blocks) behind a leading consist's tail enforced by Digital ATC.")
            .defineInRange("atc_block_safety_margin_b", 20.0, 4.0, 200.0);

    public static final ModConfigSpec.DoubleValue ATC_LOOKAHEAD_DISTANCE_B = BUILDER
            .comment("Maximum forward TrackGraph scan distance (blocks) for Digital ATC curves, turnouts, transponders, blocks, and stations.")
            .defineInRange("atc_lookahead_distance_b", 1400.0, 200.0, 4000.0);

    public static final ModConfigSpec.DoubleValue ATO_COMFORT_DECEL_BPS2 = BUILDER
            .comment("Target comfortable deceleration curve for ATO station approach (blocks/s^2; spec 2.5-3.5).")
            .defineInRange("ato_comfort_decel_bps2", 3.0, 1.0, 6.0);

    public static final ModConfigSpec.DoubleValue ATO_FINAL_APPROACH_DISTANCE_B = BUILDER
            .comment("Remaining distance (blocks) at which ATO enters final-20m precision PID position control.")
            .defineInRange("ato_final_approach_distance_b", 20.0, 5.0, 60.0);

    public static final ModConfigSpec.DoubleValue ATO_STOP_TOLERANCE_B = BUILDER
            .comment("Target ATO station stopping accuracy gate (+/- blocks; spec 0.20).")
            .defineInRange("ato_stop_tolerance_b", 0.20, 0.05, 2.0);

    public static final ModConfigSpec.DoubleValue ATO_FINAL_CLAMP_SPEED_BPS = BUILDER
            .comment("Relaxed low-speed clamp threshold (blocks/s, strictly < 0.15) active ONLY during ATO final-20m positioning. Protective/EB/lockout braking always keeps strict Phase 1A clamp.")
            .defineInRange("ato_final_clamp_speed_bps", 0.12, 0.02, 0.145);

    // -------------------------------------------------------------------------
    // Stage 2B Reserved: Dedicated Regen Absorber thresholds (Step 0 Approved)
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_START_VOLTAGE_V = BUILDER
            .comment("Voltage threshold (V) at which bullet_train:regen_absorber begins absorbing excess regenerative energy (default 15,500 V).")
            .defineInRange("regen_absorber_start_voltage_v", 15500.0, 3000.0, 25000.0);

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_FULL_VOLTAGE_V = BUILDER
            .comment("Voltage threshold (V) at which bullet_train:regen_absorber reaches full absorption conductance (default 18,000 V).")
            .defineInRange("regen_absorber_full_voltage_v", 18000.0, 4000.0, 30000.0);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private Phase2Config() {
    }

    public static boolean enabled() {
        return ENABLED.get();
    }

    public static double operationalMaxSpeedBps() {
        return OPERATIONAL_MAX_SPEED_BPS.get();
    }

    public static double computerStressImpactPerRpm() {
        return COMPUTER_STRESS_IMPACT_PER_RPM.get();
    }

    public static double computerMinRpmAtc() {
        return COMPUTER_MIN_RPM_ATC.get();
    }

    public static double computerMinRpmAto() {
        return COMPUTER_MIN_RPM_ATO.get();
    }

    public static double backupFlywheelSeconds() {
        return BACKUP_FLYWHEEL_SECONDS.get();
    }

    public static int backupFlywheelTicks() {
        return Math.max(1, (int) Math.round(BACKUP_FLYWHEEL_SECONDS.get() * 20.0));
    }

    public static double backupUpsSeconds() {
        return BACKUP_UPS_SECONDS.get();
    }

    public static int backupUpsTicks() {
        return Math.max(1, (int) Math.round(BACKUP_UPS_SECONDS.get() * 20.0));
    }

    public static int ebLatchStableRecoveryTicks() {
        return EB_LATCH_STABLE_RECOVERY_TICKS.get();
    }

    public static double atcServiceDecelBps2() {
        return ATC_SERVICE_DECEL_BPS2.get();
    }

    public static double atcBlockSafetyMarginB() {
        return ATC_BLOCK_SAFETY_MARGIN_B.get();
    }

    public static double atcLookaheadDistanceB() {
        return ATC_LOOKAHEAD_DISTANCE_B.get();
    }

    public static double atoComfortDecelBps2() {
        return ATO_COMFORT_DECEL_BPS2.get();
    }

    public static double atoFinalApproachDistanceB() {
        return ATO_FINAL_APPROACH_DISTANCE_B.get();
    }

    public static double atoStopToleranceB() {
        return ATO_STOP_TOLERANCE_B.get();
    }

    public static double atoFinalClampSpeedBps() {
        return ATO_FINAL_CLAMP_SPEED_BPS.get();
    }

    public static double regenAbsorberStartVoltageV() {
        return REGEN_ABSORBER_START_VOLTAGE_V.get();
    }

    public static double regenAbsorberFullVoltageV() {
        return REGEN_ABSORBER_FULL_VOLTAGE_V.get();
    }
}
