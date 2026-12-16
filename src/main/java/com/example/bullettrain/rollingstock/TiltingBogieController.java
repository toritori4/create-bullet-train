package com.example.bullettrain.rollingstock;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.control.DirectedTrackEdge;
import com.example.bullettrain.control.TrackCursor;
import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.datapack.RollingStockProfile;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import com.example.bullettrain.track.ModTrackMaterials;
import com.example.bullettrain.track.TrackEdgeKey;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Per-consist and per-carriage Stage 1B dynamics evaluator (Spec v1.2 §4.2, §4.3):
 * <ul>
 *   <li>Continuous cant sampling {@code theta(s)} and boundary discontinuity tracking ({@code 1B-T1}).</li>
 *   <li>Roll-rate speed limit {@code v * |dtheta/ds| <= theta_dot_max} with forward braking curve ({@code 1B-T2}).</li>
 *   <li>Turnout (degree &gt;= 3) &amp; intersection zero-cant + speed-limit enforcement ({@code 1B-T1}).</li>
 *   <li>Passive vs Active Lookahead tilting bogey state integration, cleanly separating
 *       {@code comfortTiltFactor} from {@code derailTiltFactor} ({@code 1B-T3}).</li>
 *   <li>Hunting oscillation warning &amp; speed cap above 56.0 b/s (~200 km/h) on tilting bogeys ({@code 1B-T3}).</li>
 * </ul>
 */
public final class TiltingBogieController {
    private static final double DT_TICK_S = 0.05;
    private static final double TURNOUT_ZONE_HALF_BLOCKS = 6.0;

    public record CarDynamics(
            UUID subLevelId,
            BogeyTier bogeyTier,
            boolean onHighSpeedSlab,
            double signedCurvature,
            double cantRad,
            double cantSlopeRadPerBlock,
            double tiltTargetRad,
            double tiltActualRad,
            double tiltLagRad,
            double innerRailLiftBlocks,
            double comfortPerceivedLatAccel,
            boolean onTurnoutZone,
            boolean onIntersection,
            boolean huntingActive,
            double huntingAmplitudeRad,
            double worldFwdX,
            double worldFwdZ,
            @Nullable TrackEdgeKey edgeKey
    ) {
    }

    public record ConsistDynamicsSnapshot(
            BogeyTier dominantBogeyTier,
            boolean leadOnHighSpeedSlab,
            double leadSignedCurvature,
            double leadEffectiveRadiusBlocks,
            double leadCantRad,
            double leadCantSlopeRadPerBlock,
            double leadTransitionLength,
            double leadTiltTargetRad,
            double leadTiltActualRad,
            double leadTiltLagRad,
            double leadComfortLatAccel,
            double boundaryCantJumpRad,
            boolean edgeBoundaryCrossed,
            boolean onTurnoutZone,
            boolean onIntersection,
            double curveSpeedLimitBps,
            double rollRateSpeedLimitBps,
            double turnoutSpeedLimitBps,
            double huntingSpeedCapBps,
            double effectiveSpeedLimitBps,
            String activeSpeedLimitReason,
            boolean huntingWarning,
            double huntingAmplitudeRad,
            long oneHopRecalcCount,
            List<CarDynamics> perCar
    ) {
        public static ConsistDynamicsSnapshot neutral() {
            return new ConsistDynamicsSnapshot(
                    BogeyTier.STANDARD,
                    false,
                    0.0,
                    Double.POSITIVE_INFINITY,
                    0.0,
                    0.0,
                    Phase1Config.cantDefaultTransitionLength(),
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    false,
                    false,
                    false,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    "none",
                    false,
                    0.0,
                    0L,
                    List.of()
            );
        }
    }

    private static final class CarTiltState {
        double actualTiltRad;
        @Nullable TrackEdgeKey lastEdgeKey;
        double lastCantRad;
        boolean hasLastSample;
    }

    private final Map<UUID, CarTiltState> carStates = new HashMap<>();
    private final Map<UUID, BogeyTier> debugBogeyOverrides = new HashMap<>();
    private volatile BogeyTier globalDebugBogeyOverride;

