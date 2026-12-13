package com.example.bullettrain.api;

import com.example.bullettrain.config.Phase1Config;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.track.BezierConnection;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Pure railway cant, curvature, roll-rate speed limit, and tilting bogey dynamics math (Phase 1 Stage 1B).
 *
 * <h3>Sign Convention (Right-Handed World Coordinates: +X East, +Y Up, +Z South)</h3>
 * <ul>
 *   <li>Positive signed curvature {@code kappa > 0} indicates a RIGHT-hand curve along traversal tangent {@code T}.</li>
 *   <li>Positive cant angle {@code theta > 0} indicates banking to the RIGHT (right rail is inner pivot on trackbed,
 *       left/outer rail lifts by {@code G * sin(|theta|)}, centerline lifts by {@code (G/2) * sin(|theta|)}).</li>
 *   <li>Right-hand rotation by {@code +theta} about forward tangent {@code +T} tilts the vehicle roof toward
 *       {@code R = T x U} (right). Reversing travel direction negates both {@code T} and {@code theta}, yielding
 *       the identical physical 3D tilt.</li>
 * </ul>
 *
 * <p>Because {@link BezierConnection#getRadius()} returns {@code 0.0} on S-curves and parallel-offset turns
 * (Phase 1 Probe Report §2.1), curvature is always sampled directly from discrete tangent differences along
 * the edge rather than relying on {@code getRadius()}.
 */
public final class CantMath {
    /** Standard railway gravity constant (m/s^2). */
    public static final double GRAVITY_MPS2 = 9.81;

    /** Create standard track rail center-to-center gauge in blocks (2 * 0.965 = 1.93 b). */
    public static final double CREATE_TRACK_GAUGE_BLOCKS = 1.93;

    /** Half-gauge distance from track centerline to inner/outer rail center (0.965 b). */
    public static final double CREATE_TRACK_HALF_GAUGE_BLOCKS = 0.965;

    /** Minimum non-zero curvature treated as a curve (1 / 10,000 b^-1). */
    public static final double CURVATURE_EPS = 1.0e-4;

    private static final int CURVATURE_SAMPLE_STEPS = 16;

    public record EdgeCurvatureProfile(
            double meanSignedCurvature,
            double sharpestAbsCurvature,
            double signedCurvatureAtSharpest,
            double effectiveRadiusBlocks,
            boolean isSCurve,
            double edgeLength
    ) {
        public boolean isCurved() {
            return sharpestAbsCurvature > CURVATURE_EPS;
        }
    }

    private CantMath() {
    }

    /**
     * Computes signed horizontal curvature {@code kappa(t) = -(T x T')_y / |T|^3} at parameter {@code t in [0, 1]}
     * along {@code edge} (in {@code node1 -> node2} direction).
     *
     * <p>Positive = turning right; negative = turning left; {@code 0} = straight.
     */
    public static double sampleSignedCurvature(TrackEdge edge, double t) {
        if (edge == null || !edge.isTurn()) {
            return 0.0;
        }
        double len = edge.getLength();
        if (len < 1.0e-3) {
            return 0.0;
        }
        double dt = 0.02;
        double t0 = Mth.clamp(t - dt, 0.0, 1.0);
        double t1 = Mth.clamp(t + dt, 0.0, 1.0);
        double spanT = t1 - t0;
        if (spanT < 1.0e-5) {
            return 0.0;
        }
        // TrackEdge#getDirectionAt(double) takes distance in blocks [0, length], NOT normalized t [0, 1].
        Vec3 d0 = horizontalNormalized(edge.getDirectionAt(t0 * len));
        Vec3 d1 = horizontalNormalized(edge.getDirectionAt(t1 * len));
        if (d0 == null || d1 == null) {
            return 0.0;
        }
        // Arc length between t0 and t1
        double ds = len * spanT;
        if (ds < 1.0e-4) {
            return 0.0;
        }
        // Signed yaw change: (d0 x d1)_y = d0.z * d1.x - d0.x * d1.z
        // Turning East(1,0,0) -> South(0,0,1): d0 x d1 = (0, -1, 0), so -(d0 x d1)_y = +1 (right turn -> positive).
        double crossY = d0.z * d1.x - d0.x * d1.z;
        double dot = Mth.clamp(d0.x * d1.x + d0.z * d1.z, -1.0, 1.0);
        double dYaw = Math.atan2(-crossY, dot);
        return dYaw / ds;
    }

    /**
     * Samples signed horizontal curvature directly from a {@link BezierConnection} (client-safe without TrackEdge).
     */
    public static double sampleBezierSignedCurvature(BezierConnection bc, double t) {
        if (bc == null) {
            return 0.0;
        }
        double len = bc.getLength();
        if (len < 1.0e-3) {
            return 0.0;
        }
        double dt = 0.025;
        double t0 = Mth.clamp(t - dt, 0.0, 1.0);
        double t1 = Mth.clamp(t + dt, 0.0, 1.0);
        double tMid = 0.5 * (t0 + t1);
        Vec3 p0 = bc.getPosition(t0);
        Vec3 pm = bc.getPosition(tMid);
        Vec3 p1 = bc.getPosition(t1);
        Vec3 v0 = horizontalNormalized(pm.subtract(p0));
        Vec3 v1 = horizontalNormalized(p1.subtract(pm));
        if (v0 == null || v1 == null) {
            return 0.0;
        }
        double ds = Math.max(1.0e-4, pm.subtract(p0).horizontalDistance() + p1.subtract(pm).horizontalDistance()) * 0.5;
        double crossY = v0.z * v1.x - v0.x * v1.z;
        double dot = Mth.clamp(v0.x * v1.x + v0.z * v1.z, -1.0, 1.0);
        return Math.atan2(-crossY, dot) / ds;
    }

    /**
     * Analyzes an entire {@link TrackEdge} via discrete sampling (immune to {@code BezierConnection#getRadius() == 0}).
     */
    public static EdgeCurvatureProfile analyzeEdgeCurvature(TrackEdge edge) {
        if (edge == null) {
            return new EdgeCurvatureProfile(0.0, 0.0, 0.0, Double.POSITIVE_INFINITY, false, 0.0);
        }
        double len = edge.getLength();
        if (!edge.isTurn() || len < 1.0e-3) {
            return new EdgeCurvatureProfile(0.0, 0.0, 0.0, Double.POSITIVE_INFINITY, false, len);
        }
        double sum = 0.0;
        double maxAbs = 0.0;
        double atMax = 0.0;
        double maxPos = 0.0;
        double minNeg = 0.0;
        int samples = CURVATURE_SAMPLE_STEPS;
        for (int i = 0; i <= samples; i++) {
            double t = (double) i / samples;
            double k = sampleSignedCurvature(edge, t);
            sum += k;
            if (Math.abs(k) > maxAbs) {
                maxAbs = Math.abs(k);
                atMax = k;
            }
            if (k > maxPos) {
                maxPos = k;
            }
            if (k < minNeg) {
                minNeg = k;
            }
        }
        double mean = sum / (samples + 1);
        boolean sCurve = maxPos > CURVATURE_EPS * 5.0 && minNeg < -CURVATURE_EPS * 5.0;
        double effRadius = maxAbs > CURVATURE_EPS ? (1.0 / maxAbs) : Double.POSITIVE_INFINITY;
        return new EdgeCurvatureProfile(mean, maxAbs, atMax, effRadius, sCurve, len);
    }

    /**
     * Smooth C1 cubic Hermite (smoothstep) cant angle interpolation {@code theta(s)} along an edge of length {@code L}.
     *
     * <ul>
     *   <li>When both boundaries differ from {@code midCantRad}, each ramp gets at most {@code min(L_t, L / 2)}.</li>
     *   <li>When only one boundary differs from {@code midCantRad} (e.g. an entry/exit edge of a multi-edge curve
     *       where the interior boundary matches {@code midCantRad}), the single ramp may use up to {@code min(L_t, L)}.</li>
     *   <li>At {@code s = 0}: {@code theta(0) == startCantRad}. At {@code s = L}: {@code theta(L) == endCantRad}.</li>
     * </ul>
     */
    public static double evaluateCantRad(
            double startCantRad,
            double midCantRad,
            double endCantRad,
            double transitionLength,
            double edgeLength,
            double s
    ) {
        if (edgeLength <= 1.0e-6) {
            return midCantRad;
        }
        double clampedS = Mth.clamp(s, 0.0, edgeLength);
        boolean hasStartRamp = Math.abs(midCantRad - startCantRad) > 1.0e-7;
        boolean hasEndRamp = Math.abs(endCantRad - midCantRad) > 1.0e-7;

        if (!hasStartRamp && !hasEndRamp) {
            return midCantRad;
        }

        double maxSingleRamp = (hasStartRamp && hasEndRamp) ? (0.5 * edgeLength) : edgeLength;
        double effLt = Mth.clamp(transitionLength, 0.5, Math.max(0.5, maxSingleRamp));

        if (hasStartRamp && clampedS < effLt) {
            double u = Mth.clamp(clampedS / effLt, 0.0, 1.0);
            return startCantRad + (midCantRad - startCantRad) * smoothstep(u);
        }
        if (hasEndRamp && clampedS > (edgeLength - effLt)) {
            double u = Mth.clamp((clampedS - (edgeLength - effLt)) / effLt, 0.0, 1.0);
            return midCantRad + (endCantRad - midCantRad) * smoothstep(u);
        }
        return midCantRad;
    }

    /**
     * Analytical longitudinal roll slope {@code dtheta/ds} (rad/block) at position {@code s} along an edge.
     */
    public static double evaluateCantSlopeRadPerBlock(
            double startCantRad,
            double midCantRad,
            double endCantRad,
            double transitionLength,
            double edgeLength,
            double s
    ) {
        if (edgeLength <= 1.0e-6) {
            return 0.0;
        }
        double clampedS = Mth.clamp(s, 0.0, edgeLength);
        boolean hasStartRamp = Math.abs(midCantRad - startCantRad) > 1.0e-7;
        boolean hasEndRamp = Math.abs(endCantRad - midCantRad) > 1.0e-7;
        if (!hasStartRamp && !hasEndRamp) {
            return 0.0;
        }

        double maxSingleRamp = (hasStartRamp && hasEndRamp) ? (0.5 * edgeLength) : edgeLength;
        double effLt = Mth.clamp(transitionLength, 0.5, Math.max(0.5, maxSingleRamp));

        if (hasStartRamp && clampedS < effLt) {
            double u = Mth.clamp(clampedS / effLt, 0.0, 1.0);
            return ((midCantRad - startCantRad) / effLt) * smoothstepDerivative(u);
        }
        if (hasEndRamp && clampedS > (edgeLength - effLt)) {
            double u = Mth.clamp((clampedS - (edgeLength - effLt)) / effLt, 0.0, 1.0);
            return ((endCantRad - midCantRad) / effLt) * smoothstepDerivative(u);
        }
        return 0.0;
    }

    /**
     * Maximum absolute roll slope {@code max_s |dtheta/ds|} (rad/block) across an entire edge.
     * For cubic smoothstep {@code h(u) = 3u^2 - 2u^3}, {@code max |h'(u)| = 1.5} at {@code u = 0.5}.
     */
    public static double maxAbsCantSlopeRadPerBlock(
            double startCantRad,
            double midCantRad,
            double endCantRad,
            double transitionLength,
            double edgeLength
    ) {
        if (edgeLength <= 1.0e-6) {
            return 0.0;
        }
        double deltaStart = Math.abs(midCantRad - startCantRad);
        double deltaEnd = Math.abs(endCantRad - midCantRad);
        boolean hasStartRamp = deltaStart > 1.0e-7;
        boolean hasEndRamp = deltaEnd > 1.0e-7;
        if (!hasStartRamp && !hasEndRamp) {
            return 0.0;
        }
        double maxSingleRamp = (hasStartRamp && hasEndRamp) ? (0.5 * edgeLength) : edgeLength;
        double effLt = Mth.clamp(transitionLength, 0.5, Math.max(0.5, maxSingleRamp));
        return 1.5 * Math.max(deltaStart, deltaEnd) / effLt;
    }

    /**
     * Roll-rate speed limit {@code v_max = theta_dot_max / max|dtheta/ds|} enforcing {@code v * |dtheta/ds| <= theta_dot_max}
     * (Spec v1.2 §4.2).
     */
    public static double maxSpeedForRollRate(double maxAbsSlopeRadPerBlock, double maxRollRateRadPerSec) {
        if (maxAbsSlopeRadPerBlock <= 1.0e-7) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(2.0, maxRollRateRadPerSec / maxAbsSlopeRadPerBlock);
    }

    public static double maxSpeedForRollRate(double maxAbsSlopeRadPerBlock) {
        return maxSpeedForRollRate(maxAbsSlopeRadPerBlock, Phase1Config.cantMaxRollRateRadPerSec());
    }

    /**
     * Computes equilibrium cant angle (rad, clamped to {@code [-maxCantRad, +maxCantRad]}) for a curve of
     * {@code signedCurvature} at {@code designSpeedBps}, matching Create's scaled railway lateral dynamics.
     */
    public static double equilibriumCantRad(double signedCurvature, double designSpeedBps, double maxCantRad) {
        if (Math.abs(signedCurvature) <= CURVATURE_EPS || designSpeedBps <= 0.1) {
            return 0.0;
        }
        double rScale = Phase1Config.curveRadiusScale();
        double effectiveLatAccel = (designSpeedBps * designSpeedBps * Math.abs(signedCurvature)) / rScale;
        double theta = Math.atan(effectiveLatAccel / GRAVITY_MPS2);
        return Math.copySign(Math.min(maxCantRad, theta), signedCurvature);
    }

    /**
     * Computes maximum safe curve speed (b/s) before flange-climb / overturning derailment threshold, cleanly
     * separating {@code derailTiltFactor} from {@code comfortTiltFactor} (Spec v1.2 §4.3).
     *
     * <pre>
     *   a_lat_eff = v^2 * |kappa| / curveRadiusScale
     *   a_limit   = a_uncomp_limit + g * tan(|cantRad| + derailTiltFactor * |effectiveTiltRad|)
     *   v_max     = sqrt(a_limit * curveRadiusScale / |kappa|)
     * </pre>
     */
    public static double maxCurveSpeedBps(
            double absCurvature,
            double cantRadSameSign,
            double tiltRadSameSign,
            double derailTiltFactor,
            boolean isHighSpeedTrack
    ) {
        if (absCurvature <= CURVATURE_EPS) {
            return Double.POSITIVE_INFINITY;
        }
        double rScale = Phase1Config.curveRadiusScale();
        double baseLatLimit = isHighSpeedTrack
                ? Phase1Config.highSpeedUncompensatedLatAccelLimit()
                : Phase1Config.standardUncompensatedLatAccelLimit();
        // Adverse cant (negative same-sign) reduces safe speed; favorable cant + derailTiltFactor * tilt raises it.
        double effectiveBankRad = Mth.clamp(
                cantRadSameSign + derailTiltFactor * tiltRadSameSign,
                -0.30,
                0.45
        );
        double totalLatLimit = Math.max(0.5, baseLatLimit + GRAVITY_MPS2 * Math.tan(effectiveBankRad));
        return Math.sqrt((totalLatLimit * rScale) / absCurvature);
    }

    /**
     * Computes passenger-perceived lateral acceleration (m/s^2) using {@code comfortTiltFactor} (independent of
     * {@code derailTiltFactor}).
     */
    public static double comfortPerceivedLateralAccel(
            double speedBps,
            double signedCurvature,
            double cantRad,
            double tiltRad,
            double comfortTiltFactor
    ) {
        double rScale = Phase1Config.curveRadiusScale();
        double rawLat = (speedBps * speedBps * signedCurvature) / rScale;
        double compensated = GRAVITY_MPS2 * Math.tan(cantRad + comfortTiltFactor * tiltRad);
        return rawLat - compensated;
    }

    /**
     * Inner-rail pivot vertical lift of track centerline: {@code deltaY = (G / 2) * sin(|theta|)} (Spec v1.2 §4.2).
     */
    public static double innerRailLiftBlocks(double cantRad) {
        return CREATE_TRACK_HALF_GAUGE_BLOCKS * Math.sin(Math.abs(cantRad));
    }

    /**
     * Outer-rail skirt wedge height beneath the lifted outer rail: {@code G * sin(|theta|)}.
     */
    public static double outerRailElevationBlocks(double cantRad) {
        return CREATE_TRACK_GAUGE_BLOCKS * Math.sin(Math.abs(cantRad));
    }

    private static double smoothstep(double u) {
        return u * u * (3.0 - 2.0 * u);
    }

    private static double smoothstepDerivative(double u) {
        return 6.0 * u * (1.0 - u);
    }

    private static Vec3 horizontalNormalized(Vec3 v) {
        if (v == null) {
            return null;
        }
        double lenSq = v.x * v.x + v.z * v.z;
        if (lenSq < 1.0e-10) {
            return null;
        }
        double inv = 1.0 / Math.sqrt(lenSq);
        return new Vec3(v.x * inv, 0.0, v.z * inv);
    }
}
