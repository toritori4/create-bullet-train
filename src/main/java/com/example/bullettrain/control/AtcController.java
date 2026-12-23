package com.example.bullettrain.control;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.datapack.RollingStockProfile;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.example.bullettrain.rollingstock.TiltingBogieController;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import com.example.bullettrain.track.ModTrackMaterials;
import com.example.bullettrain.track.TrackEdgeKey;
import com.example.bullettrain.track.TransponderEdgePoint;
import com.example.bullettrain.track.TransponderMode;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.EdgeData;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.signal.TrackEdgePoint;
import com.simibubi.create.content.trains.station.GlobalStation;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Layer {@code [2]} Digital ATC controller (Spec v1.2 §4.4; Phase 2 Stage 2A §3.1, {@code 2A-T3}).
 *
 * <p>Strictly subordinate to {@code [1] Server Engine Protection} ({@link ProtectionEnvelopeController},
 * Stage 1B dynamic derailment/roll-rate limits, and {@link TrainComputerMonitor} EB latch).
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>High-speed zero-miss transponder detection across {@link TrackCursor#traversedEdgesSinceLastTick()}
 *       (handles all 4 {@link TransponderMode}s + live Redstone linkage without writing any {@code BlockState}).</li>
 *   <li>Forward {@link TrackGraph} scan for leading consist block occupancy, upcoming transponders (TSR lookahead),
 *       curves, turnouts, and Create {@link GlobalStation}s ({@code canApproachFrom(edge.node2)}).</li>
 *   <li>Continuous parabolic ATC speed pattern calculation.</li>
 * </ul>
 */
public final class AtcController {

    public record AtcSnapshot(
            boolean atcActive,
            double atcSpeedLimitBps,
            String atcLimitReason,
            double recommendedBrakeAccelBps2,
            double leadTrainDistB,
            double activeTsrBps,
            boolean deadSectionNotice,
            boolean atoPassNextStation,
            double gradeWarningPct,
            long transponderPassCount,
            String lastTransponderMode,
            int lastTransponderRedstone,
            @Nullable String nextStationName,
            double nextStationDistB
    ) {
        public static AtcSnapshot inactive() {
            return new AtcSnapshot(
                    false,
                    Phase2Config.operationalMaxSpeedBps(),
                    "atc_inactive",
                    0.0,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    false,
                    false,
                    0.0,
                    0L,
                    "none",
                    0,
                    null,
                    Double.POSITIVE_INFINITY
            );
        }
    }

    private static final class ConsistAtcState {
        @Nullable
        DirectedTrackEdge prevScanEdge;
        double prevScanS;
        long prevGraphRev = Long.MIN_VALUE;
        double prevTipS = Double.NaN;

        double activeTsrBps = Double.POSITIVE_INFINITY;
        double deadSectionNoticeRemainingB;
        boolean atoPassNextStation;
        double gradeWarningPct;
        double gradeWarningRemainingB;

        long transponderPassCount;
        String lastTransponderMode = "none";
        int lastTransponderRedstone;
        @Nullable
        UUID lastCrossedTransponderId;
        boolean lastCrossedSideFront;
        long lastCrossedTick = Long.MIN_VALUE;
    }

    private final Map<UUID, ConsistAtcState> states = new HashMap<>();

    public AtcSnapshot evaluate(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps,
            TrainComputerMonitor.ComputerSnapshot computer,
            Map<UUID, TrainConsistSnapshot> allConsists,
            Map<UUID, TrackCursor> allCursors,
            long obsTick
    ) {
        return evaluate(level, consist, cursor, speedBps, computer, allConsists, allCursors, obsTick, BogeyTier.STANDARD, null);
    }

    public AtcSnapshot evaluate(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps,
            TrainComputerMonitor.ComputerSnapshot computer,
            Map<UUID, TrainConsistSnapshot> allConsists,
            Map<UUID, TrackCursor> allCursors,
            long obsTick,
            BogeyTier dominantBogeyTier,
            @Nullable RollingStockProfile profile
    ) {
        UUID consistId = consist.consistId();
        ConsistAtcState st = states.computeIfAbsent(consistId, k -> new ConsistAtcState());

        // Always update swept transponder detection when on track (even when ATC is degraded, so pass telemetry stays exact)
        if (!cursor.isDerailed() && cursor.graph() != null && cursor.directedEdge() != null) {
            double deltaS = Double.isFinite(st.prevTipS) ? Math.max(0.0, cursor.tipS() - st.prevTipS) : 0.0;
            st.prevTipS = cursor.tipS();
            if (st.deadSectionNoticeRemainingB > 0.0) {
                st.deadSectionNoticeRemainingB = Math.max(0.0, st.deadSectionNoticeRemainingB - deltaS);
            }
            if (st.gradeWarningRemainingB > 0.0) {
                st.gradeWarningRemainingB = Math.max(0.0, st.gradeWarningRemainingB - deltaS);
                if (st.gradeWarningRemainingB <= 0.0) {
                    st.gradeWarningPct = 0.0;
                }
            }
            scanCrossedTransponders(level, cursor, st, obsTick);
        }

        double opMaxBps = Phase2Config.operationalMaxSpeedBps();
        if (profile != null
                && Double.isFinite(profile.propulsion().operationalMaxSpeedBps())
                && profile.propulsion().operationalMaxSpeedBps() > 0.0) {
            opMaxBps = Math.min(opMaxBps, profile.propulsion().operationalMaxSpeedBps());
        }

        if (!computer.atcOperational() || cursor.isDerailed() || cursor.graph() == null || cursor.noseEdge() == null) {
            return new AtcSnapshot(
                    false,
                    opMaxBps,
                    computer.ebLatched() ? "eb_latched" : "atc_offline",
                    0.0,
                    Double.POSITIVE_INFINITY,
                    st.activeTsrBps,
                    st.deadSectionNoticeRemainingB > 0.0,
                    st.atoPassNextStation,
                    st.gradeWarningPct,
                    st.transponderPassCount,
                    st.lastTransponderMode,
                    st.lastTransponderRedstone,
                    null,
                    Double.POSITIVE_INFINITY
            );
        }

        TrackGraph graph = cursor.graph();
        DirectedTrackEdge startEdge = cursor.noseEdge();
        double startS = cursor.noseS();
        RailCarriage leadCarriage = consist.leadCar().train().car() != null
                ? consist.leadCar().train().car().carriage()
                : null;

        double baseServiceDecel = Phase2Config.atcServiceDecelBps2();
        if (st.gradeWarningRemainingB > 0.0 && st.gradeWarningPct > 0.0) {
            // Add conservative braking margin on steep downhill grade warning
            baseServiceDecel = Math.max(1.5, baseServiceDecel - 0.15 * st.gradeWarningPct);
        }
        double lookaheadMax = Phase2Config.atcLookaheadDistanceB();
        double blockMarginB = Phase2Config.atcBlockSafetyMarginB();

        double atcLimit = opMaxBps;
        String limitReason = "line_max";

        if (Double.isFinite(st.activeTsrBps) && st.activeTsrBps < atcLimit) {
            atcLimit = st.activeTsrBps;
            limitReason = "tsr_active";
        }

        // Pre-collect other consists' bounding / edge positions on the same TrackGraph for block occupancy
        Map<TrackEdge, Double> occupiedTailMinSByEdge = collectOtherConsistOccupancy(
                consistId, graph, allConsists, allCursors
        );

        HighSpeedTrackSavedData cantData = HighSpeedTrackSavedData.get(level);
        double leadTrainDistB = Double.POSITIVE_INFINITY;
        String nextStationName = null;
        double nextStationDistB = Double.POSITIVE_INFINITY;

        DirectedTrackEdge edge = startEdge;
        double sCursor = startS;
        double accumDist = 0.0;
        Set<TrackEdge> visited = new HashSet<>();
        int hops = 0;

        while (edge != null && accumDist <= lookaheadMax && hops++ < 256) {
            TrackEdge rawEdge = edge.edge();
            double edgeLen = edge.length();

            // 1. Check leading train block occupancy on this directed edge
            Double occS = occupiedTailMinSByEdge.get(rawEdge);
            if (occS != null) {
                double distToTail = accumDist + (occS - sCursor);
                if (distToTail >= -1.0 && distToTail < leadTrainDistB) {
                    leadTrainDistB = Math.max(0.0, distToTail);
                    double effDist = Math.max(0.0, leadTrainDistB - blockMarginB);
                    double vBlock = Math.sqrt(2.0 * baseServiceDecel * effDist);
                    if (vBlock < atcLimit) {
                        atcLimit = vBlock;
                        limitReason = "block_occupancy";
                    }
                }
            }

            // 2. Inspect EdgeData points: upcoming TSR transponders & Create GlobalStations
            EdgeData edgeData = rawEdge.getEdgeData();
            if (edgeData != null && edgeData.hasPoints()) {
                for (TrackEdgePoint pt : edgeData.getPoints()) {
                    if (pt == null) {
                        continue;
                    }
                    double ptS = pt.getLocationOn(rawEdge);
                    double distAhead = accumDist + (ptS - sCursor);
                    if (distAhead < -0.5) {
                        continue;
                    }

                    if (pt instanceof TransponderEdgePoint tep) {
                        TransponderEdgePoint.SideData side = tep.getSideForTravel(rawEdge.node2);
                        if (side != null && side.mode == TransponderMode.TSR && side.paramValue > 0.0) {
                            double targetV = side.paramValue;
                            double effD = Math.max(0.0, distAhead - 4.0);
                            double vPat = Math.sqrt(targetV * targetV + 2.0 * baseServiceDecel * effD);
                            if (vPat < atcLimit) {
                                atcLimit = vPat;
                                limitReason = "tsr_approach";
                            }
                        }
                    } else if (pt instanceof GlobalStation gs) {
                        if (gs.canApproachFrom(rawEdge.node2) && distAhead >= 0.0 && distAhead < nextStationDistB) {
                            nextStationDistB = distAhead;
                            nextStationName = gs.name != null && !gs.name.isBlank() ? gs.name : "station";
                        }
                    }
                }
            }

            // 3. Upcoming turnout / curve lookahead pattern
            if (hops > 1 && accumDist > 0.0) {
                Map<TrackNode, TrackEdge> fromStart = graph.getConnectionsFrom(rawEdge.node1);
                boolean isTurnout = fromStart != null && fromStart.size() >= 3;
                if (isTurnout) {
                    double tLim = Phase1Config.turnoutSpeedLimitBps();
                    double vPat = Math.sqrt(tLim * tLim + 2.0 * baseServiceDecel * Math.max(0.0, accumDist - 4.0));
                    if (vPat < atcLimit) {
                        atcLimit = vPat;
                        limitReason = "turnout_approach";
                    }
                }

                if (rawEdge.isTurn()) {
                    CantMath.EdgeCurvatureProfile prof = CantMath.analyzeEdgeCurvature(rawEdge);
                    if (prof.isCurved()) {
                        boolean canon = TrackEdgeKey.isCanonicalDirection(rawEdge);
                        CantEdgeConfig cfg = cantData.getConfig(TrackEdgeKey.of(rawEdge));
                        double midCantDirected = cfg != null
                                ? (canon ? cfg.midCantRad() : -cfg.midCantRad())
                                : 0.0;
                        double sameSignCant = (prof.signedCurvatureAtSharpest() >= 0.0)
                                ? midCantDirected
                                : -midCantDirected;
                        double lookaheadTiltRad = TiltingBogieController.resolveLookaheadCurveTiltRad(dominantBogeyTier, profile);
                        double derailTiltFactor = TiltingBogieController.resolveDerailTiltFactor(dominantBogeyTier, profile);
                        boolean onSlab = ModTrackMaterials.isHighSpeedSlabEdge(rawEdge);
                        double curveLim = CantMath.maxCurveSpeedBps(
                                prof.sharpestAbsCurvature(),
                                sameSignCant,
                                lookaheadTiltRad,
                                derailTiltFactor,
                                onSlab
                        );
                        double vPat = Math.sqrt(curveLim * curveLim + 2.0 * baseServiceDecel * Math.max(0.0, accumDist - 4.0));
                        if (vPat < atcLimit) {
                            atcLimit = vPat;
                            limitReason = "curve_approach";
                        }
                    }
                }
            }

            if (!visited.add(rawEdge)) {
                break;
            }
            accumDist += Math.max(0.0, edgeLen - sCursor);
            sCursor = 0.0;
            edge = TrackCursor.findNextEdgeForConsist(graph, edge, leadCarriage);
        }

        // Compute ATC braking demand if current speed exceeds ATC ceiling
        double recommendedBrake = 0.0;
        double overspeed = speedBps - atcLimit;
        if (overspeed > 0.05) {
            // Smoothly ramp from service decel to guaranteed b_min as overspeed grows
            double bMin = Phase0aConfig.bMin();
            double needed = Math.min(bMin, baseServiceDecel + 2.5 * overspeed);
            // Subtract universal drag only partially so ATC pattern always converges briskly without overshoot
            recommendedBrake = Math.max(0.5, needed);
            if (atcLimit <= 0.1 || overspeed > 2.5) {
                recommendedBrake = bMin;
            }
        }

        return new AtcSnapshot(
                true,
                atcLimit,
                limitReason,
                recommendedBrake,
                leadTrainDistB,
                st.activeTsrBps,
                st.deadSectionNoticeRemainingB > 0.0,
                st.atoPassNextStation,
                st.gradeWarningPct,
                st.transponderPassCount,
                st.lastTransponderMode,
                st.lastTransponderRedstone,
                nextStationName,
                nextStationDistB
        );
    }

    /**
     * Sweeps all {@link TransponderEdgePoint}s crossed between {@code (prevScanEdge, prevScanS)} and
     * current {@code (cursor.directedEdge(), cursor.s())} using {@link TrackCursor#traversedEdgesSinceLastTick()}.
     * Guarantees 0 missed transponders even at 80–120 b/s (4–6 b/tick).
     */
    private void scanCrossedTransponders(
            ServerLevel level,
            TrackCursor cursor,
            ConsistAtcState st,
            long obsTick
    ) {
        DirectedTrackEdge currEdge = cursor.directedEdge();
        if (currEdge == null) {
            return;
        }
        double currS = cursor.s();
        long graphRev = cursor.graphRevision();

        if (st.prevScanEdge == null || st.prevGraphRev != graphRev) {
            st.prevScanEdge = currEdge;
            st.prevScanS = currS;
            st.prevGraphRev = graphRev;
            return;
        }

        if (st.prevScanEdge.equals(currEdge)) {
            double lo = Math.min(st.prevScanS, currS);
            double hi = Math.max(st.prevScanS, currS);
            if (hi - lo > 1.0e-5) {
                checkTranspondersInInterval(level, currEdge.edge(), lo, hi, st, obsTick);
            }
        } else {
            // B-10: Never sweep uncrossed spans on exact edge reversal (A->B to B->A) or
            // standstill direction flip / multi-car lead swap where traversedEdgesSinceLastTick is empty.
            boolean exactReverse = st.prevScanEdge.fromLocation().equals(currEdge.toLocation())
                    && st.prevScanEdge.toLocation().equals(currEdge.fromLocation());
            List<DirectedTrackEdge> traversed = cursor.traversedEdgesSinceLastTick();
            if (!exactReverse && !traversed.isEmpty()) {
                // Crossed one or more edge boundaries since last tick:
                // 1) Tail of previous edge [prevScanS, prevLen]
                checkTranspondersInInterval(level, st.prevScanEdge.edge(), st.prevScanS, st.prevScanEdge.length(), st, obsTick);
                // 2) Intermediate edges in traversedEdgesSinceLastTick (excluding final currEdge)
                for (DirectedTrackEdge mid : traversed) {
                    if (mid == null || mid.equals(currEdge)) {
                        continue;
                    }
                    checkTranspondersInInterval(level, mid.edge(), 0.0, mid.length(), st, obsTick);
                }
                // 3) Head of current edge [0, currS]
                checkTranspondersInInterval(level, currEdge.edge(), 0.0, currS, st, obsTick);
            }
        }

        st.prevScanEdge = currEdge;
        st.prevScanS = currS;
        st.prevGraphRev = graphRev;
    }

    private void checkTranspondersInInterval(
            ServerLevel level,
            TrackEdge edge,
            double sMin,
            double sMax,
            ConsistAtcState st,
            long obsTick
    ) {
        EdgeData data = edge.getEdgeData();
        if (data == null || !data.hasPoints()) {
            return;
        }
        for (TrackEdgePoint pt : data.getPoints()) {
            if (!(pt instanceof TransponderEdgePoint tep)) {
                continue;
            }
            boolean travelFront = tep.isPrimary(edge.node2);
            TransponderEdgePoint.SideData side = tep.getSideForTravel(edge.node2);
            if (side == null) {
                continue;
            }
            double loc = tep.getLocationOn(edge);
            if (loc < sMin - 1.0e-4 || loc > sMax + 1.0e-4) {
                continue;
            }
            if (tep.id != null && tep.id.equals(st.lastCrossedTransponderId)
                    && st.lastCrossedSideFront == travelFront
                    && (obsTick - st.lastCrossedTick) <= 2L) {
                continue;
            }

            int sig = side.sampleLiveRedstoneSignal(level);
            st.transponderPassCount++;
            st.lastTransponderMode = side.mode.wireName();
            st.lastTransponderRedstone = sig;
            st.lastCrossedTransponderId = tep.id;
            st.lastCrossedSideFront = travelFront;
            st.lastCrossedTick = obsTick;

            switch (side.mode) {
                case TSR -> {
                    double lim = side.paramValue;
                    if (lim <= 0.0) {
                        st.activeTsrBps = Double.POSITIVE_INFINITY;
                    } else {
                        st.activeTsrBps = lim;
                    }
                }
                case TSR_CLEAR -> {
                    st.activeTsrBps = Double.POSITIVE_INFINITY;
                }
                case DEAD_SECTION_NOTICE -> {
                    st.deadSectionNoticeRemainingB = Math.max(40.0, side.paramValue > 0.0 ? side.paramValue : 150.0);
                }
                case ATO_STOP_PASS -> {
                    // Redstone > 0 -> PASS next station; Redstone == 0 -> STOP at next station
                    st.atoPassNextStation = sig > 0;
                }
                case GRADE_WARNING -> {
                    st.gradeWarningPct = Math.max(0.0, side.paramValue);
                    st.gradeWarningRemainingB = 200.0;
                }
            }
        }
    }

    /**
     * Maps each directed {@link TrackEdge} occupied by any OTHER consist on {@code graph} to the
     * minimum arc-length {@code s} of that consist's occupied span on the edge (representing the rear/tail
     * obstacle face encountered by a following train traversing {@code edge.node1 -> edge.node2}).
     */
    private static Map<TrackEdge, Double> collectOtherConsistOccupancy(
            UUID selfConsistId,
            TrackGraph graph,
            Map<UUID, TrainConsistSnapshot> allConsists,
            Map<UUID, TrackCursor> allCursors
    ) {
        Map<TrackEdge, Double> result = new HashMap<>();
        for (Map.Entry<UUID, TrainConsistSnapshot> entry : allConsists.entrySet()) {
            UUID otherId = entry.getKey();
            if (selfConsistId.equals(otherId)) {
                continue;
            }
            TrainConsistSnapshot other = entry.getValue();
            if (other == null) {
                continue;
            }
            for (TrainConsistSnapshot.CarSnapshot car : other.cars()) {
                if (car.train().car() == null || car.train().car().carriage() == null) {
                    continue;
                }
                RailCarriage carriage = car.train().car().carriage();
                if (!carriage.edgesValid() || carriage.graph() != graph) {
                    continue;
                }
                recordPointOnBothDirections(result, graph, carriage.leading());
                recordPointOnBothDirections(result, graph, carriage.trailing());
            }
        }
        return result;
    }

    private static void recordPointOnBothDirections(
            Map<TrackEdge, Double> out,
            TrackGraph graph,
            @Nullable TravellingPoint tp
    ) {
        if (tp == null || tp.edge == null || tp.node1 == null || tp.node2 == null) {
            return;
        }
        TrackEdge e = tp.edge;
        double s = Math.max(0.0, Math.min(e.getLength(), tp.position));
        // Subtract half a bogey/overhang (~3.0 b) conservatively for rear face clearance
        out.merge(e, Math.max(0.0, s - 3.0), Math::min);

        Map<TrackNode, TrackEdge> revMap = graph.getConnectionsFrom(e.node2);
        if (revMap != null) {
            TrackEdge rev = revMap.get(e.node1);
            if (rev != null) {
                double revS = Math.max(0.0, Math.min(rev.getLength(), rev.getLength() - s));
                out.merge(rev, Math.max(0.0, revS - 3.0), Math::min);
            }
        }
    }

    public void clearActiveDirectives(UUID consistId) {
        ConsistAtcState st = states.get(consistId);
        if (st != null) {
            st.activeTsrBps = Double.POSITIVE_INFINITY;
            st.deadSectionNoticeRemainingB = 0.0;
            st.atoPassNextStation = false;
            st.gradeWarningPct = 0.0;
            st.gradeWarningRemainingB = 0.0;
            st.transponderPassCount = 0L;
            st.lastTransponderMode = "none";
            st.lastTransponderRedstone = 0;
            st.lastCrossedTransponderId = null;
            st.prevScanEdge = null;
            st.prevTipS = Double.NaN;
        }
    }

    public void shiftOrigin(UUID consistId, double subtractedShift) {
        ConsistAtcState st = states.get(consistId);
        if (st != null && Double.isFinite(st.prevTipS)) {
            st.prevTipS -= subtractedShift;
        }
    }

    public void removeTrain(UUID consistId) {
        states.remove(consistId);
    }

    public void clearAll() {
        states.clear();
    }
}