    public void setBogeyOverride(@Nullable UUID consistId, @Nullable BogeyTier tier) {
        if (consistId == null) {
            globalDebugBogeyOverride = tier;
        } else if (tier == null) {
            debugBogeyOverrides.remove(consistId);
        } else {
            debugBogeyOverrides.put(consistId, tier);
        }
    }

    @Nullable
    public BogeyTier getGlobalDebugBogeyOverride() {
        return globalDebugBogeyOverride;
    }

    public void removeCar(UUID subLevelId) {
        carStates.remove(subLevelId);
    }

    public void clearAll() {
        carStates.clear();
        debugBogeyOverrides.clear();
        globalDebugBogeyOverride = null;
    }

    public ConsistDynamicsSnapshot evaluateConsist(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps
    ) {
        return evaluateConsist(level, consist, cursor, speedBps, null);
    }

    /**
     * Evaluates continuous cant, tilting bogey response, turnout enforcement, hunting oscillation, and
     * forward braking-pattern speed limits for an entire coupled consist on the server main thread.
     */
    public ConsistDynamicsSnapshot evaluateConsist(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps,
            @Nullable RollingStockProfile profile
    ) {
        HighSpeedTrackSavedData cantData = HighSpeedTrackSavedData.get(level);
        UUID consistId = consist.consistId();
        BogeyTier overrideTier = debugBogeyOverrides.getOrDefault(consistId, globalDebugBogeyOverride);

        List<CarDynamics> perCar = new ArrayList<>(consist.carCount());
        boolean anyTurnout = false;
        boolean anyIntersection = false;
        boolean anyHunting = false;
        double maxHuntingAmp = 0.0;

        BogeyTier dominantTier = overrideTier != null ? overrideTier : BogeyTier.STANDARD;
        double leadCurv = 0.0;
        double leadCant = 0.0;
        double leadSlope = 0.0;
        double leadLt = Phase1Config.cantDefaultTransitionLength();
        double leadTiltTarget = 0.0;
        double leadTiltActual = 0.0;
        double leadTiltLag = 0.0;
        double leadComfort = 0.0;
        boolean leadSlab = false;
        double boundaryJumpRad = 0.0;
        boolean edgeBoundaryCrossed = false;

        double instantCurveLimit = Double.POSITIVE_INFINITY;
        double instantRollRateLimit = Double.POSITIVE_INFINITY;
        double instantTurnoutLimit = Double.POSITIVE_INFINITY;
        double instantHuntingCap = Double.POSITIVE_INFINITY;

        for (int i = 0; i < consist.cars().size(); i++) {
            TrainConsistSnapshot.CarSnapshot carSnap = consist.cars().get(i);
            BogeyTier tier = overrideTier != null ? overrideTier : detectCarBogeyTier(carSnap);
            if (i == 0) {
                dominantTier = tier;
            }

            CarTiltState state = carStates.computeIfAbsent(carSnap.subLevelId(), k -> new CarTiltState());

            EdgeSample sample = sampleCarTrack(carSnap, cursor, cantData);
            boolean onSlab = sample.onHighSpeedSlab;
            double curv = sample.signedCurvature;
            double cantRad = sample.cantRad;
            double slope = sample.cantSlopeRadPerBlock;
            boolean turnoutZone = sample.onTurnoutZone;
            boolean intersection = sample.onIntersection;

            if (i == 0) {
                if (state.hasLastSample && sample.edgeKey != null && state.lastEdgeKey != null
                        && !sample.edgeKey.equals(state.lastEdgeKey)) {
                    edgeBoundaryCrossed = true;
                    boundaryJumpRad = Math.abs(cantRad - state.lastCantRad);
                }
            }
            state.lastEdgeKey = sample.edgeKey;
            state.lastCantRad = cantRad;
            state.hasLastSample = true;

            // Compute target tilt angle for passive vs active lookahead tilting bogeys
            double targetTiltRad = 0.0;
            if (tier.isTilting()) {
                double evalCurv = curv;
                double evalCant = cantRad;
                if (tier.hasLookahead() && sample.graph != null && sample.directedEdge != null && speedBps > 0.5) {
                    // Active Lookahead: probe TrackGraph ahead by v * lookaheadSeconds
                    double lookDist = Mth.clamp(speedBps * tier.lookaheadSeconds(), 2.0, 64.0);
                    EdgeSample ahead = probeAheadSample(
                            sample.graph,
                            sample.directedEdge,
                            sample.sAlongDirected,
                            lookDist,
                            carSnap.train().car() != null ? carSnap.train().car().carriage() : null,
                            cantData
                    );
                    if (Math.abs(ahead.signedCurvature) > Math.abs(evalCurv)) {
                        evalCurv = ahead.signedCurvature;
                        evalCant = ahead.cantRad;
                    }
                }
                double rawLatAccel = (speedBps * speedBps * evalCurv) / Phase1Config.curveRadiusScale();
                double uncompLatAccel = rawLatAccel - CantMath.GRAVITY_MPS2 * Math.tan(evalCant);
                double desiredTilt = Math.atan(uncompLatAccel / CantMath.GRAVITY_MPS2);
                double maxTilt = (profile != null && profile.bogie().maxTiltDeg() > 0.0)
                        ? profile.bogie().maxTiltRad()
                        : tier.maxTiltRad();
                targetTiltRad = Mth.clamp(desiredTilt, -maxTilt, maxTilt);

                // First-order actuator/pendulum lag integration
                double tau = Math.max(0.02, tier.responseTimeConstantS());
                double alpha = 1.0 - Math.exp(-DT_TICK_S / tau);
                state.actualTiltRad += (targetTiltRad - state.actualTiltRad) * alpha;
            } else {
                state.actualTiltRad *= 0.7;
                if (Math.abs(state.actualTiltRad) < 1.0e-5) {
                    state.actualTiltRad = 0.0;
                }
            }

            // Compute instantaneous speed limits for this carriage
            double sameSignCant = Math.abs(curv) > CantMath.CURVATURE_EPS ? Math.copySign(cantRad, curv * cantRad) : 0.0;
            if (Math.abs(curv) > CantMath.CURVATURE_EPS) {
                sameSignCant = (curv >= 0.0) ? cantRad : -cantRad;
            }
            double sameSignTilt = 0.0;
            if (Math.abs(curv) > CantMath.CURVATURE_EPS) {
                // Active lookahead enjoys full steady-state tilt availability; passive is limited by actual lagged tilt
                double tiltContribution = tier.hasLookahead()
                        ? Math.max(Math.abs(state.actualTiltRad), Math.abs(targetTiltRad)) * Math.signum(curv)
                        : state.actualTiltRad;
                sameSignTilt = (curv >= 0.0) ? tiltContribution : -tiltContribution;
            }
            double effectiveDerailTiltFactor = (tier.isTilting() && profile != null && profile.bogie().derailTiltFactor() > 0.0)
                    ? profile.bogie().derailTiltFactor()
                    : tier.derailTiltFactor();
            double carCurveLim = CantMath.maxCurveSpeedBps(
                    Math.abs(curv),
                    sameSignCant,
                    sameSignTilt,
                    effectiveDerailTiltFactor,
                    onSlab
            );
            instantCurveLimit = Math.min(instantCurveLimit, carCurveLim);

            if (sample.config != null) {
                instantRollRateLimit = Math.min(instantRollRateLimit, sample.config.rollRateSpeedLimitBps());
            } else if (Math.abs(slope) > 1.0e-7) {
                instantRollRateLimit = Math.min(instantRollRateLimit, CantMath.maxSpeedForRollRate(Math.abs(slope)));
            }

            if (turnoutZone || intersection) {
                anyTurnout = anyTurnout || turnoutZone;
                anyIntersection = anyIntersection || intersection;
                instantTurnoutLimit = Math.min(instantTurnoutLimit, Phase1Config.turnoutSpeedLimitBps());
            }

            // Hunting oscillation evaluation (Spec v1.2 §4.3: tilting bogeys > 56.0 b/s, overridable via datapack)
            double huntingThresh = (tier.isTilting() && profile != null)
                    ? Math.min(tier.huntingThresholdBps(), profile.bogie().huntingThresholdBps())
                    : tier.huntingThresholdBps();
            boolean hunting = tier.isTilting() && speedBps > huntingThresh;
            double huntingAmp = 0.0;
            if (hunting) {
                anyHunting = true;
                double excess = speedBps - huntingThresh;
                huntingAmp = Mth.clamp(0.010 + excess * 0.006, 0.010, 0.060);
                maxHuntingAmp = Math.max(maxHuntingAmp, huntingAmp);
            }
            if (tier.isTilting()) {
                double hardCap = profile != null
                        ? Math.min(tier.huntingHardCapBps(), huntingThresh + 0.5)
                        : tier.huntingHardCapBps();
                instantHuntingCap = Math.min(instantHuntingCap, hardCap);
            }

            double effectiveComfortTiltFactor = (tier.isTilting() && profile != null && profile.bogie().comfortTiltFactor() > 0.0)
                    ? profile.bogie().comfortTiltFactor()
                    : tier.comfortTiltFactor();
            double comfort = CantMath.comfortPerceivedLateralAccel(
                    speedBps,
                    curv,
                    cantRad,
                    state.actualTiltRad,
                    effectiveComfortTiltFactor
            );
            double lift = CantMath.innerRailLiftBlocks(cantRad);
            double tiltLag = Math.abs(targetTiltRad - state.actualTiltRad);

            perCar.add(new CarDynamics(
                    carSnap.subLevelId(),
                    tier,
                    onSlab,
                    curv,
                    cantRad,
                    slope,
                    targetTiltRad,
                    state.actualTiltRad,
                    tiltLag,
                    lift,
                    comfort,
                    turnoutZone,
                    intersection,
                    hunting,
                    huntingAmp,
                    sample.worldFwdX,
                    sample.worldFwdZ,
                    sample.edgeKey
            ));

            if (i == 0) {
                leadSlab = onSlab;
                leadCurv = curv;
                leadCant = cantRad;
                leadSlope = slope;
                leadLt = sample.config != null ? sample.config.transitionLength() : Phase1Config.cantDefaultTransitionLength();
                leadTiltTarget = targetTiltRad;
                leadTiltActual = state.actualTiltRad;
                leadTiltLag = tiltLag;
                leadComfort = comfort;
            }
        }

        // Forward TrackGraph lookahead braking pattern for upcoming roll-rate transitions, turnouts, and curves
        LookaheadLimits aheadLimits = scanForwardBrakingPattern(
                cursor,
                consist.leadCar().train().car() != null ? consist.leadCar().train().car().carriage() : null,
                cantData,
                dominantTier,
                speedBps
        );

        double finalCurveLim = Math.min(instantCurveLimit, aheadLimits.curvePatternBps);
        double finalRollLim = Math.min(instantRollRateLimit, aheadLimits.rollRatePatternBps);
        double finalTurnoutLim = Math.min(instantTurnoutLimit, aheadLimits.turnoutPatternBps);
        double finalHuntingCap = instantHuntingCap;

        double effectiveLimit = Double.POSITIVE_INFINITY;
        String reason = "none";
        if (finalTurnoutLim < effectiveLimit) {
            effectiveLimit = finalTurnoutLim;
            reason = anyIntersection ? "intersection" : "turnout";
        }
        if (finalRollLim < effectiveLimit) {
            effectiveLimit = finalRollLim;
            reason = "roll_rate";
        }
        if (finalCurveLim < effectiveLimit) {
            effectiveLimit = finalCurveLim;
            reason = "curve";
        }
        if (finalHuntingCap < effectiveLimit) {
            effectiveLimit = finalHuntingCap;
            reason = "hunting";
        }

        double leadRadius = Math.abs(leadCurv) > CantMath.CURVATURE_EPS
                ? (1.0 / Math.abs(leadCurv))
                : Double.POSITIVE_INFINITY;

        return new ConsistDynamicsSnapshot(
                dominantTier,
                leadSlab,
                leadCurv,
                leadRadius,
                leadCant,
                leadSlope,
                leadLt,
                leadTiltTarget,
                leadTiltActual,
                leadTiltLag,
                leadComfort,
                boundaryJumpRad,
                edgeBoundaryCrossed,
                anyTurnout,
                anyIntersection,
                finalCurveLim,
                finalRollLim,
                finalTurnoutLim,
                finalHuntingCap,
                effectiveLimit,
                reason,
                anyHunting,
                maxHuntingAmp,
                cantData.totalOneHopRecalcs(),
                perCar
        );
    }

