package com.example.bullettrain.config;

import java.util.ArrayList;
import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Phase 1 Stage 1A parameters persisted at {@code config/bullet_train-phase1.toml}.
 *
 * <p>Calibrates 6-car EMU real-scale traction power (~600 kW cruise / ~1.0 MW accel peak at 12 kV,
 * clamped at 1.10 MW below the 1.23 MW oil-immersed transformer thermal budget and 199.8 A copper
 * catenary break limit), HV bus coupler resistance (0.02 Ohm), 2-pantograph indices (Cars 2 &amp; 5),
 * and SplineChunkPreloader multi-car chunk compression.
 */
public final class Phase1Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Phase 1 (6-Car EMU, HV Bus, Chunk Compression) Parameters",
                "Initial Stage 1A calibration approved for 75.0 b/s, 2 Sable substeps (dt=0.025 s), +2 tick collider estimate."
        ).push("phase1");
    }

    public static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Enable Phase 1 multi-car consist management, HV bus couplers, and 2-pantograph BBM.")
            .define("enabled", true);

    public static final ModConfigSpec.DoubleValue MECHANICAL_POWER_SCALE = BUILDER
            .comment("Real-scale power calibration factor for multi-car EMUs (default 5.5 calibrated in Stage 2A: ~832 kW cruise at 80.0 b/s for 6-car 236 t EMU, safely below 1.10 MW / 1.23 MW oil-transformer limit).")
            .defineInRange("mechanical_power_scale", 5.5, 0.01, 1000.0);

    public static final ModConfigSpec.DoubleValue MAX_TRACTION_POWER_W = BUILDER
            .comment("Maximum total electrical traction power drawn by a consist in Watts (default 1.10 MW; safety margin below 1.23 MW oil-immersed transformer dissipation).")
            .defineInRange("max_traction_power_w", 1_100_000.0, 10_000.0, 50_000_000.0);

    public static final ModConfigSpec.DoubleValue MAX_UNIT_POWER_W = BUILDER
            .comment("Maximum electrical traction power per independent 3-car power unit in Watts (default 550 kW).")
            .defineInRange("max_unit_power_w", 550_000.0, 10_000.0, 25_000_000.0);

    public static final ModConfigSpec.DoubleValue HV_BUS_COUPLER_RESISTANCE_OHM = BUILDER
            .comment("Virtual electrical resistance (Ohms) of a closed inter-car HV bus coupler (Spec v1.2 §4.1: 0.02 Ohm).")
            .defineInRange("hv_bus_coupler_resistance_ohm", 0.02, 0.001, 10.0);

    public static final ModConfigSpec.DoubleValue STANDARD_TRACK_GROUND_RESISTANCE_OHM = BUILDER
            .comment("Per-car grounding bogey return resistance on standard Create tracks in Ohms (Spec v1.2 §4.1: 0.85 Ohm).")
            .defineInRange("standard_track_ground_resistance_ohm", 0.85, 0.01, 100.0);

    public static final ModConfigSpec.DoubleValue SLAB_TRACK_GROUND_RESISTANCE_OHM = BUILDER
            .comment("Per-car grounding bogey return resistance on High-Speed Slab Tracks in Ohms (Spec v1.2 §4.1: 0.05 Ohm).")
            .defineInRange("slab_track_ground_resistance_ohm", 0.05, 0.005, 100.0);

    public static final ModConfigSpec.ConfigValue<String> PANTOGRAPH_CAR_NUMBERS = BUILDER
            .comment("Comma-separated 1-based car numbers equipped with pantographs in a 6-car EMU (default '2,5' = Car 2 and Car 5).")
            .define("pantograph_car_numbers", "2,5");

    public static final ModConfigSpec.IntValue BUS_TIE_COUPLER_AFTER_CAR = BUILDER
            .comment("1-based car number after which the automatic inter-unit HV bus tie breaker sits (default 3 = between Car 3 and Car 4).")
            .defineInRange("bus_tie_coupler_after_car", 3, 1, 32);

    public static final ModConfigSpec.DoubleValue BUS_OVERCURRENT_TRIP_A = BUILDER
            .comment("Soft electrical current clamp / protection threshold per pantograph in Amps (below 199.8 A CEE copper catenary break limit).")
            .defineInRange("bus_overcurrent_trip_a", 185.0, 10.0, 500.0);

    public static final ModConfigSpec.DoubleValue BUS_OVERVOLTAGE_TRIP_V = BUILDER
            .comment("Maximum bus voltage threshold in Volts before traction/regen protection intervenes.")
            .defineInRange("bus_overvoltage_trip_v", 20_000.0, 1000.0, 100_000.0);

    // Chunk preloader multi-car compression (Phase 1 Probe Report §1.5)
    public static final ModConfigSpec.BooleanValue CHUNK_OPTIMIZATION_ENABLED = BUILDER
            .comment("Enable Stage 1A 3-point chunk compression (Tier 1 margin=0, speed-scaled lookahead, 20t/48b trailing release). Preserves Sticky Permit and post-stop Tier 1.")
            .define("chunk_optimization_enabled", true);

    public static final ModConfigSpec.IntValue OPTIMIZED_TIER1_MARGIN_CHUNKS = BUILDER
            .comment("Tier 1 chunk safety margin around occupied carriage AABBs when chunk optimization is enabled (default 0; level-31 naturally propagates BLOCK_TICKING +/-1 chunk).")
            .defineInRange("optimized_tier1_margin_chunks", 0, 0, 4);

    public static final ModConfigSpec.DoubleValue DYNAMIC_LOOKAHEAD_BUFFER_BLOCKS = BUILDER
            .comment("Extra forward lookahead buffer (blocks) added above worst-case stopping distance d_stop(v) (default 96.0 b).")
            .defineInRange("dynamic_lookahead_buffer_blocks", 96.0, 32.0, 512.0);

    public static final ModConfigSpec.DoubleValue DYNAMIC_LOOKAHEAD_MIN_BLOCKS = BUILDER
            .comment("Minimum forward lookahead distance (blocks) at standstill / low speed (default 128.0 b).")
            .defineInRange("dynamic_lookahead_min_blocks", 128.0, 48.0, 640.0);

    public static final ModConfigSpec.DoubleValue DYNAMIC_LOOKAHEAD_MAX_BLOCKS = BUILDER
            .comment("Maximum forward lookahead distance (blocks) at cruise speed (default 608.0 b = 38 chunks; maintains > 42 b margin above 80 b/s stopping distance while trimming multi-consist chunk footprint).")
            .defineInRange("dynamic_lookahead_max_blocks", 608.0, 128.0, 2048.0);

    public static final ModConfigSpec.IntValue TRAILING_RELEASE_MIN_TICKS = BUILDER
            .comment("Minimum grace ticks before releasing a cleared trailing Tier 2 chunk while moving (default 10 ticks = 0.5 s).")
            .defineInRange("trailing_release_min_ticks", 10, 1, 600);

    public static final ModConfigSpec.DoubleValue TRAILING_RELEASE_MIN_DISTANCE_BLOCKS = BUILDER
            .comment("Minimum horizontal clearance behind the consist (blocks) before releasing a trailing Tier 2 chunk while moving (default 32.0 b = 2 chunks).")
            .defineInRange("trailing_release_min_distance_blocks", 32.0, 16.0, 256.0);

    // -------------------------------------------------------------------------
    // Stage 1B: Continuous cant, roll-rate limit, turnouts, tilting bogeys & hunting
    // -------------------------------------------------------------------------
    public static final ModConfigSpec.DoubleValue CANT_MAX_RAD = BUILDER
            .comment("Maximum allowable track cant angle in radians (default 0.20944 rad = 12.0 deg).")
            .defineInRange("cant_max_rad", Math.toRadians(12.0), 0.02, 0.35);

    public static final ModConfigSpec.DoubleValue CANT_DEFAULT_TRANSITION_LENGTH = BUILDER
            .comment("Default cant transition (easing) length L_t in blocks (default 24.0 b).")
            .defineInRange("cant_default_transition_length", 24.0, 2.0, 128.0);

    public static final ModConfigSpec.DoubleValue CANT_MAX_ROLL_RATE_RAD_PER_SEC = BUILDER
            .comment("Maximum allowed roll rate theta_dot_max (rad/s) for v * |dtheta/ds| <= theta_dot_max (default 0.50 rad/s).")
            .defineInRange("cant_max_roll_rate_rad_per_sec", 0.50, 0.05, 5.0);

    public static final ModConfigSpec.DoubleValue CURVE_RADIUS_SCALE = BUILDER
            .comment("Effective railway radius scale factor converting Minecraft curve radii (blocks) to railway lateral dynamics (default 10.0: R=150b behaves like 1500m).")
            .defineInRange("curve_radius_scale", 10.0, 1.0, 50.0);

    public static final ModConfigSpec.DoubleValue CANT_DESIGN_SPEED_BPS = BUILDER
            .comment("Default design speed (b/s) used by CantConfigScreen 'Auto' equilibrium cant calculation (default 75.0 b/s).")
            .defineInRange("cant_design_speed_bps", 75.0, 10.0, 120.0);

    public static final ModConfigSpec.DoubleValue STANDARD_UNCOMPENSATED_LAT_ACCEL_LIMIT = BUILDER
            .comment("Uncompensated lateral acceleration derailment threshold (m/s^2) on standard tracks without cant/tilt (default 2.0 m/s^2).")
            .defineInRange("standard_uncompensated_lat_accel_limit", 2.0, 0.5, 10.0);

    public static final ModConfigSpec.DoubleValue HIGH_SPEED_UNCOMPENSATED_LAT_ACCEL_LIMIT = BUILDER
            .comment("Uncompensated lateral acceleration derailment threshold (m/s^2) on High-Speed Slab Tracks (default 2.2 m/s^2).")
            .defineInRange("high_speed_uncompensated_lat_accel_limit", 2.2, 0.5, 12.0);

    public static final ModConfigSpec.DoubleValue TURNOUT_SPEED_LIMIT_BPS = BUILDER
            .comment("Mandatory maximum speed (b/s) when traversing a turnout (3+ edge junction) or intersection (default 22.0 b/s ~ 80 km/h).")
            .defineInRange("turnout_speed_limit_bps", 22.0, 5.0, 60.0);

    public static final ModConfigSpec.DoubleValue PASSIVE_TILT_MAX_RAD = BUILDER
            .comment("Maximum roll angle (rad) of Passive Tilting Bogey (default 8.0 deg = 0.1396 rad).")
            .defineInRange("passive_tilt_max_rad", Math.toRadians(8.0), 0.02, 0.25);

    public static final ModConfigSpec.DoubleValue PASSIVE_TILT_COMFORT_FACTOR = BUILDER
            .comment("Passive Tilting Bogey ride comfort compensation factor comfortTiltFactor (separated from derailTiltFactor; default 0.85).")
            .defineInRange("passive_tilt_comfort_factor", 0.85, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue PASSIVE_TILT_DERAIL_FACTOR = BUILDER
            .comment("Passive Tilting Bogey derailment limit relaxation factor derailTiltFactor (default 0.65).")
            .defineInRange("passive_tilt_derail_factor", 0.65, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue PASSIVE_TILT_TIME_CONSTANT_S = BUILDER
            .comment("Passive Tilting Bogey first-order lag time constant in seconds (default 0.35 s).")
            .defineInRange("passive_tilt_time_constant_s", 0.35, 0.05, 5.0);

    public static final ModConfigSpec.DoubleValue ACTIVE_TILT_MAX_RAD = BUILDER
            .comment("Maximum roll angle (rad) of Active Lookahead Tilting Bogey (default 10.0 deg = 0.1745 rad).")
            .defineInRange("active_tilt_max_rad", Math.toRadians(10.0), 0.02, 0.30);

    public static final ModConfigSpec.DoubleValue ACTIVE_TILT_COMFORT_FACTOR = BUILDER
            .comment("Active Tilting Bogey ride comfort compensation factor comfortTiltFactor (default 0.95).")
            .defineInRange("active_tilt_comfort_factor", 0.95, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue ACTIVE_TILT_DERAIL_FACTOR = BUILDER
            .comment("Active Tilting Bogey derailment limit relaxation factor derailTiltFactor (default 0.90).")
            .defineInRange("active_tilt_derail_factor", 0.90, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue ACTIVE_TILT_LOOKAHEAD_SECONDS = BUILDER
            .comment("TrackGraph forward lookahead lead time (seconds) for Active Tilting Bogey pre-tilt (default 0.80 s).")
            .defineInRange("active_tilt_lookahead_seconds", 0.80, 0.1, 3.0);

    public static final ModConfigSpec.DoubleValue ACTIVE_TILT_TIME_CONSTANT_S = BUILDER
            .comment("Active Tilting Bogey actuator response time constant in seconds (default 0.15 s).")
            .defineInRange("active_tilt_time_constant_s", 0.15, 0.02, 2.0);

    public static final ModConfigSpec.DoubleValue TILTING_HUNTING_THRESHOLD_BPS = BUILDER
            .comment("Speed threshold (b/s) above which tilting bogeys suffer hunting oscillation & derailment risk (Spec v1.2 §4.3: 56.0 b/s ~ 200 km/h).")
            .defineInRange("tilting_hunting_threshold_bps", 56.0, 20.0, 90.0);

    public static final ModConfigSpec.DoubleValue TILTING_HUNTING_HARD_CAP_BPS = BUILDER
            .comment("Maximum capped speed (b/s) enforced when tilting bogey hunting protection activates (default 56.5 b/s).")
            .defineInRange("tilting_hunting_hard_cap_bps", 56.5, 20.0, 95.0);

    public static final ModConfigSpec.DoubleValue HIGH_SPEED_BOGEY_HUNTING_THRESHOLD_BPS = BUILDER
            .comment("Hunting stability threshold (b/s) for rigid High-Speed Bogeys (default 100.0 b/s ~ 360 km/h).")
            .defineInRange("high_speed_bogey_hunting_threshold_bps", 100.0, 60.0, 150.0);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    // Optional runtime overrides for live verification experiments (reset on server stop)
    private static volatile Double runtimePowerScaleOverride;
    private static volatile Boolean runtimeChunkOptOverride;

    private Phase1Config() {
    }

    public static void setRuntimePowerScaleOverride(Double scale) {
        runtimePowerScaleOverride = scale;
    }

    public static void setRuntimeChunkOptOverride(Boolean enabled) {
        runtimeChunkOptOverride = enabled;
    }

    public static void clearRuntimeOverrides() {
        runtimePowerScaleOverride = null;
        runtimeChunkOptOverride = null;
    }

    public static boolean enabled() {
        return ENABLED.get();
    }

    public static double mechanicalPowerScale() {
        Double ov = runtimePowerScaleOverride;
        return ov != null ? ov : MECHANICAL_POWER_SCALE.get();
    }

    public static double maxTractionPowerW() {
        return MAX_TRACTION_POWER_W.get();
    }

    public static double maxUnitPowerW() {
        return MAX_UNIT_POWER_W.get();
    }

    public static double hvBusCouplerResistanceOhm() {
        return HV_BUS_COUPLER_RESISTANCE_OHM.get();
    }

    public static double standardTrackGroundResistanceOhm() {
        return STANDARD_TRACK_GROUND_RESISTANCE_OHM.get();
    }

    public static double slabTrackGroundResistanceOhm() {
        return SLAB_TRACK_GROUND_RESISTANCE_OHM.get();
    }

    public static int busTieCouplerAfterCar() {
        return BUS_TIE_COUPLER_AFTER_CAR.get();
    }

    public static double busOvercurrentTripA() {
        return BUS_OVERCURRENT_TRIP_A.get();
    }

    public static double busOvervoltageTripV() {
        return BUS_OVERVOLTAGE_TRIP_V.get();
    }

    public static boolean chunkOptimizationEnabled() {
        Boolean ov = runtimeChunkOptOverride;
        return ov != null ? ov : CHUNK_OPTIMIZATION_ENABLED.get();
    }

    public static int optimizedTier1MarginChunks() {
        return OPTIMIZED_TIER1_MARGIN_CHUNKS.get();
    }

    public static double dynamicLookaheadBufferBlocks() {
        return DYNAMIC_LOOKAHEAD_BUFFER_BLOCKS.get();
    }

    public static double dynamicLookaheadMinBlocks() {
        return DYNAMIC_LOOKAHEAD_MIN_BLOCKS.get();
    }

    public static double dynamicLookaheadMaxBlocks() {
        return DYNAMIC_LOOKAHEAD_MAX_BLOCKS.get();
    }

    public static int trailingReleaseMinTicks() {
        return TRAILING_RELEASE_MIN_TICKS.get();
    }

    public static double trailingReleaseMinDistanceBlocks() {
        return TRAILING_RELEASE_MIN_DISTANCE_BLOCKS.get();
    }

    public static double cantMaxRad() {
        return CANT_MAX_RAD.get();
    }

    public static double cantDefaultTransitionLength() {
        return CANT_DEFAULT_TRANSITION_LENGTH.get();
    }

    public static double cantMaxRollRateRadPerSec() {
        return CANT_MAX_ROLL_RATE_RAD_PER_SEC.get();
    }

    public static double curveRadiusScale() {
        return CURVE_RADIUS_SCALE.get();
    }

    public static double cantDesignSpeedBps() {
        return CANT_DESIGN_SPEED_BPS.get();
    }

    public static double standardUncompensatedLatAccelLimit() {
        return STANDARD_UNCOMPENSATED_LAT_ACCEL_LIMIT.get();
    }

    public static double highSpeedUncompensatedLatAccelLimit() {
        return HIGH_SPEED_UNCOMPENSATED_LAT_ACCEL_LIMIT.get();
    }

    public static double turnoutSpeedLimitBps() {
        return TURNOUT_SPEED_LIMIT_BPS.get();
    }

    public static double passiveTiltMaxRad() {
        return PASSIVE_TILT_MAX_RAD.get();
    }

    public static double passiveTiltComfortFactor() {
        return PASSIVE_TILT_COMFORT_FACTOR.get();
    }

    public static double passiveTiltDerailFactor() {
        return PASSIVE_TILT_DERAIL_FACTOR.get();
    }

    public static double passiveTiltTimeConstantS() {
        return PASSIVE_TILT_TIME_CONSTANT_S.get();
    }

    public static double activeTiltMaxRad() {
        return ACTIVE_TILT_MAX_RAD.get();
    }

    public static double activeTiltComfortFactor() {
        return ACTIVE_TILT_COMFORT_FACTOR.get();
    }

    public static double activeTiltDerailFactor() {
        return ACTIVE_TILT_DERAIL_FACTOR.get();
    }

    public static double activeTiltLookaheadSeconds() {
        return ACTIVE_TILT_LOOKAHEAD_SECONDS.get();
    }

    public static double activeTiltTimeConstantS() {
        return ACTIVE_TILT_TIME_CONSTANT_S.get();
    }

    public static double tiltingHuntingThresholdBps() {
        return TILTING_HUNTING_THRESHOLD_BPS.get();
    }

    public static double tiltingHuntingHardCapBps() {
        return TILTING_HUNTING_HARD_CAP_BPS.get();
    }

    public static double highSpeedBogeyHuntingThresholdBps() {
        return HIGH_SPEED_BOGEY_HUNTING_THRESHOLD_BPS.get();
    }

    /**
     * Resolves 0-based canonical car indices equipped with pantographs for a consist of {@code carCount} cars.
     *
     * <p>For 6-car EMUs with default config {@code "2,5"}, returns {@code [1, 4]} (Car 2 and Car 5).
     * Gracefully adapts to shorter consists: 1 car -&gt; {@code [0]}, 2-4 cars -&gt; {@code [0, carCount - 1]}.
     */
    public static List<Integer> resolvePantographCarIndices(int carCount) {
        if (carCount <= 0) {
            return List.of();
        }
        if (carCount == 1) {
            return List.of(0);
        }
        List<Integer> configured = new ArrayList<>();
        String raw = PANTOGRAPH_CAR_NUMBERS.get();
        if (raw != null && !raw.isBlank()) {
            for (String token : raw.split(",")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    int zeroBased = Integer.parseInt(trimmed) - 1;
                    if (zeroBased >= 0 && zeroBased < carCount && !configured.contains(zeroBased)) {
                        configured.add(zeroBased);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (!configured.isEmpty()) {
            return configured;
        }
        // Fallback for 2-4 car test consists when default "2,5" exceeds carCount
        List<Integer> fallback = new ArrayList<>();
        fallback.add(0);
        if (carCount >= 2) {
            fallback.add(carCount - 1);
        }
        return fallback;
    }

    /**
     * Returns the 0-based coupler index (between car {@code k} and {@code k+1}) acting as the automatic
     * inter-unit bus tie breaker, or {@code -1} if the consist has fewer than 2 cars.
     */
    public static int resolveBusTieCouplerIndex(int carCount) {
        if (carCount < 2) {
            return -1;
        }
        int configured = busTieCouplerAfterCar() - 1;
        if (configured >= 0 && configured < carCount - 1) {
            return configured;
        }
        return (carCount / 2) - 1;
    }
}
