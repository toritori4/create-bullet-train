package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Per-train track topology cursor (Phase 0A §2.1).
 *
 * <p>Tracks {@code dimension}, {@code graphRevision}, current {@code directedEdge}, arc-length {@code s},
 * ordered {@code traversedEdgesSinceLastTick}, and cumulative physical nose coordinate {@code tipS}.
 * On derailment ({@link SableTrain#isDerailed()} or {@link SableTrain#isTrackless()}), does NOT re-project
 * onto rails; sets {@code derailed = true} and preserves the last occupied edge and bounding box.
 */
public final class TrackCursor {
    private static final int MAX_EDGE_HOPS_PER_TICK = 64;

    private ResourceKey<Level> dimension;
    private long graphRevision;
    @Nullable
    private TrackGraph graph;
    @Nullable
    private DirectedTrackEdge directedEdge;
    private double s;
    private List<DirectedTrackEdge> traversedEdgesSinceLastTick = List.of();
    private boolean derailed;

    // Physical nose tracking along the straight route
    @Nullable
    private DirectedTrackEdge noseEdge;
    private double noseS;
    private double bogeyCumulativeS;
    private double noseOverhang;
    private double tipS;
    private int lastTravelSign = 1;
    private final Vector3d travelDir = new Vector3d(1.0, 0.0, 0.0);
    private final Vector3d obsBodyPos = new Vector3d();
    private boolean hasObsBodyPos;
    private final BoundingBox3d lastOccupiedWorldBox = new BoundingBox3d();
    private boolean hasOccupiedWorldBox;
    private boolean initialized;

    public record TrackPosition(DirectedTrackEdge edge, double s, double traveledDistance, boolean hitTrackEnd) {
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public long graphRevision() {
        return graphRevision;
    }

    @Nullable
    public TrackGraph graph() {
        return graph;
    }

    @Nullable
    public DirectedTrackEdge directedEdge() {
        return directedEdge;
    }

    public double s() {
        return s;
    }

    public List<DirectedTrackEdge> traversedEdgesSinceLastTick() {
        return traversedEdgesSinceLastTick;
    }

    public boolean isDerailed() {
        return derailed;
    }

    @Nullable
    public DirectedTrackEdge noseEdge() {
        return noseEdge != null ? noseEdge : directedEdge;
    }

    public double noseS() {
        return noseEdge != null ? noseS : s;
    }

    public double tipS() {
        return tipS;
    }

    public double noseOverhang() {
        return noseOverhang;
    }

    public int lastTravelSign() {
        return lastTravelSign;
    }

    public int flipTravelSign() {
        this.lastTravelSign = -this.lastTravelSign;
        return this.lastTravelSign;
    }

    public void setTravelSign(int sign) {
        this.lastTravelSign = sign >= 0 ? 1 : -1;
    }

    public Vector3d travelDirCopy() {
        return new Vector3d(travelDir);
    }

    public Vector3d obsBodyPosCopy() {
        return new Vector3d(obsBodyPos);
    }

    public boolean hasObsBodyPos() {
        return hasObsBodyPos;
    }

    @Nullable
    public BoundingBox3dc lastOccupiedWorldBox() {
        return hasOccupiedWorldBox ? lastOccupiedWorldBox : null;
    }

    public boolean isInitialized() {
        return initialized;
    }

    /**
     * Shifts the cumulative {@code tipS} coordinate origin to zero without changing relative distances.
     *
     * @return the shift subtracted from {@code tipS} (so callers can shift latched coordinates identically)
     */
    public double resetOriginToZero() {
        double shift = this.tipS;
        this.bogeyCumulativeS -= shift;
        this.tipS = 0.0;
        return shift;
    }

    /**
     * Updates this cursor from the current main-thread observation of {@code train} and {@code subLevel}.
     */
    public void update(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            double signedSpeedBps,
            double rawDriverTargetBps,
            boolean allowStandstillDirectionSwitch
    ) {
        this.traversedEdgesSinceLastTick = List.of();
        ResourceKey<Level> currentDim = train.level().dimension();

        if (subLevel != null && !subLevel.isRemoved()) {
            this.lastOccupiedWorldBox.set(subLevel.boundingBox());
            this.hasOccupiedWorldBox = true;
            this.obsBodyPos.set(subLevel.logicalPose().position());
            this.hasObsBodyPos = true;
        }

        // Guardrail: on derailment/trackless state, NEVER re-project onto rails; keep last occupied state.
        if (train.isDerailed() || train.isTrackless()) {
            this.derailed = true;
            if (this.dimension == null) {
                this.dimension = currentDim;
            }
            return;
        }

        SableTrain.Car car = train.car();
        if (car == null) {
            this.derailed = true;
            return;
        }
        RailCarriage carriage = car.carriage();
        if (carriage == null || !carriage.edgesValid()) {
            this.derailed = true;
            return;
        }
        TrackGraph currentGraph = carriage.graph();
        if (currentGraph == null) {
            this.derailed = true;
            return;
        }

        boolean isStopped = Math.abs(signedSpeedBps) <= Phase0aConfig.stopSpeedThresholdBps();
        Vector3d railTan = SableTrainDriver.railTangent(car);
        if (railTan != null && railTan.lengthSquared() > 1.0e-9) {
            railTan.normalize();
            if (!isStopped) {
                this.lastTravelSign = signedSpeedBps > 0.0 ? 1 : -1;
            } else if (allowStandstillDirectionSwitch && Math.abs(rawDriverTargetBps) > 0.05) {
                // While stopped (not frozen), honor the driver's commanded direction (e.g. reversing away from a buffer stop)
                this.lastTravelSign = rawDriverTargetBps > 0.0 ? 1 : -1;
            } else if (Math.abs(train.speed() * 20.0) > Phase0aConfig.stopSpeedThresholdBps()) {
                this.lastTravelSign = train.speed() > 0.0 ? 1 : -1;
            } else if (allowStandstillDirectionSwitch && Math.abs(train.targetSpeed() * 20.0) > 0.05) {
                this.lastTravelSign = train.targetSpeed() > 0.0 ? 1 : -1;
            }
            this.travelDir.set(railTan).mul(this.lastTravelSign);
        }

        TravellingPoint leading = carriage.leading();
        TravellingPoint trailing = carriage.trailing();

        // If stopped near a physical dead-end (not frozen/recording) with no throttle, prefer the open track direction
        // so a train spawned or rerailed near a terminus buffer does not deadlock facing the buffer.
        if (isStopped && allowStandstillDirectionSwitch && Math.abs(rawDriverTargetBps) <= 0.05
                && railTan != null && railTan.lengthSquared() > 1.0e-9) {
            double margin = Phase0aConfig.marginM();
            double probeLimit = margin + 32.0;
            double fwdPhysical = measurePhysicalTrackAhead(currentGraph, leading, trailing, this.travelDir, probeLimit);
            if (fwdPhysical < margin + 1.0) {
                Vector3d oppDir = new Vector3d(this.travelDir).negate();
                double oppPhysical = measurePhysicalTrackAhead(currentGraph, leading, trailing, oppDir, probeLimit);
                if (oppPhysical > margin + 8.0 && oppPhysical > fwdPhysical + 8.0) {
                    this.lastTravelSign = -this.lastTravelSign;
                    this.travelDir.set(oppDir);
                }
            }
        }

        TravellingPoint frontPoint = selectFrontPoint(currentGraph, leading, trailing, this.travelDir);
        if (frontPoint == null || frontPoint.edge == null || frontPoint.node1 == null || frontPoint.node2 == null) {
            this.derailed = true;
            return;
        }

        // Orient the current TrackEdge to match travelDir
        DirectedTrackEdge prevEdge = this.directedEdge;
        double prevS = this.s;
        ResourceKey<Level> prevDim = this.dimension;

        TrackEdge rawEdge = frontPoint.edge;
        double edgeLen = rawEdge.getLength();
        double rawPos = Math.max(0.0, Math.min(edgeLen, frontPoint.position));

        DirectedTrackEdge currentEdge;
        double currentS;

        Vec3 rawDir = rawEdge.getDirection(true);
        double align = rawDir.x * this.travelDir.x + rawDir.y * this.travelDir.y + rawDir.z * this.travelDir.z;
        if (align >= 0.0) {
            currentEdge = new DirectedTrackEdge(rawEdge);
            currentS = rawPos;
        } else {
            TrackEdge reverseEdge = findReverseEdge(currentGraph, rawEdge);
            if (reverseEdge != null) {
                currentEdge = new DirectedTrackEdge(reverseEdge);
                currentS = Math.max(0.0, Math.min(reverseEdge.getLength(), reverseEdge.getLength() - rawPos));
            } else {
                currentEdge = new DirectedTrackEdge(rawEdge);
                currentS = rawPos;
            }
        }

        this.derailed = false;
        this.dimension = currentDim;
        this.graph = currentGraph;
        this.graphRevision = currentGraph.getChecksum();

        // Compute stable physical nose overhang ahead of front bogey
        if (subLevel != null && !subLevel.isRemoved()) {
            Vec3 frontWorldPos = frontPoint.getPosition(currentGraph);
            double computedOverhang = computeNoseOverhang(subLevel.boundingBox(), frontWorldPos, this.travelDir);
            if (!this.initialized) {
                this.noseOverhang = computedOverhang;
            } else {
                // Keep maximum observed overhang (clamped) so slight vertical physics jitter never shrinks tip_s
                this.noseOverhang = Math.max(this.noseOverhang, computedOverhang);
            }
        }

        // Update cumulative progress and traversed edges list
        if (!this.initialized || prevEdge == null || !currentDim.equals(prevDim)) {
            this.bogeyCumulativeS = 0.0;
            this.traversedEdgesSinceLastTick = List.of();
            this.initialized = true;
        } else if (prevEdge.equals(currentEdge)) {
            double delta = currentS - prevS;
            this.bogeyCumulativeS += delta;
            this.traversedEdgesSinceLastTick = List.of();
        } else {
            EdgeTraversalResult forwardMatch = traceForwardEdges(currentGraph, prevEdge, prevS, currentEdge, currentS);
            if (forwardMatch != null) {
                this.bogeyCumulativeS += forwardMatch.deltaS;
                this.traversedEdgesSinceLastTick = Collections.unmodifiableList(forwardMatch.traversedEdges);
            } else {
                // Fallback if reversed across node or graph reconnected
                Vec3 prevPos = prevEdge.positionAtDistance(currentGraph, prevS);
                Vec3 currPos = currentEdge.positionAtDistance(currentGraph, currentS);
                double approxDelta = (currPos.x - prevPos.x) * this.travelDir.x
                        + (currPos.y - prevPos.y) * this.travelDir.y
                        + (currPos.z - prevPos.z) * this.travelDir.z;
                this.bogeyCumulativeS += approxDelta;
                this.traversedEdgesSinceLastTick = List.of(currentEdge);
            }
        }

        this.directedEdge = currentEdge;
        this.s = currentS;
        this.tipS = this.bogeyCumulativeS + this.noseOverhang;

        // Compute exact (noseEdge, noseS) along the TrackGraph
        if (this.noseOverhang > 1.0e-6) {
            TrackPosition nosePos = advanceAlongGraph(currentGraph, currentEdge, currentS, this.noseOverhang);
            this.noseEdge = nosePos.edge();
            this.noseS = nosePos.s();
        } else {
            this.noseEdge = currentEdge;
            this.noseS = currentS;
        }
    }

    private static double measurePhysicalTrackAhead(
            TrackGraph graph,
            @Nullable TravellingPoint leading,
            @Nullable TravellingPoint trailing,
            Vector3d dir,
            double maxProbeDistance
    ) {
        TravellingPoint fp = selectFrontPoint(graph, leading, trailing, dir);
        if (fp == null || fp.edge == null || fp.node1 == null || fp.node2 == null) {
            return 0.0;
        }
        TrackEdge rawEdge = fp.edge;
        double edgeLen = rawEdge.getLength();
        double rawPos = Math.max(0.0, Math.min(edgeLen, fp.position));
        Vec3 rawDir = rawEdge.getDirection(true);
        double align = rawDir.x * dir.x + rawDir.y * dir.y + rawDir.z * dir.z;

        DirectedTrackEdge oriented;
        double startS;
        if (align >= 0.0) {
            oriented = new DirectedTrackEdge(rawEdge);
            startS = rawPos;
        } else {
            TrackEdge rev = findReverseEdge(graph, rawEdge);
            if (rev == null) {
                return 0.0;
            }
            oriented = new DirectedTrackEdge(rev);
            startS = Math.max(0.0, Math.min(rev.getLength(), rev.getLength() - rawPos));
        }
        return advanceAlongGraph(graph, oriented, startS, maxProbeDistance).traveledDistance();
    }

    @Nullable
    private static TravellingPoint selectFrontPoint(
            TrackGraph graph,
            @Nullable TravellingPoint leading,
            @Nullable TravellingPoint trailing,
            Vector3d travelDir
    ) {
        boolean leadValid = leading != null && leading.edge != null;
        boolean trailValid = trailing != null && trailing.edge != null;
        if (leadValid && !trailValid) {
            return leading;
        }
        if (!leadValid && trailValid) {
            return trailing;
        }
        if (!leadValid) {
            return null;
        }
        Vec3 pLead = leading.getPosition(graph);
        Vec3 pTrail = trailing.getPosition(graph);
        double dot = (pLead.x - pTrail.x) * travelDir.x
                + (pLead.y - pTrail.y) * travelDir.y
                + (pLead.z - pTrail.z) * travelDir.z;
        return dot >= 0.0 ? leading : trailing;
    }

    private static double computeNoseOverhang(BoundingBox3dc bb, Vec3 frontBogeyPos, Vector3d dir) {
        double[] xs = {bb.minX(), bb.maxX()};
        double[] ys = {bb.minY(), bb.maxY()};
        double[] zs = {bb.minZ(), bb.maxZ()};
        double maxProj = Double.NEGATIVE_INFINITY;
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    double proj = (x - frontBogeyPos.x) * dir.x
                            + (y - frontBogeyPos.y) * dir.y
                            + (z - frontBogeyPos.z) * dir.z;
                    if (proj > maxProj) {
                        maxProj = proj;
                    }
                }
            }
        }
        if (!Double.isFinite(maxProj) || maxProj <= 0.0) {
            return 0.0;
        }
        return Math.min(maxProj, 32.0);
    }

    @Nullable
    private static TrackEdge findReverseEdge(TrackGraph graph, TrackEdge edge) {
        Map<TrackNode, TrackEdge> fromSecond = graph.getConnectionsFrom(edge.node2);
        if (fromSecond == null) {
            return null;
        }
        return fromSecond.get(edge.node1);
    }

    /**
     * Finds the straight-ahead continuation edge from {@code current.toNode()} without U-turning
     * or crossing dimensions (Phase 0A straight-track scope).
     */
    @Nullable
    public static DirectedTrackEdge findNextStraightEdge(TrackGraph graph, DirectedTrackEdge current) {
        Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(current.toNode());
        if (outgoing == null || outgoing.isEmpty()) {
            return null;
        }
        Vec3 endDir = current.endDirection();
        DirectedTrackEdge best = null;
        double bestDot = 0.875; // Matches Create TrackEdge#canTravelTo threshold
        for (TrackEdge candidate : outgoing.values()) {
            if (candidate == null || candidate.isInterDimensional()) {
                continue;
            }
            if (candidate.node2.getLocation().equals(current.fromLocation())) {
                continue;
            }
            if (!current.edge().canTravelTo(candidate)) {
                continue;
            }
            Vec3 candDir = candidate.getDirection(true);
            double dot = endDir.dot(candDir);
            if (dot > bestDot) {
                bestDot = dot;
                best = new DirectedTrackEdge(candidate);
            }
        }
        return best;
    }

    /**
     * Advances {@code distance} blocks forward along {@code graph} from {@code (startEdge, startS)}.
     */
    public static TrackPosition advanceAlongGraph(
            TrackGraph graph,
            DirectedTrackEdge startEdge,
            double startS,
            double distance
    ) {
        DirectedTrackEdge edge = startEdge;
        double s = Math.max(0.0, Math.min(startEdge.length(), startS));
        double remaining = Math.max(0.0, distance);
        double traveled = 0.0;
        int guard = 0;

        while (remaining > 1.0e-9 && guard++ < 512) {
            double leftOnEdge = Math.max(0.0, edge.length() - s);
            if (remaining <= leftOnEdge) {
                s += remaining;
                traveled += remaining;
                remaining = 0.0;
                break;
            }
            traveled += leftOnEdge;
            remaining -= leftOnEdge;
            DirectedTrackEdge next = findNextStraightEdge(graph, edge);
            if (next == null) {
                return new TrackPosition(edge, edge.length(), traveled, true);
            }
            edge = next;
            s = 0.0;
        }
        return new TrackPosition(edge, s, traveled, false);
    }

    private record EdgeTraversalResult(double deltaS, List<DirectedTrackEdge> traversedEdges) {
    }

    @Nullable
    private static EdgeTraversalResult traceForwardEdges(
            TrackGraph graph,
            DirectedTrackEdge startEdge,
            double startS,
            DirectedTrackEdge targetEdge,
            double targetS
    ) {
        List<DirectedTrackEdge> crossed = new ArrayList<>();
        double acc = Math.max(0.0, startEdge.length() - startS);
        DirectedTrackEdge cursor = startEdge;

        for (int hop = 0; hop < MAX_EDGE_HOPS_PER_TICK; hop++) {
            DirectedTrackEdge next = findNextStraightEdge(graph, cursor);
            if (next == null) {
                return null;
            }
            crossed.add(next);
            if (next.equals(targetEdge)) {
                acc += Math.max(0.0, targetS);
                return new EdgeTraversalResult(acc, crossed);
            }
            acc += next.length();
            cursor = next;
        }
        return null;
    }
}