    private record LookaheadLimits(double curvePatternBps, double rollRatePatternBps, double turnoutPatternBps) {
    }

    /**
     * Scans forward along {@code TrackGraph} from the consist nose up to stopping distance + 32 b,
     * applying the braking curve {@code v_pat(d) = sqrt(v_lim^2 + 2 * b_min * max(0, d - v * tau))}
     * so protection braking begins smoothly in advance of short-L_t transitions, turnouts, and curves.
     */
    private LookaheadLimits scanForwardBrakingPattern(
            TrackCursor cursor,
            @Nullable RailCarriage leadCarriage,
            HighSpeedTrackSavedData cantData,
            BogeyTier tier,
            double speedBps
    ) {
        TrackGraph graph = cursor.graph();
        DirectedTrackEdge edge = cursor.noseEdge();
        if (graph == null || edge == null || cursor.isDerailed()) {
            return new LookaheadLimits(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY);
        }

        double bMin = Phase0aConfig.bMin();
        double tau = Phase0aConfig.tau();
        double maxScanDist = Math.max(96.0, (speedBps * speedBps) / (2.0 * Math.max(1.0, bMin)) + speedBps * tau + 48.0);
        double distFromNose = 0.0;
        double sOnEdge = Mth.clamp(cursor.noseS(), 0.0, edge.length());

        double bestCurve = Double.POSITIVE_INFINITY;
        double bestRoll = Double.POSITIVE_INFINITY;
        double bestTurnout = Double.POSITIVE_INFINITY;

        int guard = 0;
        while (edge != null && distFromNose < maxScanDist && guard++ < 128) {
            TrackEdge raw = edge.edge();
            double edgeLen = edge.length();
            boolean canon = TrackEdgeKey.isCanonicalDirection(raw);
            CantEdgeConfig cfg = cantData.getConfig(raw);
            boolean onSlab = ModTrackMaterials.isHighSpeedSlabEdge(raw);

            // Check turnout at entry node (if we are near it) and exit node
            boolean exitTurnout = isTurnoutNode(graph, edge.toNode());
            boolean hasIntersection = raw.getEdgeData() != null && raw.getEdgeData().hasIntersections();

            if (hasIntersection) {
                bestTurnout = Math.min(bestTurnout, brakingPatternSpeed(Phase1Config.turnoutSpeedLimitBps(), distFromNose, speedBps, bMin, tau));
            }
            if (exitTurnout) {
                double distToExitTurnout = Math.max(0.0, distFromNose + (edgeLen - sOnEdge) - TURNOUT_ZONE_HALF_BLOCKS);
                bestTurnout = Math.min(bestTurnout, brakingPatternSpeed(Phase1Config.turnoutSpeedLimitBps(), distToExitTurnout, speedBps, bMin, tau));
            }

            // Roll-rate speed limit on this edge
            if (cfg != null) {
                double rollLim = cfg.rollRateSpeedLimitBps();
                if (Double.isFinite(rollLim)) {
                    bestRoll = Math.min(bestRoll, brakingPatternSpeed(rollLim, distFromNose, speedBps, bMin, tau));
                }
            }

            // Curve derailment limit on this edge
            if (raw.isTurn()) {
                CantMath.EdgeCurvatureProfile curv = CantMath.analyzeEdgeCurvature(raw);
                if (curv.isCurved()) {
                    double midCantDirected = cfg != null
                            ? (canon ? cfg.midCantRad() : -cfg.midCantRad())
                            : 0.0;
                    double sameSignCant = (curv.signedCurvatureAtSharpest() >= 0.0) ? midCantDirected : -midCantDirected;
                    double steadyTilt = tier.isTilting() ? tier.maxTiltRad() : 0.0;
                    // Passive tilting bogeys suffer entry-lag penalty on un-canted curves (cannot assume full steady tilt at entry)
                    double effectiveEntryTilt = tier.hasLookahead() ? steadyTilt : (steadyTilt * 0.75);
                    double cLim = CantMath.maxCurveSpeedBps(
                            curv.sharpestAbsCurvature(),
                            sameSignCant,
                            effectiveEntryTilt,
                            tier.derailTiltFactor(),
                            onSlab
                    );
                    bestCurve = Math.min(bestCurve, brakingPatternSpeed(cLim, distFromNose, speedBps, bMin, tau));
                }
            }

            distFromNose += Math.max(0.0, edgeLen - sOnEdge);
            edge = TrackCursor.findNextEdgeForConsist(graph, edge, leadCarriage);
            sOnEdge = 0.0;
        }

        return new LookaheadLimits(bestCurve, bestRoll, bestTurnout);
    }

