package com.example.bullettrain.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client-only configuration persisted at {@code config/bullet_train-client.toml}
 * (Stage 3D-1 Camera &amp; Pantograph Spec §1.2).
 */
public final class BulletTrainClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(
                "Create : Bullet Train — Client Visual & Camera Settings (Stage 3D-1)"
        ).push("camera");
    }

    public static final ModConfigSpec.BooleanValue ENABLE_SEATED_CAMERA_ROLL = BUILDER
            .comment("Enable first-person camera banking (cant + tilt roll) while seated on a moving train carriage (default false = level horizon).")
            .define("enable_seated_camera_roll", false);

    public static final ModConfigSpec.DoubleValue SEATED_CAMERA_ROLL_SCALE = BUILDER
            .comment("Intensity multiplier for seated first-person camera roll (0.0 = level horizon, 0.8 = default comfort scale, 1.0 = full 1:1 carbody roll).")
            .defineInRange("seated_camera_roll_scale", 0.8, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue SEATED_CAMERA_PITCH_PROJECTION = BUILDER
            .comment("Side-window pitch projection multiplier when looking sideways out of a banked carriage (0.0 = no sideways pitch shift, 0.25 = default subtle horizon tilt, 1.0 = full geometric projection).")
            .defineInRange("seated_camera_pitch_projection", 0.25, 0.0, 1.0);

    public static final ModConfigSpec.BooleanValue APPLY_CAMERA_ROLL_WHILE_STANDING = BUILDER
            .comment("Apply first-person camera banking while standing/walking aboard a banked carriage without sitting in a seat (false = keep horizon level while standing, true = smoothly bank while standing).")
            .define("apply_camera_roll_while_standing", false);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private BulletTrainClientConfig() {
    }

    public static boolean enableSeatedCameraRoll() {
        return ENABLE_SEATED_CAMERA_ROLL.get();
    }

    public static float seatedCameraRollScale() {
        return SEATED_CAMERA_ROLL_SCALE.get().floatValue();
    }

    public static float seatedCameraPitchProjection() {
        return SEATED_CAMERA_PITCH_PROJECTION.get().floatValue();
    }

    public static boolean applyCameraRollWhileStanding() {
        return APPLY_CAMERA_ROLL_WHILE_STANDING.get();
    }
}
