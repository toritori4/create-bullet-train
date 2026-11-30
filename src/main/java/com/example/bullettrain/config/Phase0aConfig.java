package com.example.bullettrain.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Fixed Phase 0A parameters persisted at {@code config/bullet_train-phase0a.toml}.
 *
 * <p>Per Phase 0A protocol (spec v1.2 &amp; antigravity_phase_0a.md §3.1), these values
 * must be locked prior to running 0A-T1..0A-T5 and kept constant throughout verification.
 */
public final class Phase0aConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Phase 0A Verification Parameters",
                "Lock these values before starting Dedicated Server tests (0A-T1..0A-T5)."
        ).push("phase0a");
    }

    public static final ModConfigSpec.DoubleValue B_MIN = BUILDER
            .comment("Guaranteed minimum protective/emergency braking deceleration (blocks/s^2). "
                    + "Constant game-guaranteed value unaffected by wheel slip or brake overheat.")
            .defineInRange("b_min", 6.0, 0.5, 50.0);

    public static final ModConfigSpec.DoubleValue TAU = BUILDER
            .comment("Worst-case observation-to-brake activation delay tau (seconds). "
                    + "Default 0.15 s = 3 game ticks.")
            .defineInRange("tau", 0.15, 0.05, 2.0);

    public static final ModConfigSpec.DoubleValue RESIDUAL_ACCEL_DURING_DELAY = BUILDER
            .comment("Conservative upper bound on residual acceleration during delay tau (blocks/s^2) "
                    + "when evaluating whether permitting traction on the current tick remains safe.")
            .defineInRange("residual_accel_during_delay", 6.0, 0.0, 30.0);

    public static final ModConfigSpec.DoubleValue MARGIN_M = BUILDER
            .comment("Safety stopping margin distance before permit end boundary (blocks).")
            .defineInRange("margin_m", 16.0, 1.0, 128.0);

    public static final ModConfigSpec.DoubleValue TARGET_TEST_SPEED_BPS = BUILDER
            .comment("Reference initial cruise speed for Phase 0A tests (blocks/s). "
                    + "Requires loconautics-server.toml bearingAxleMaxSpeed >= 100.0.")
            .defineInRange("target_test_speed_bps", 75.0, 1.0, 200.0);

    public static final ModConfigSpec.IntValue COLLIDER_READY_DELAY_TICKS = BUILDER
            .comment("Experimental estimate of ticks after ChunkStatus.FULL + inBlockTickingRange "
                    + "before Sable/Rapier3D chunk collider is considered ready (no direct query API in Sable 2.0.6).")
            .defineInRange("collider_ready_delay_ticks", 2, 0, 40);

    public static final ModConfigSpec.IntValue REACCEL_HYSTERESIS_TICKS = BUILDER
            .comment("Asymmetric hysteresis: consecutive ticks with positive envelope margin and valid forward permit "
                    + "required before re-enabling traction after protective braking.")
            .defineInRange("reaccel_hysteresis_ticks", 20, 1, 200);

    public static final ModConfigSpec.DoubleValue STOP_SPEED_THRESHOLD_BPS = BUILDER
            .comment("Tangential speed threshold (blocks/s) at or below which the train is treated as stopped.")
            .defineInRange("stop_speed_threshold_bps", 0.05, 0.001, 1.0);

    public static final ModConfigSpec.IntValue DEFAULT_GLOBAL_BUDGET_CAP = BUILDER
            .comment("Default global cap on propagated effective loaded chunks across all HSR tickets. "
                    + "Accounts for Minecraft region ticket level propagation up to ChunkLevel.MAX_LEVEL.")
            .defineInRange("default_global_budget_cap", 4096, 9, 100000);

    public static final ModConfigSpec.IntValue TIER1_SAFETY_MARGIN_CHUNKS = BUILDER
            .comment("Safety margin in chunks around the carriage bounding box for Tier 1 (ENTITY_TICKING) tickets.")
            .defineInRange("tier1_safety_margin_chunks", 1, 0, 4);

    public static final ModConfigSpec.DoubleValue MAX_FORWARD_LOOKAHEAD_BLOCKS = BUILDER
            .comment("Maximum forward track lookahead distance for Tier 2 permit preloading (blocks). "
                    + "Must exceed stopping distance at target_test_speed_bps (~508 b at 75 b/s, b_min=6.0).")
            .defineInRange("max_forward_lookahead_blocks", 640.0, 64.0, 2048.0);

    public static final ModConfigSpec.IntValue PERMIT_TRAILING_RELEASE_DELAY_TICKS = BUILDER
            .comment("Grace ticks after carriage tail clears a Sticky Permit chunk before releasing its Tier 2 ticket.")
            .defineInRange("permit_trailing_release_delay_ticks", 60, 0, 600);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private Phase0aConfig() {
    }

    public static double bMin() {
        return B_MIN.get();
    }

    public static double tau() {
        return TAU.get();
    }

    public static double residualAccelDuringDelay() {
        return RESIDUAL_ACCEL_DURING_DELAY.get();
    }

    public static double marginM() {
        return MARGIN_M.get();
    }

    public static double targetTestSpeedBps() {
        return TARGET_TEST_SPEED_BPS.get();
    }

    public static int colliderReadyDelayTicks() {
        return COLLIDER_READY_DELAY_TICKS.get();
    }

    public static int reaccelHysteresisTicks() {
        return REACCEL_HYSTERESIS_TICKS.get();
    }

    public static double stopSpeedThresholdBps() {
        return STOP_SPEED_THRESHOLD_BPS.get();
    }

    public static int defaultGlobalBudgetCap() {
        return DEFAULT_GLOBAL_BUDGET_CAP.get();
    }

    public static int tier1SafetyMarginChunks() {
        return TIER1_SAFETY_MARGIN_CHUNKS.get();
    }

    public static double maxForwardLookaheadBlocks() {
        return MAX_FORWARD_LOOKAHEAD_BLOCKS.get();
    }

    public static int permitTrailingReleaseDelayTicks() {
        return PERMIT_TRAILING_RELEASE_DELAY_TICKS.get();
    }
}