    private static double brakingPatternSpeed(double targetLimitBps, double distBlocks, double currentSpeedBps, double bMin, double tau) {
        if (!Double.isFinite(targetLimitBps)) {
            return Double.POSITIVE_INFINITY;
        }
        double effectiveDist = Math.max(0.0, distBlocks - currentSpeedBps * tau - 2.0);
        return Math.sqrt(targetLimitBps * targetLimitBps + 2.0 * bMin * effectiveDist);
    }

    private record EdgeSample(
            @Nullable TrackGraph graph,
            @Nullable DirectedTrackEdge directedEdge,
            double sAlongDirected,
            @Nullable TrackEdgeKey edgeKey,
            @Nullable CantEdgeConfig config,
            boolean onHighSpeedSlab,
            double signedCurvature,
            double cantRad,
            double cantSlopeRadPerBlock,
            boolean onTurnoutZone,
            boolean onIntersection,
            double worldFwdX,
            double worldFwdZ
    ) {
        static EdgeSample empty() {
            return new EdgeSample(null, null, 0.0, null, null, false, 0.0, 0.0, 0.0, false, false, 1.0, 0.0);
        }
    }

    private static EdgeSample sampleCarTrack(
            TrainConsistSnapshot.CarSnapshot carSnap,
            TrackCursor cursor,
            HighSpeedTrackSavedData cantData
    ) {
        SableTrain.Car car = carSnap.train().car();
        if (car == null || car.carriage() == null || !car.carriage().edgesValid()) {
            return EdgeSample.empty();
        }
        RailCarriage carriage = car.carriage();
        TrackGraph graph = carriage.graph();
        TravellingPoint tp = carriage.leading();
        if (graph == null || tp == null || tp.edge == null) {
            return EdgeSample.empty();
        }

        // Align sampled edge with consist travel direction so cant/curvature signs are consistent front-to-rear
        TrackEdge raw = tp.edge;
        double edgeLen = Math.max(1.0e-6, raw.getLength());
        double pos = Mth.clamp(tp.position, 0.0, edgeLen);

        var travelDir = cursor.travelDirCopy();
        // TrackEdge#getDirectionAt(double) takes distance in blocks [0, edgeLen]
        var rawDir = raw.getDirectionAt(pos);
        double align = rawDir.x * travelDir.x + rawDir.y * travelDir.y + rawDir.z * travelDir.z;

        DirectedTrackEdge directed;
        double sDirected;
        if (align >= 0.0) {
            directed = new DirectedTrackEdge(raw);
            sDirected = pos;
        } else {
            TrackEdge rev = HighSpeedTrackSavedData.findReverse(graph, raw);
            if (rev != null) {
                directed = new DirectedTrackEdge(rev);
                sDirected = Mth.clamp(rev.getLength() - pos, 0.0, rev.getLength());
            } else {
                directed = new DirectedTrackEdge(raw);
                sDirected = pos;
            }
        }
        return sampleAtEdgePoint(graph, directed, sDirected, cantData);
    }

