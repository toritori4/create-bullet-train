package com.example.bullettrain.client.visual;

import net.minecraft.util.Mth;

/**
 * Exact 2-link analytical inverse kinematics for the Stage 3D-1 single-arm pantograph
 * ({@code base}, {@code lower_arm}, {@code upper_arm}, {@code collector}).
 *
 * <p>Model pivot coordinates verified directly from {@code assets/bullet_train/models/block/pantograph/*.json}:
 * <ul>
 *   <li>{@code base.json}: pivot yoke center {@code P0 = (8.0, 6.5, 11.5) px = (0.5, 0.40625, 0.71875) b};
 *       insulator/frame top {@code 7.2 px = 0.45 b}.</li>
 *   <li>{@code lower_arm.json}: bottom hinge {@code 2.2 px (0.1375 b)}, top elbow {@code 14.1 px (0.88125 b)},
 *       raw length {@code 0.74375 b}, scaled along local Y to {@code L1 = 1.45 b}.</li>
 *   <li>{@code upper_arm.json}: bottom elbow {@code 3.0 px (0.1875 b)}, top wrist {@code 13.2 px (0.825 b)},
 *       raw length {@code 0.6375 b}, scaled along local Y to {@code L2 = 1.45 b}.</li>
 *   <li>{@code collector.json}: wrist yoke {@code 7.2 px (0.45 b)}, graphite contact strip top {@code 9.8 px (0.6125 b)}
 *       ({@code +0.1625 b} above wrist), lowest point {@code 6.0 px (0.375 b)} ({@code -0.075 b} below wrist).</li>
 * </ul>
 */
public final class PantographKinematics {

    public static final float P0_Y = 6.5f / 16.0f;            // 0.40625 b
    public static final float P0_Z = 11.5f / 16.0f;           // 0.71875 b
    public static final float P2_Z_FOLDED = P0_Z;             // 0.71875 b (keeps elbow above insulator frame!)
    public static final float P2_Z_RAISED = 0.55f;            // centered near roof axis when raised

    public static final float L1 = 1.45f;                     // effective lower arm length (blocks)
    public static final float L2 = 1.45f;                     // effective upper arm length (blocks)

    public static final float LOWER_HINGE_Y = 2.2f / 16.0f;   // 0.1375 b
    public static final float LOWER_RAW_LEN = 11.9f / 16.0f;  // 0.74375 b
    public static final float LOWER_SCALE_Y = L1 / LOWER_RAW_LEN;

    public static final float UPPER_HINGE_Y = 3.0f / 16.0f;   // 0.1875 b
    public static final float UPPER_RAW_LEN = 10.2f / 16.0f;  // 0.6375 b
    public static final float UPPER_SCALE_Y = L2 / UPPER_RAW_LEN;

    public static final float COLLECTOR_WRIST_Y = 7.2f / 16.0f;            // 0.45 b
    public static final float COLLECTOR_TOP_ABOVE_WRIST = 2.6f / 16.0f;    // 0.1625 b

    public static final float FOLDED_CONTACT_TOP_Y = 0.82f;                // wristY = 0.6575 b (> base 0.45 b)
    public static final float MIN_CONTACT_TOP_Y = 0.82f;
    public static final float DEFAULT_RAISED_CONTACT_TOP_Y = 2.05f;        // ~6.0 b above rail for 4.0 b roof
    public static final float MAX_CONTACT_TOP_Y = 3.20f;                   // reaches +7.0 b high catenary

    public record Pose(
            float p0Y,
            float p0Z,
            float p1Y,
            float p1Z,
            float p2Y,
            float p2Z,
            float lowerRotX,
            float upperRotX
    ) {
    }

    private PantographKinematics() {
    }

    /**
     * Solves exact 2-link analytical IK for a given extension fraction {@code extension} in {@code [0, 1]}
     * and target raised collector contact-strip top height {@code raisedContactTopY} (blocks above block bottom).
     */
    public static Pose solve(float extension, float raisedContactTopY) {
        float ext = Mth.clamp(extension, 0.0f, 1.0f);
        float targetTop = Mth.clamp(raisedContactTopY, MIN_CONTACT_TOP_Y, MAX_CONTACT_TOP_Y);
        float contactTopY = Mth.lerp(ext, FOLDED_CONTACT_TOP_Y, targetTop);

        float wristY = contactTopY - COLLECTOR_TOP_ABOVE_WRIST;
        float foldedWristY = FOLDED_CONTACT_TOP_Y - COLLECTOR_TOP_ABOVE_WRIST;
        float defaultWristY = DEFAULT_RAISED_CONTACT_TOP_Y - COLLECTOR_TOP_ABOVE_WRIST;

        float zBlend = Mth.clamp((wristY - foldedWristY) / Math.max(0.1f, defaultWristY - foldedWristY), 0.0f, 1.0f);
        float p2Z = Mth.lerp(zBlend, P2_Z_FOLDED, P2_Z_RAISED);

        float dy = wristY - P0_Y;
        float dz = p2Z - P0_Z;
        float maxReach = (L1 + L2) - 0.08f;
        float d = Mth.clamp((float) Math.hypot(dy, dz), 0.18f, maxReach);

        float phi = (float) Math.atan2(-dz, dy);
        float cosHalf = Mth.clamp(d / (2.0f * L1), -1.0f, 1.0f);
        float halfAngle = (float) Math.acos(cosHalf);

        // Lower arm tilts forward (-Z) => rotateX(-theta1)
        // Upper arm tilts backward (+Z) => rotateX(+theta2)
        float theta1 = phi + halfAngle;
        float theta2 = halfAngle - phi;

        float p1Y = P0_Y + L1 * Mth.cos(theta1);
        float p1Z = P0_Z - L1 * Mth.sin(theta1);

        return new Pose(P0_Y, P0_Z, p1Y, p1Z, wristY, p2Z, -theta1, theta2);
    }
}
