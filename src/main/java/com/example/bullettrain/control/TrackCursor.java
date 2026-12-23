package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import net.createmod.catnip.data.Couple;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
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
    private double tailS;
    private int lastTravelSign = 1;
    private final Vector3d travelDir = new Vector3d(1.0, 0.0, 0.0);
    private boolean hasExplicitTravelDir;
    @Nullable
    private UUID trackedLeadTrainId;
    private final Vector3d obsBodyPos = new Vector3d();
    private boolean hasObsBodyPos;
    private final BoundingBox3d lastOccupiedWorldBox = new BoundingBox3d();
    private boolean hasOccupiedWorldBox;
    @Nullable
    private RailCarriage lastLeadCarriage;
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

    public double tailS() {
        return tailS;
    }

    public double noseOverhang() {
        return noseOverhang;
    }

    public int lastTravelSign() {
        return lastTravelSign;
    }

    public int flipTravelSign() {
        this.lastTravelSign = -this.lastTravelSign;
        if (this.travelDir.lengthSquared() > 1.0e-9) {
            this.travelDir.negate();
        }
        this.hasExplicitTravelDir = true;
        return this.lastTravelSign;
    }

    public void setTravelSign(int sign) {
        int nextSign = sign >= 0 ? 1 : -1;
        if (nextSign != this.lastTravelSign && this.travelDir.lengthSquared() > 1.0e-9) {
            this.travelDir.negate();
        }
        this.lastTravelSign = nextSign;
        this.hasExplicitTravelDir = true;
    }

    @Nullable
    public UUID trackedLeadTrainId() {
        return trackedLeadTrainId;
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
    public RailCarriage leadCarriage() {
        return lastLeadCarriage;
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
        this.tailS -= shift;
        return shift;
    }

    /**
     * Multi-car consist cursor update (Phase 1 Stage 1A). Tracks the front nose of {@link TrainConsistSnapshot#leadCar()}
     * and computes {@link #tailS()} across the full coupled consist length. If ANY car in the consist is derailed or
     * trackless, marks the cursor derailed without re-projecting onto rails.
     */
    public void updateConsist(
            TrainConsistSnapshot consist,
            Vector3d consistRelVelWorld,
            double rawLeadDriverTargetBps,
            boolean allowStandstillDirectionSwitch
    ) {
        if (!consist.isMultiCar()) {
            TrainConsistSnapshot.CarSnapshot single = consist.leadCar();
            double signedSpeed = 0.0;
            if (!single.train().isTrackless()
                    && single.train().car() != null
                    && single.train().car().carriage() != null) {
                Vector3d tan = SableTrainDriver.railTangent(single.train().car());
                if (tan != null && tan.lengthSquared() > 1.0e-9) {
                    signedSpeed = consistRelVelWorld.dot(tan.normalize());
                } else {
                    signedSpeed = consistRelVelWorld.length();
                }
            } else {
                signedSpeed = consistRelVelWorld.length();
            }
            update(single.train(), single.subLevel(), signedSpeed, rawLeadDriverTargetBps, allowStandstillDirectionSwitch);
            this.trackedLeadTrainId = single.trainId();
            this.tailS = this.tipS - consist.consistLengthBlocks();
            return;
        }

        this.traversedEdgesSinceLastTick = List.of();
        TrainConsistSnapshot.CarSnapshot lead = consist.leadCar();
        TrainConsistSnapshot.CarSnapshot tail = consist.tailCar();
        SableTrain leadTrain = lead.train();
        ServerSubLevel leadSub = lead.subLevel();
        ResourceKey<Level> currentDim = consist.dimension();

        if (leadSub != null && !leadSub.isRemoved()) {
            this.lastOccupiedWorldBox.set(leadSub.boundingBox());
            this.hasOccupiedWorldBox = true;
            this.obsBodyPos.set(leadSub.logicalPose().position());
            this.hasObsBodyPos = true;
        }

        // Guardrail: if ANY car in the consist is derailed/trackless, NEVER re-project onto rails.
        if (consist.anyDerailed()) {
            this.derailed = true;
            if (this.dimension == null) {
                this.dimension = currentDim;
            }
            return;
        }

        SableTrain.Car car = leadTrain.car();
        if (car == null) {
            this.derailed = true;
            return;
        }
        RailCarriage carriage = car.carriage();
        this.lastLeadCarriage = carriage;
        if (carriage == null || !carriage.edgesValid()) {
            this.derailed = true;
            return;
        }
        TrackGraph currentGraph = carriage.graph();
        if (currentGraph == null) {
            this.derailed = true;
            return;
        }

        double speedMagBps = consistRelVelWorld.length();
        boolean isStopped = speedMagBps <= Phase0aConfig.stopSpeedThresholdBps();
        Vector3d railTan = SableTrainDriver.railTangent(car);
        if (railTan != null && railTan.lengthSquared() > 1.0e-9) {
            railTan.normalize();
            if (!isStopped) {
                double velAlongTan = consistRelVelWorld.dot(railTan);
                if (Math.abs(velAlongTan) > Phase0aConfig.stopSpeedThresholdBps() * 0.5) {
                    this.lastTravelSign = velAlongTan > 0.0 ? 1 : -1;
                }
            } else if (allowStandstillDirectionSwitch && Math.abs(rawLeadDriverTargetBps) > 0.05) {
                this.lastTravelSign = rawLeadDriverTargetBps > 0.0 ? 1 : -1;
            } else if (this.initialized || this.hasExplicitTravelDir) {
                // Preserve world-space travelDir seamlessly across lead-car swaps
                this.lastTravelSign = railTan.dot(this.travelDir) >= 0.0 ? 1 : -1;
            } else if (leadSub != null && tail.subLevel() != null) {
                // First initialization: orient travelDir from tail -> lead car
                Vector3d tailToLead = new Vector3d(leadSub.logicalPose().position())
                        .sub(tail.subLevel().logicalPose().position());
                if (tailToLead.lengthSquared() > 1.0e-4) {
                    this.lastTravelSign = tailToLead.dot(railTan) >= 0.0 ? 1 : -1;
                }
            }
            this.travelDir.set(railTan).mul(this.lastTravelSign);
        }

        TravellingPoint leading = carriage.leading();
        TravellingPoint trailing = carriage.trailing();

        // Standstill dead-end buffer check: probe ahead of leadCar vs opposite direction ahead of tailCar
        if (isStopped && allowStandstillDirectionSwitch && Math.abs(rawLeadDriverTargetBps) <= 0.05
                && railTan != null && railTan.lengthSquared() > 1.0e-9) {
            double margin = Phase0aConfig.marginM();
            double probeLimit = margin + 32.0;
            double fwdPhysical = measurePhysicalTrackAhead(currentGraph, leading, trailing, this.travelDir, probeLimit);
            if (fwdPhysical < margin + 1.0) {
                Vector3d oppDir = new Vector3d(this.travelDir).negate();
                double oppPhysical = 0.0;
                if (tail.train().car() != null && tail.train().car().carriage() != null
                        && tail.train().car().carriage().edgesValid()
                        && tail.train().car().carriage().graph() != null) {
                    RailCarriage tailCarriage = tail.train().car().carriage();
                    oppPhysical = measurePhysicalTrackAhead(
                            tailCarriage.graph(),
                            tailCarriage.leading(),
                            tailCarriage.trailing(),
                            oppDir,
                            probeLimit
                    );
                }
                if (oppPhysical > margin + 8.0 && oppPhysical > fwdPhysical + 8.0) {
                    this.lastTravelSign = -this.lastTravelSign;
                    this.travelDir.set(oppDir);
                    this.hasExplicitTravelDir = true;
                }
            }
        }

        boolean leadChanged = this.trackedLeadTrainId != null && !this.trackedLeadTrainId.equals(lead.trainId());
        this.trackedLeadTrainId = lead.trainId();

        TravellingPoint frontPoint = selectFrontPoint(currentGraph, leading, trailing, this.travelDir);
        if (frontPoint == null || frontPoint.edge == null || frontPoint.node1 == null || frontPoint.node2 == null) {
            this.derailed = true;
            return;
        }

        DirectedTrackEdge prevEdge = this.directedEdge;
        double prevS = this.s;
        ResourceKey<Level> prevDim = this.dimension;

        TrackEdge rawEdge = frontPoint.edge;
        double edgeLen = rawEdge.getLength();
        double rawPos = Math.max(0.0, Math.min(edgeLen, frontPoint.position));

        DirectedTrackEdge currentEdge;
        double currentS;

        Vec3 rawDir = rawEdge.getDirectionAt(rawPos);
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

        if (leadSub != null && !leadSub.isRemoved()) {
            Vec3 frontWorldPos = frontPoint.getPosition(currentGraph);
            double computedOverhang = computeNoseOverhang(leadSub.boundingBox(), frontWorldPos, this.travelDir);
            if (!this.initialized || leadChanged) {
                this.noseOverhang = computedOverhang;
            } else {
                this.noseOverhang = Math.max(this.noseOverhang, computedOverhang);
            }
        }

        if (!this.initialized || leadChanged || prevEdge == null || !currentDim.equals(prevDim)) {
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
        this.tailS = this.tipS - consist.consistLengthBlocks();

        if (this.noseOverhang > 1.0e-6) {
            TrackPosition nosePos = advanceAlongGraph(currentGraph, currentEdge, currentS, this.noseOverhang, carriage);
            this.noseEdge = nosePos.edge();
            this.noseS = nosePos.s();
        } else {
            this.noseEdge = currentEdge;
            this.noseS = currentS;
        }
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
        this.lastLeadCarriage = carriage;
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

        Vec3 rawDir = rawEdge.getDirectionAt(rawPos);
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
            TrackPosition nosePos = advanceAlongGraph(currentGraph, currentEdge, currentS, this.noseOverhang, carriage);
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
        Vec3 rawDir = rawEdge.getDirectionAt(rawPos);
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
     * Turnout-aware continuation edge resolver (Phase 1 Stage 1B, Spec v1.2 §4.2):
     * prefers any reserved/planned route in {@link RailCarriage#remainingPath()} before falling back
     * to the straightest valid continuation edge via {@link #findNextStraightEdge(TrackGraph, DirectedTrackEdge)}.
     */
    @Nullable
    public static DirectedTrackEdge findNextEdgeForConsist(
            TrackGraph graph,
            DirectedTrackEdge current,
            @Nullable RailCarriage carriage
    ) {
        Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(current.toNode());
        if (outgoing == null || outgoing.isEmpty()) {
            return null;
        }
        if (carriage != null) {
            List<Couple<TrackNode>> path = carriage.remainingPath();
            if (path != null && !path.isEmpty()) {
                for (Couple<TrackNode> step : path) {
                    if (step == null || step.getFirst() == null || step.getSecond() == null) {
                        continue;
                    }
                    if (step.getFirst().getLocation().equals(current.toLocation())) {
                        TrackEdge planned = outgoing.get(step.getSecond());
                        if (planned != null && !planned.isInterDimensional() && current.edge().canTravelTo(planned)) {
                            return new DirectedTrackEdge(planned);
                        }
                    }
                }
            }
        }
        return findNextStraightEdge(graph, current);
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
        return advanceAlongGraph(graph, startEdge, startS, distance, null);
    }

    /**
     * Advances {@code distance} blocks forward along {@code graph} from {@code (startEdge, startS)},
     * respecting planned turnout branches when {@code carriage} is supplied (B-19).
     */
    public static TrackPosition advanceAlongGraph(
            TrackGraph graph,
            DirectedTrackEdge startEdge,
            double startS,
            double distance,
            @Nullable RailCarriage carriage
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
            DirectedTrackEdge next = findNextEdgeForConsist(graph, edge, carriage);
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

    private record BfsEdgeStep(DirectedTrackEdge edge, int depth, double accDist, List<DirectedTrackEdge> path) {
    }

    /**
     * Turnout-aware bounded BFS from {@code startEdge} to {@code targetEdge} (B-19).
     * Explores both straight and diverging {@code canTravelTo} branches up to {@link #MAX_EDGE_HOPS_PER_TICK}
     * hops so diverging across a turnout never drops intermediate edges or misses transponders.
     */
    @Nullable
    private static EdgeTraversalResult traceForwardEdges(
            TrackGraph graph,
            DirectedTrackEdge startEdge,
            double startS,
            DirectedTrackEdge targetEdge,
            double targetS
    ) {
        double firstTail = Math.max(0.0, startEdge.length() - startS);
        Queue<BfsEdgeStep> queue = new ArrayDeque<>();
        Set<TrackEdge> visited = new HashSet<>();
        visited.add(startEdge.edge());
        queue.add(new BfsEdgeStep(startEdge, 0, firstTail, List.of()));

        while (!queue.isEmpty()) {
            BfsEdgeStep cur = queue.poll();
            if (cur.depth >= MAX_EDGE_HOPS_PER_TICK) {
                continue;
            }
            Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(cur.edge.toNode());
            if (outgoing == null || outgoing.isEmpty()) {
                continue;
            }
            for (TrackEdge candidate : outgoing.values()) {
                if (candidate == null || candidate.isInterDimensional()) {
                    continue;
                }
                if (candidate.node2.getLocation().equals(cur.edge.fromLocation())) {
                    continue;
                }
                if (!cur.edge.edge().canTravelTo(candidate)) {
                    continue;
                }
                if (!visited.add(candidate)) {
                    continue;
                }
                DirectedTrackEdge next = new DirectedTrackEdge(candidate);
                List<DirectedTrackEdge> nextPath = new ArrayList<>(cur.path.size() + 1);
                nextPath.addAll(cur.path);
                nextPath.add(next);
                if (next.equals(targetEdge)) {
                    return new EdgeTraversalResult(cur.accDist + Math.max(0.0, targetS), nextPath);
                }
                queue.add(new BfsEdgeStep(next, cur.depth + 1, cur.accDist + next.length(), nextPath));
            }
        }
        return null;
    }
}