    private static EdgeSample probeAheadSample(
            TrackGraph graph,
            DirectedTrackEdge startEdge,
            double startS,
            double lookaheadDist,
            @Nullable RailCarriage carriage,
            HighSpeedTrackSavedData cantData
    ) {
        DirectedTrackEdge edge = startEdge;
        double s = startS;
        double remaining = Math.max(0.0, lookaheadDist);
        int guard = 0;
        while (edge != null && remaining > 1.0e-6 && guard++ < 64) {
            double left = Math.max(0.0, edge.length() - s);
            if (remaining <= left) {
                return sampleAtEdgePoint(graph, edge, s + remaining, cantData);
            }
            remaining -= left;
            DirectedTrackEdge next = TrackCursor.findNextEdgeForConsist(graph, edge, carriage);
            if (next == null) {
                return sampleAtEdgePoint(graph, edge, edge.length(), cantData);
            }
            edge = next;
            s = 0.0;
        }
        return edge != null ? sampleAtEdgePoint(graph, edge, s, cantData) : EdgeSample.empty();
    }

    private static EdgeSample sampleAtEdgePoint(
            TrackGraph graph,
            DirectedTrackEdge directed,
            double sDirected,
            HighSpeedTrackSavedData cantData
    ) {
        TrackEdge raw = directed.edge();
        double edgeLen = Math.max(1.0e-6, raw.getLength());
        double clampedS = Mth.clamp(sDirected, 0.0, edgeLen);
        double t = clampedS / edgeLen;

        TrackEdgeKey key = TrackEdgeKey.of(raw);
        boolean canon = TrackEdgeKey.isCanonicalDirection(raw);
        CantEdgeConfig cfg = cantData.getConfig(key);
        boolean onSlab = ModTrackMaterials.isHighSpeedSlabEdge(raw);
        double signedCurv = CantMath.sampleSignedCurvature(raw, t);

        double cantRad = cfg != null ? cfg.evaluateDirectedCantRad(canon, clampedS) : 0.0;
        double slope = cfg != null ? cfg.evaluateDirectedSlopeRadPerBlock(canon, clampedS) : 0.0;

        boolean startTurnout = isTurnoutNode(graph, raw.node1);
        boolean endTurnout = isTurnoutNode(graph, raw.node2);
        boolean onTurnoutZone = (startTurnout && clampedS <= TURNOUT_ZONE_HALF_BLOCKS)
                || (endTurnout && (edgeLen - clampedS) <= TURNOUT_ZONE_HALF_BLOCKS);
        boolean onIntersection = raw.getEdgeData() != null && raw.getEdgeData().hasIntersections();

        if (onIntersection) {
            cantRad = 0.0;
            slope = 0.0;
        }

        // TrackEdge#getDirectionAt(double) takes distance in blocks [0, edgeLen]
        var dir = raw.getDirectionAt(clampedS);
        double horizLen = Math.hypot(dir.x, dir.z);
        double fwdX = horizLen > 1.0e-6 ? (dir.x / horizLen) : 1.0;
        double fwdZ = horizLen > 1.0e-6 ? (dir.z / horizLen) : 0.0;

        return new EdgeSample(
                graph,
                directed,
                clampedS,
                key,
                cfg,
                onSlab,
                signedCurv,
                cantRad,
                slope,
                onTurnoutZone,
                onIntersection,
                fwdX,
                fwdZ
        );
    }

    public static boolean isTurnoutNode(TrackGraph graph, TrackNode node) {
        if (graph == null || node == null) {
            return false;
        }
        Map<TrackNode, TrackEdge> conns = graph.getConnectionsFrom(node);
        return conns != null && conns.size() >= 3;
    }

    private static BogeyTier detectCarBogeyTier(TrainConsistSnapshot.CarSnapshot carSnap) {
        ServerSubLevel sub = carSnap.subLevel();
        SableTrain.Car car = carSnap.train().car();
        if (sub == null || car == null || car.bogeys() == null) {
            return BogeyTier.STANDARD;
        }
        BogeyTier best = BogeyTier.STANDARD;
        for (SableTrain.Bogey bogey : car.bogeys()) {
            if (bogey == null || bogey.localPos() == null) {
                continue;
            }
            BlockState bs = sub.getLevel().getBlockState(bogey.localPos());
            if (bs.getBlock() instanceof BulletTrainBogeyBlock btBogey) {
                BogeyTier t = btBogey.getBogeyTier();
                if (t.ordinal() > best.ordinal()) {
                    best = t;
                }
            }
        }
        return best;
    }
}
