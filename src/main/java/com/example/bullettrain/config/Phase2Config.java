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
    // Stage 2B: Multi-Consist Chunk Budget & Ungenerated Chunk Rate Limiter
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.DoubleValue STANDSTILL_LOOKAHEAD_BLOCKS = BUILDER
            .comment("Compressed Tier 2 forward lookahead (blocks) retained by a consist after continuous standstill (default 48.0 b = 3 chunks; Tier 1 car coverage stays 100% intact, Sticky Permit never revoked while moving or frozen).")
            .defineInRange("standstill_lookahead_blocks", 48.0, 24.0, 256.0);

    public static final ModConfigSpec.IntValue STANDSTILL_COMPRESS_DELAY_TICKS = BUILDER
            .comment("Consecutive standstill ticks before releasing excess Tier 2 chunks strictly beyond standstill_lookahead_blocks (default 20 ticks = 1.0 s).")
            .defineInRange("standstill_compress_delay_ticks", 20, 5, 400);

    public static final ModConfigSpec.IntValue MULTI_CONSIST_BUDGET_CAP = BUILDER
            .comment("Automatic global effective-loaded chunk budget cap when 3+ consists operate simultaneously (default 5600; matches config/bullet_train-phase2-perf-budget.json; overridden by /btdebug phase0a set_budget).")
            .defineInRange("multi_consist_budget_cap", 5600, 1024, 20000);

    public static final ModConfigSpec.IntValue MAX_NEW_GEN_REQUESTS_PER_TICK = BUILDER
            .comment("Maximum new ungenerated chunk ticket requests submitted per consist per tick (Spec v1.2 §4.5 C: default 2 chunks/tick).")
            .defineInRange("max_new_gen_requests_per_tick", 2, 1, 16);

    // -------------------------------------------------------------------------
    // Stage 2B: 3-Stage Blended Braking, Real CEE Regen & Regen Absorber
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_START_VOLTAGE_V = BUILDER
            .comment("Voltage threshold (V) at which bullet_train:regen_absorber begins absorbing excess regenerative energy (default 15,500 V; below this stays 100 kOhm standby so cooperative traction regen has priority).")
            .defineInRange("regen_absorber_start_voltage_v", 15500.0, 3000.0, 25000.0);

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_FULL_VOLTAGE_V = BUILDER
            .comment("Voltage threshold (V) at which bullet_train:regen_absorber reaches full absorption conductance (default 18,000 V).")
            .defineInRange("regen_absorber_full_voltage_v", 18000.0, 4000.0, 30000.0);

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_STANDBY_RESISTANCE_OHM = BUILDER
            .comment("High-impedance standby resistance (Ohms) of bullet_train:regen_absorber below start voltage (default 100,000 Ohm).")
            .defineInRange("regen_absorber_standby_resistance_ohm", 100000.0, 1000.0, 1.0e7);

    public static final ModConfigSpec.DoubleValue REGEN_ABSORBER_MIN_RESISTANCE_OHM = BUILDER
            .comment("Minimum full-on shunt resistance (Ohms) of bullet_train:regen_absorber at/above full voltage (default 40.0 Ohm -> up to 8.1 MW sink at 18 kV).")
            .defineInRange("regen_absorber_min_resistance_ohm", 40.0, 1.0, 5000.0);

    public static final ModConfigSpec.DoubleValue REGEN_FADE_START_VOLTAGE_V = BUILDER
            .comment("Wire voltage (V) above which onboard regenerative braking begins linear overvoltage fade-out (default 18,000 V).")
            .defineInRange("regen_fade_start_voltage_v", 18000.0, 4000.0, 25000.0);

    public static final ModConfigSpec.DoubleValue REGEN_FADE_CUTOFF_VOLTAGE_V = BUILDER
            .comment("Wire voltage (V) at which onboard regenerative braking reaches 0% and hands off completely to lower brakes within 1 tick (default 19,500 V; strictly < 20,000 V catenary limit).")
            .defineInRange("regen_fade_cutoff_voltage_v", 19500.0, 5000.0, 25000.0);

    public static final ModConfigSpec.DoubleValue REGEN_MAX_DECEL_BPS2 = BUILDER
            .comment("Maximum regenerative braking deceleration share (blocks/s^2; default 3.2 b/s^2).")
            .defineInRange("regen_max_decel_bps2", 3.2, 0.2, 10.0);

    public static final ModConfigSpec.DoubleValue REGEN_MIN_SPEED_BPS = BUILDER
            .comment("Minimum speed (blocks/s) below which regenerative braking blends smoothly to zero (default 4.0 b/s).")
            .defineInRange("regen_min_speed_bps", 4.0, 0.5, 20.0);

    public static final ModConfigSpec.DoubleValue EDDY_MIN_SPEED_BPS = BUILDER
            .comment("Minimum speed (blocks/s) for contactless eddy-current braking (Spec v1.2 §4.3: 30.0 b/s).")
            .defineInRange("eddy_min_speed_bps", 30.0, 5.0, 60.0);

    public static final ModConfigSpec.DoubleValue EDDY_MAX_DECEL_BPS2 = BUILDER
            .comment("Maximum eddy-current braking deceleration share (blocks/s^2; default 2.8 b/s^2).")
            .defineInRange("eddy_max_decel_bps2", 2.8, 0.2, 10.0);

    public static final ModConfigSpec.DoubleValue EDDY_OVERHEAT_TRIP_C = BUILDER
            .comment("Eddy-current brake thermal lockout trip temperature in Celsius (default 450.0 C).")
            .defineInRange("eddy_overheat_trip_c", 450.0, 100.0, 1200.0);

    public static final ModConfigSpec.DoubleValue EDDY_OVERHEAT_RECOVER_C = BUILDER
            .comment("Eddy-current brake cooldown recovery temperature in Celsius (default 280.0 C).")
            .defineInRange("eddy_overheat_recover_c", 280.0, 50.0, 1000.0);

    public static final ModConfigSpec.DoubleValue EDDY_HEAT_RATE_PER_BPS3 = BUILDER
            .comment("Eddy-current heating coefficient (C per (b/s^2 * b/s * s); default 0.045).")
            .defineInRange("eddy_heat_rate_per_bps3", 0.045, 0.001, 2.0);

    public static final ModConfigSpec.DoubleValue EDDY_COOL_RATE_PER_SEC = BUILDER
            .comment("Eddy-current convective cooling coefficient (1/s; default 0.06).")
            .defineInRange("eddy_cool_rate_per_sec", 0.06, 0.005, 1.0);

    public static final ModConfigSpec.DoubleValue AIR_OVERHEAT_START_C = BUILDER
            .comment("Service air-friction disc temperature (C) above which fade/wheel-slide penalty begins (default 350.0 C; NEVER affects Layer 4 b_min emergency/protection guarantee).")
            .defineInRange("air_overheat_start_c", 350.0, 100.0, 1000.0);

    public static final ModConfigSpec.DoubleValue AIR_MAX_TEMP_C = BUILDER
            .comment("Service air-friction disc saturation temperature (C) at minimum efficiency (default 650.0 C).")
            .defineInRange("air_max_temp_c", 650.0, 150.0, 1400.0);

    public static final ModConfigSpec.DoubleValue AIR_MIN_EFFICIENCY = BUILDER
            .comment("Minimum service air-friction efficiency multiplier when overheated (default 0.65; Layer 4 emergency brake remains >= b_min).")
            .defineInRange("air_min_efficiency", 0.65, 0.3, 1.0);

    public static final ModConfigSpec.DoubleValue AIR_HEAT_RATE_PER_BPS3 = BUILDER
            .comment("Service air-friction heating coefficient (C per (b/s^2 * b/s * s); default 0.025).")
            .defineInRange("air_heat_rate_per_bps3", 0.025, 0.001, 2.0);

    public static final ModConfigSpec.DoubleValue AIR_COOL_RATE_PER_SEC = BUILDER
            .comment("Service air-friction cooling coefficient (1/s; default 0.05).")
            .defineInRange("air_cool_rate_per_sec", 0.05, 0.005, 1.0);

    // -------------------------------------------------------------------------
    // Stage 2B: Davis Aerodynamics Cache & Tunnel Hood Parameters
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.BooleanValue AERO_ENABLED = BUILDER
            .comment("Enable Davis aerodynamic resistance caching and tunnel blockage / portal hood modeling.")
            .define("aero_enabled", true);

    public static final ModConfigSpec.DoubleValue AERO_DAVIS_A = BUILDER
            .comment("Davis rolling resistance term A (b/s^2; default 0.02).")
            .defineInRange("aero_davis_a", 0.02, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue AERO_DAVIS_B = BUILDER
            .comment("Davis velocity-proportional term B (1/s; matches Sable universal drag 0.09).")
            .defineInRange("aero_davis_b", 0.09, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue AERO_AIR_DENSITY_OPEN = BUILDER
            .comment("Reference open-air density rho_0 in kg/m^3 (default 1.225).")
            .defineInRange("aero_air_density_open", 1.225, 0.2, 5.0);

    public static final ModConfigSpec.DoubleValue AERO_BASE_DRAG_COEFF = BUILDER
            .comment("Base streamlined aerodynamic drag factor C_aero_base for a 6-car EMU (default 0.0085 -> ~0.28 b/s^2 extra drag at 80 b/s open air).")
            .defineInRange("aero_base_drag_coeff", 0.0085, 0.0, 0.5);

    public static final ModConfigSpec.DoubleValue AERO_TUNNEL_BLOCKAGE_GAIN = BUILDER
            .comment("Tunnel blockage amplification factor for effective air density rho_eff (default 1.45).")
            .defineInRange("aero_tunnel_blockage_gain", 1.45, 0.1, 10.0);

    public static final ModConfigSpec.DoubleValue AERO_HOOD_MITIGATION_MAX = BUILDER
            .comment("Maximum portal micro-pressure wave mitigation fraction achieved by a flared/slatted tunnel hood (default 0.60 = 60% reduction).")
            .defineInRange("aero_hood_mitigation_max", 0.60, 0.05, 0.90);

    // -------------------------------------------------------------------------
    // Stage 2B: VVVF Client Sound Default Profile
    // -------------------------------------------------------------------------

    public static final ModConfigSpec.ConfigValue<String> DEFAULT_SOUND_PROFILE = BUILDER
            .comment("Default VVVF client sound profile ID ('vvvf_sic_hsr' or 'vvvf_gto_tilting').")
            .define("default_sound_profile", "vvvf_sic_hsr");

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

    public static double standstillLookaheadBlocks() {
        return STANDSTILL_LOOKAHEAD_BLOCKS.get();
    }

    public static int standstillCompressDelayTicks() {
        return STANDSTILL_COMPRESS_DELAY_TICKS.get();
    }

    public static int multiConsistBudgetCap() {
        return MULTI_CONSIST_BUDGET_CAP.get();
    }

    public static int maxNewGenRequestsPerTick() {
        return MAX_NEW_GEN_REQUESTS_PER_TICK.get();
    }

    public static double regenAbsorberStartVoltageV() {
        return REGEN_ABSORBER_START_VOLTAGE_V.get();
    }

    public static double regenAbsorberFullVoltageV() {
        return REGEN_ABSORBER_FULL_VOLTAGE_V.get();
    }

    public static double regenAbsorberStandbyResistanceOhm() {
        return REGEN_ABSORBER_STANDBY_RESISTANCE_OHM.get();
    }

    public static double regenAbsorberMinResistanceOhm() {
        return REGEN_ABSORBER_MIN_RESISTANCE_OHM.get();
    }

    public static double regenFadeStartVoltageV() {
        return REGEN_FADE_START_VOLTAGE_V.get();
    }

    public static double regenFadeCutoffVoltageV() {
        return REGEN_FADE_CUTOFF_VOLTAGE_V.get();
    }

    public static double regenMaxDecelBps2() {
        return REGEN_MAX_DECEL_BPS2.get();
    }

    public static double regenMinSpeedBps() {
        return REGEN_MIN_SPEED_BPS.get();
    }

    public static double eddyMinSpeedBps() {
        return EDDY_MIN_SPEED_BPS.get();
    }

    public static double eddyMaxDecelBps2() {
        return EDDY_MAX_DECEL_BPS2.get();
    }

    public static double eddyOverheatTripC() {
        return EDDY_OVERHEAT_TRIP_C.get();
    }

    public static double eddyOverheatRecoverC() {
        return EDDY_OVERHEAT_RECOVER_C.get();
    }

    public static double eddyHeatRatePerBps3() {
        return EDDY_HEAT_RATE_PER_BPS3.get();
    }

    public static double eddyCoolRatePerSec() {
        return EDDY_COOL_RATE_PER_SEC.get();
    }

    public static double airOverheatStartC() {
        return AIR_OVERHEAT_START_C.get();
    }

    public static double airMaxTempC() {
        return AIR_MAX_TEMP_C.get();
    }

    public static double airMinEfficiency() {
        return AIR_MIN_EFFICIENCY.get();
    }

    public static double airHeatRatePerBps3() {
        return AIR_HEAT_RATE_PER_BPS3.get();
    }

    public static double airCoolRatePerSec() {
        return AIR_COOL_RATE_PER_SEC.get();
    }

    public static boolean aeroEnabled() {
        return AERO_ENABLED.get();
    }

    public static double aeroDavisA() {
        return AERO_DAVIS_A.get();
    }

    public static double aeroDavisB() {
        return AERO_DAVIS_B.get();
    }

    public static double aeroAirDensityOpen() {
        return AERO_AIR_DENSITY_OPEN.get();
    }

    public static double aeroBaseDragCoeff() {
        return AERO_BASE_DRAG_COEFF.get();
    }

    public static double aeroTunnelBlockageGain() {
        return AERO_TUNNEL_BLOCKAGE_GAIN.get();
    }

    public static double aeroHoodMitigationMax() {
        return AERO_HOOD_MITIGATION_MAX.get();
    }

    public static String defaultSoundProfile() {
        return DEFAULT_SOUND_PROFILE.get();
    }
}
