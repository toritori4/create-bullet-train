package com.example.bullettrain.track;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.network.SyncTrackCantPayload;
import com.example.bullettrain.network.UpdateTrackCantPayload;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

/**
 * Per-dimension {@link SavedData} storing continuous cant metadata ({@link CantEdgeConfig}) per canonical
 * {@link TrackEdgeKey} (Spec v1.2 §4.2, Phase 1 Stage 1B §4.1).
 *
 * <h3>1-Hop Boundary Continuity Rules</h3>
 * <ul>
 *   <li>Same-sign cant curve junction ({@code degree == 2}, non-intersection, {@code mode != ZERO}):
 *       {@code theta_boundary = (theta_mid(E) + theta_mid(E_adj)) / 2}.</li>
 *   <li>Straight, dead-end, opposite-sign S-curve, turnout ({@code degree >= 3}), diamond intersection
 *       ({@code edge.getEdgeData().hasIntersections()}), or {@code BoundaryMode.ZERO}:
 *       {@code theta_boundary = 0.0}.</li>
 *   <li>On placement, removal, or GUI edit, ONLY the 1-hop edges incident to the modified nodes are
 *       recalculated and incrementally synced via {@link SyncTrackCantPayload}.</li>
 * </ul>
 */
public final class HighSpeedTrackSavedData extends SavedData {
    private static final String DATA_NAME = "bullet_train_high_speed_track";
    private static final double ALIGN_DOT_THRESHOLD = 0.875;
    /** Maximum length of Create's single-TrackBlock junction bridge edge (1.0 ortho / sqrt(2) ~= 1.414 diag). */
    private static final double JUNCTION_BRIDGE_MAX_LEN = 2.0;

    private final Map<TrackEdgeKey, CantEdgeConfig> entries = new HashMap<>();
    private int lastOneHopRecalcEdgeCount;
    private long totalOneHopRecalcs;

    public static HighSpeedTrackSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                new Factory<>(HighSpeedTrackSavedData::new, HighSpeedTrackSavedData::load),
                DATA_NAME
        );
    }

    public static HighSpeedTrackSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        HighSpeedTrackSavedData data = new HighSpeedTrackSavedData();
        ListTag list = tag.getList("Edges", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entryTag = list.getCompound(i);
            if (!entryTag.contains("Key", Tag.TAG_COMPOUND) || !entryTag.contains("Cfg", Tag.TAG_COMPOUND)) {
                continue;
            }
            TrackEdgeKey key = TrackEdgeKey.fromNbt(entryTag.getCompound("Key"));
            CantEdgeConfig cfg = CantEdgeConfig.fromNbt(entryTag.getCompound("Cfg"));
            data.entries.put(key, cfg);
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Map.Entry<TrackEdgeKey, CantEdgeConfig> e : entries.entrySet()) {
            CompoundTag entryTag = new CompoundTag();
            entryTag.put("Key", e.getKey().toNbt());
            entryTag.put("Cfg", e.getValue().toNbt());
            list.add(entryTag);
        }
        tag.put("Edges", list);
        return tag;
    }

    @Nullable
    public CantEdgeConfig getConfig(TrackEdgeKey key) {
        return entries.get(key);
    }

    @Nullable
    public CantEdgeConfig getConfig(TrackEdge edge) {
        if (edge == null) {
            return null;
        }
        return entries.get(TrackEdgeKey.of(edge));
    }

    public Map<TrackEdgeKey, CantEdgeConfig> allEntries() {
        return Collections.unmodifiableMap(entries);
    }

    public int lastOneHopRecalcEdgeCount() {
        return lastOneHopRecalcEdgeCount;
    }

    public long totalOneHopRecalcs() {
        return totalOneHopRecalcs;
    }

    public void syncFullToPlayer(ServerLevel level, ServerPlayer player) {
        ModNetworking.sendToPlayer(
                player,
                new SyncTrackCantPayload(true, level.dimension().location(), new LinkedHashMap<>(entries))
        );
    }

    /**
     * Applies a GUI edit packet from {@code CantConfigScreen} on the server main thread, runs 1-hop boundary
     * recalculation, and broadcasts incremental updates to clients.
     */
    public int applyGuiUpdate(ServerLevel level, ServerPlayer player, UpdateTrackCantPayload payload) {
        if (payload == null || payload.edgeKey() == null) {
            return 0;
        }
        if (!payload.edgeKey().dimension().equals(level.dimension().location())) {
            return 0;
        }
        if (!Double.isFinite(payload.midCantRad()) || !Double.isFinite(payload.transitionLength())) {
            return 0;
        }
        TrackGraphEdgeMatch match = findEdgeInGraphs(payload.edgeKey());
        if (match == null) {
            CreateBulletTrain.LOGGER.debug("[Phase1B] UpdateTrackCantPayload ignored: edge {} not found in TrackGraph", payload.edgeKey().shortLabel());
            return 0;
        }
        if (player != null) {
            double maxReachSq = 96.0 * 96.0;
            var pPos = player.position();
            var n1 = match.edge.node1.getLocation().getLocation();
            var n2 = match.edge.node2.getLocation().getLocation();
            if (n1.distanceToSqr(pPos) > maxReachSq && n2.distanceToSqr(pPos) > maxReachSq) {
                return 0;
            }
        }
        return setEdgeCant(
                level,
                match.graph,
                match.edge,
                payload.midCantRad(),
                payload.transitionLength(),
                payload.boundaryMode(),
                payload.applyContinuousCurve(),
                payload.autoEquilibrium()
        );
    }

    /**
     * Configures cant on {@code targetEdge} (or its entire same-direction continuous curve when
     * {@code applyContinuousCurve == true}), recalculates strictly the 1-hop neighbor boundaries,
     * persists to SavedData, and broadcasts {@link SyncTrackCantPayload}.
     *
     * @return number of edges updated (including 1-hop boundary neighbors)
     */
    public int setEdgeCant(
            ServerLevel level,
            TrackGraph graph,
            TrackEdge targetEdge,
            double requestedMidCantRad,
            double requestedTransitionLength,
            CantEdgeConfig.BoundaryMode boundaryMode,
            boolean applyContinuousCurve,
            boolean autoEquilibrium
    ) {
        if (!Double.isFinite(requestedMidCantRad) || !Double.isFinite(requestedTransitionLength)) {
            return 0;
        }
        double maxCant = Phase1Config.cantMaxRad();
        double clampedLt = Mth.clamp(requestedTransitionLength, 2.0, 128.0);
        double clampedMid = Mth.clamp(requestedMidCantRad, -maxCant, maxCant);

        List<TrackEdge> targetEdges = applyContinuousCurve
                ? collectContinuousSameDirectionCurveEdges(graph, targetEdge)
                : List.of(canonicalEdge(graph, targetEdge));

        Set<TrackNode> affectedNodes = new HashSet<>();
        for (TrackEdge canonEdge : targetEdges) {
            TrackEdgeKey key = TrackEdgeKey.of(canonEdge);
            CantMath.EdgeCurvatureProfile curv = CantMath.analyzeEdgeCurvature(canonEdge);
            boolean hasIntersection = canonEdge.getEdgeData() != null && canonEdge.getEdgeData().hasIntersections();

            double midRad;
            if (hasIntersection || !canonEdge.isTurn()) {
                midRad = 0.0;
            } else if (autoEquilibrium) {
                midRad = CantMath.equilibriumCantRad(
                        curv.meanSignedCurvature(),
                        Phase1Config.cantDesignSpeedBps(),
                        maxCant
                );
            } else {
                // Keep sign consistent with each curve edge's own canonical curvature when batch-applying
                if (applyContinuousCurve && targetEdges.size() > 1 && Math.abs(curv.meanSignedCurvature()) > CantMath.CURVATURE_EPS) {
                    midRad = Math.copySign(Math.abs(clampedMid), curv.meanSignedCurvature());
                } else {
                    midRad = clampedMid;
                }
            }

            CantEdgeConfig prev = entries.get(key);
            double prevStart = prev != null ? prev.startCantRad() : 0.0;
            double prevEnd = prev != null ? prev.endCantRad() : 0.0;
            entries.put(key, new CantEdgeConfig(
                    prevStart,
                    midRad,
                    prevEnd,
                    clampedLt,
                    boundaryMode,
                    false,
                    false,
                    hasIntersection,
                    curv.sharpestAbsCurvature(),
                    curv.edgeLength()
            ));
            affectedNodes.add(canonEdge.node1);
            affectedNodes.add(canonEdge.node2);
        }

        return recalculateOneHopAroundNodes(level, graph, affectedNodes);
    }

    /**
     * Triggers 1-hop recalculation around a block position (called on {@code HighSpeedTrackBlock} placement,
     * removal, or {@code BezierConnection} add/remove).
     */
    public int recalculateAroundPos(ServerLevel level, BlockPos pos) {
        Map<TrackGraph, Set<TrackNode>> nodesByGraph = new LinkedHashMap<>();
        Vec3 center = Vec3.atCenterOf(pos);

        for (TrackGraph graph : Create.RAILWAYS.trackNetworks.values()) {
            for (TrackNodeLocation loc : graph.getNodes()) {
                if (!level.dimension().equals(loc.getDimension())) {
                    continue;
                }
                if (loc.getLocation().distanceToSqr(center) <= 4.0) {
                    TrackNode node = graph.locateNode(loc);
                    if (node != null) {
                        nodesByGraph.computeIfAbsent(graph, g -> new HashSet<>()).add(node);
                    }
                }
            }
        }
        if (nodesByGraph.isEmpty()) {
            // B-28: Even when the last track node at this position was deleted, still prune orphaned cant entries
            List<TrackEdgeKey> pruned = pruneMissingEdgesForDimension(level);
            if (!pruned.isEmpty()) {
                Map<TrackEdgeKey, CantEdgeConfig> removals = new LinkedHashMap<>();
                for (TrackEdgeKey removedKey : pruned) {
                    removals.put(removedKey, null);
                }
                setDirty();
                ModNetworking.sendToDimension(level, new SyncTrackCantPayload(false, null, removals));
            }
            return 0;
        }
        int totalUpdated = 0;
        for (Map.Entry<TrackGraph, Set<TrackNode>> entry : nodesByGraph.entrySet()) {
            totalUpdated += recalculateOneHopAroundNodes(level, entry.getKey(), entry.getValue());
        }
        return totalUpdated;
    }

    /**
     * Recomputes ONLY the 1-hop edges incident to {@code affectedNodes}, updates their boundary cant angles,
     * prunes deleted edges if needed, marks SavedData dirty, and broadcasts incremental {@link SyncTrackCantPayload}.
     */
    public int recalculateOneHopAroundNodes(ServerLevel level, TrackGraph graph, Set<TrackNode> affectedNodes) {
        if (affectedNodes.isEmpty()) {
            return 0;
        }

        // Collect strictly 1-hop incident canonical edges (plus transparent 1-block Create junction bridges)
        Map<TrackEdgeKey, TrackEdge> oneHopEdges = new LinkedHashMap<>();
        Set<TrackNode> expandedNodes = new HashSet<>(affectedNodes);
        for (TrackNode node : affectedNodes) {
            if (node == null) {
                continue;
            }
            Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(node);
            if (outgoing == null) {
                continue;
            }
            for (TrackEdge e : outgoing.values()) {
                if (e == null || e.isInterDimensional()) {
                    continue;
                }
                if (isJunctionBridgeEdge(graph, e)) {
                    expandedNodes.add(e.node2);
                }
            }
        }
        for (TrackNode node : expandedNodes) {
            if (node == null) {
                continue;
            }
            Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(node);
            if (outgoing == null) {
                continue;
            }
            for (TrackEdge e : outgoing.values()) {
                if (e == null || e.isInterDimensional()) {
                    continue;
                }
                TrackEdge canon = canonicalEdge(graph, e);
                oneHopEdges.putIfAbsent(TrackEdgeKey.of(canon), canon);
            }
        }

        Map<TrackEdgeKey, CantEdgeConfig> syncedUpdates = new LinkedHashMap<>();
        for (Map.Entry<TrackEdgeKey, TrackEdge> entry : oneHopEdges.entrySet()) {
            TrackEdgeKey key = entry.getKey();
            TrackEdge canon = entry.getValue();
            CantEdgeConfig computed = computeEdgeBoundaries(graph, key, canon);
            CantEdgeConfig prev = entries.get(key);
            if (!computed.isZeroCant() || computed.anyTurnoutOrIntersection() || prev != null) {
                entries.put(key, computed);
                syncedUpdates.put(key, computed);
            }
        }

        // Prune stale saved entries whose nodes no longer exist in any graph in this dimension
        List<TrackEdgeKey> pruned = pruneMissingEdgesForDimension(level);
        for (TrackEdgeKey removedKey : pruned) {
            syncedUpdates.put(removedKey, null);
        }

        this.lastOneHopRecalcEdgeCount = oneHopEdges.size();
        this.totalOneHopRecalcs++;

        if (!syncedUpdates.isEmpty()) {
            setDirty();
            ModNetworking.sendToDimension(
                    level,
                    new SyncTrackCantPayload(false, null, syncedUpdates)
            );
        }
        return oneHopEdges.size();
    }

    /**
     * Recomputes boundaries for every edge stored in this SavedData (used by debug build commands).
     */
    public int recalculateAllStored(ServerLevel level, TrackGraph graph) {
        Set<TrackNode> nodes = new HashSet<>();
        for (TrackNodeLocation loc : graph.getNodes()) {
            if (level.dimension().equals(loc.getDimension())) {
                TrackNode n = graph.locateNode(loc);
                if (n != null) {
                    nodes.add(n);
                }
            }
        }
        return recalculateOneHopAroundNodes(level, graph, nodes);
    }

    private CantEdgeConfig computeEdgeBoundaries(TrackGraph graph, TrackEdgeKey key, TrackEdge canonEdge) {
        CantEdgeConfig existing = entries.get(key);
        CantMath.EdgeCurvatureProfile curv = CantMath.analyzeEdgeCurvature(canonEdge);
        Map<TrackNode, TrackEdge> degA = graph.getConnectionsFrom(canonEdge.node1);
        Map<TrackNode, TrackEdge> degB = graph.getConnectionsFrom(canonEdge.node2);
        boolean turnoutA = degA != null && degA.size() >= 3;
        boolean turnoutB = degB != null && degB.size() >= 3;
        boolean hasIntersection = canonEdge.getEdgeData() != null && canonEdge.getEdgeData().hasIntersections();

        double rawMid = existing != null ? existing.midCantRad() : 0.0;
        double lt = existing != null ? existing.transitionLength() : Phase1Config.cantDefaultTransitionLength();
        CantEdgeConfig.BoundaryMode mode = existing != null ? existing.boundaryMode() : CantEdgeConfig.BoundaryMode.AUTO;

        // Intersections always have 0 cant
        if (hasIntersection) {
            return new CantEdgeConfig(0.0, 0.0, 0.0, lt, mode, turnoutA, turnoutB, true, curv.sharpestAbsCurvature(), curv.edgeLength());
        }

        // Single-TrackBlock junction bridge between two degree-2 same-direction canted curves:
        // smoothly bridges (theta_in + theta_out) / 2 across the 1-block TrackBlock with zero dip to 0 deg!
        if (isJunctionBridgeEdge(graph, canonEdge) && !turnoutA && !turnoutB) {
            double bridgedCant = computeJunctionBridgeCant(graph, canonEdge);
            if (Math.abs(bridgedCant) > 1.0e-5) {
                return new CantEdgeConfig(
                        bridgedCant,
                        bridgedCant,
                        bridgedCant,
                        lt,
                        CantEdgeConfig.BoundaryMode.AUTO,
                        false,
                        false,
                        false,
                        0.0,
                        curv.edgeLength()
                );
            }
            return new CantEdgeConfig(0.0, 0.0, 0.0, lt, mode, false, false, false, 0.0, curv.edgeLength());
        }

        double midCant = !canonEdge.isTurn() ? 0.0 : rawMid;

        double startCant = 0.0;
        double endCant = 0.0;

        if (mode != CantEdgeConfig.BoundaryMode.ZERO && Math.abs(midCant) > 1.0e-5) {
            if (!turnoutA) {
                startCant = computeBoundaryAtNodeA(graph, canonEdge, midCant);
            }
            if (!turnoutB) {
                endCant = computeBoundaryAtNodeB(graph, canonEdge, midCant);
            }
        }

        return new CantEdgeConfig(
                startCant,
                midCant,
                endCant,
                lt,
                mode,
                turnoutA,
                turnoutB,
                false,
                curv.sharpestAbsCurvature(),
                curv.edgeLength()
        );
    }

    /**
     * Returns {@code true} if {@code edge} is a single-block straight junction bridge created by Create
     * between two consecutive {@code BezierConnection}s sharing a TrackBlock (degree 2 at both endpoints,
     * straight, length {@code <= 2.0 b}).
     */
    private static boolean isJunctionBridgeEdge(TrackGraph graph, TrackEdge edge) {
        if (edge == null || edge.isTurn() || edge.isInterDimensional() || edge.getLength() > JUNCTION_BRIDGE_MAX_LEN) {
            return false;
        }
        Map<TrackNode, TrackEdge> c1 = graph.getConnectionsFrom(edge.node1);
        Map<TrackNode, TrackEdge> c2 = graph.getConnectionsFrom(edge.node2);
        return c1 != null && c1.size() == 2 && c2 != null && c2.size() == 2;
    }

    /**
     * Computes constant cant angle across a 1-block junction bridge {@code canonEdge (A -> B)} linking two
     * same-direction canted curves entering {@code A} and leaving {@code B}.
     */
    private double computeJunctionBridgeCant(TrackGraph graph, TrackEdge bridgeCanon) {
        TrackEdge enteringA = findIncomingUniqueDegree2(graph, bridgeCanon);
        TrackEdge leavingB = findUniqueDegree2Continuation(graph, bridgeCanon);
        if (enteringA == null || leavingB == null || !enteringA.isTurn() || !leavingB.isTurn()) {
            return 0.0;
        }
        if ((enteringA.getEdgeData() != null && enteringA.getEdgeData().hasIntersections())
                || (leavingB.getEdgeData() != null && leavingB.getEdgeData().hasIntersections())) {
            return 0.0;
        }
        CantEdgeConfig cfgIn = entries.get(TrackEdgeKey.of(enteringA));
        CantEdgeConfig cfgOut = entries.get(TrackEdgeKey.of(leavingB));
        if (cfgIn == null || cfgOut == null
                || cfgIn.boundaryMode() == CantEdgeConfig.BoundaryMode.ZERO
                || cfgOut.boundaryMode() == CantEdgeConfig.BoundaryMode.ZERO) {
            return 0.0;
        }
        double thetaIn = TrackEdgeKey.isCanonicalDirection(enteringA) ? cfgIn.midCantRad() : -cfgIn.midCantRad();
        double thetaOut = TrackEdgeKey.isCanonicalDirection(leavingB) ? cfgOut.midCantRad() : -cfgOut.midCantRad();
        if (thetaIn * thetaOut > 0.0) {
            return 0.5 * (thetaIn + thetaOut);
        }
        return 0.0;
    }

    @Nullable
    private static TrackEdge findIncomingUniqueDegree2(TrackGraph graph, TrackEdge leavingEdge) {
        Map<TrackNode, TrackEdge> fromA = graph.getConnectionsFrom(leavingEdge.node1);
        if (fromA == null || fromA.size() != 2) {
            return null;
        }
        Vec3 departDir = leavingEdge.getDirection(true);
        for (TrackEdge outFromA : fromA.values()) {
            if (outFromA == null || outFromA.isInterDimensional() || outFromA.node2.equals(leavingEdge.node2)) {
                continue;
            }
            TrackEdge incoming = findReverse(graph, outFromA);
            if (incoming == null || !incoming.canTravelTo(leavingEdge)) {
                continue;
            }
            // TrackEdge#getDirection(false) already points forward into node2 (pos(1.0) - pos(0.75))
            Vec3 incomingEndDir = incoming.getDirection(false);
            if (incomingEndDir.dot(departDir) >= ALIGN_DOT_THRESHOLD) {
                return incoming;
            }
        }
        return null;
    }

    /**
     * Boundary at {@code canonEdge.node1}: finds the unique continuation edge entering {@code node1}
     * (transparently stepping across a 1-block Create junction bridge if present).
     */
    private double computeBoundaryAtNodeA(TrackGraph graph, TrackEdge canonEdge, double canonMidCant) {
        TrackEdge incoming = findIncomingUniqueDegree2(graph, canonEdge);
        if (incoming == null) {
            return 0.0;
        }
        if (isJunctionBridgeEdge(graph, incoming)) {
            incoming = findIncomingUniqueDegree2(graph, incoming);
            if (incoming == null) {
                return 0.0;
            }
        }
        if (incoming.getEdgeData() != null && incoming.getEdgeData().hasIntersections()) {
            return 0.0;
        }
        CantEdgeConfig adjCfg = entries.get(TrackEdgeKey.of(incoming));
        if (adjCfg == null || adjCfg.boundaryMode() == CantEdgeConfig.BoundaryMode.ZERO) {
            return 0.0;
        }
        double adjMidDirectedIntoA = TrackEdgeKey.isCanonicalDirection(incoming)
                ? adjCfg.midCantRad()
                : -adjCfg.midCantRad();
        if (adjMidDirectedIntoA * canonMidCant > 0.0) {
            return 0.5 * (adjMidDirectedIntoA + canonMidCant);
        }
        return 0.0;
    }

    /**
     * Boundary at {@code canonEdge.node2}: finds the unique continuation edge leaving {@code node2}
     * (transparently stepping across a 1-block Create junction bridge if present).
     */
    private double computeBoundaryAtNodeB(TrackGraph graph, TrackEdge canonEdge, double canonMidCant) {
        TrackEdge outgoing = findUniqueDegree2Continuation(graph, canonEdge);
        if (outgoing == null) {
            return 0.0;
        }
        if (isJunctionBridgeEdge(graph, outgoing)) {
            outgoing = findUniqueDegree2Continuation(graph, outgoing);
            if (outgoing == null) {
                return 0.0;
            }
        }
        if (outgoing.getEdgeData() != null && outgoing.getEdgeData().hasIntersections()) {
            return 0.0;
        }
        CantEdgeConfig adjCfg = entries.get(TrackEdgeKey.of(outgoing));
        if (adjCfg == null || adjCfg.boundaryMode() == CantEdgeConfig.BoundaryMode.ZERO) {
            return 0.0;
        }
        double adjMidDirectedOutOfB = TrackEdgeKey.isCanonicalDirection(outgoing)
                ? adjCfg.midCantRad()
                : -adjCfg.midCantRad();
        if (canonMidCant * adjMidDirectedOutOfB > 0.0) {
            return 0.5 * (canonMidCant + adjMidDirectedOutOfB);
        }
        return 0.0;
    }

    /**
     * Collects all contiguous curved {@link TrackEdge}s curving in the same turn direction around {@code seedEdge},
     * stopping at straights, S-curve reversals, dead-ends, turnouts ({@code degree >= 3}), or intersections.
     */
    public static List<TrackEdge> collectContinuousSameDirectionCurveEdges(TrackGraph graph, TrackEdge seedEdge) {
        TrackEdge seedCanon = canonicalEdge(graph, seedEdge);
        CantMath.EdgeCurvatureProfile seedCurv = CantMath.analyzeEdgeCurvature(seedCanon);
        if (!seedCanon.isTurn() || Math.abs(seedCurv.meanSignedCurvature()) <= CantMath.CURVATURE_EPS) {
            return List.of(seedCanon);
        }

        List<TrackEdge> result = new ArrayList<>();
        Set<TrackEdgeKey> visited = new HashSet<>();
        Deque<TrackEdge> queue = new ArrayDeque<>();

        TrackEdgeKey seedKey = TrackEdgeKey.of(seedCanon);
        visited.add(seedKey);
        queue.add(seedCanon);
        result.add(seedCanon);

        while (!queue.isEmpty() && result.size() < 64) {
            TrackEdge cur = queue.poll();
            double curSign = Math.signum(CantMath.analyzeEdgeCurvature(cur).meanSignedCurvature());

            // Walk forward out of cur.node2 (transparently stepping across 1-block Create junction bridges)
            TrackEdge nextFwd = findUniqueDegree2Continuation(graph, cur);
            if (isJunctionBridgeEdge(graph, nextFwd)) {
                nextFwd = findUniqueDegree2Continuation(graph, nextFwd);
            }
            if (nextFwd != null && nextFwd.isTurn() && (nextFwd.getEdgeData() == null || !nextFwd.getEdgeData().hasIntersections())) {
                double nextSign = Math.signum(CantMath.analyzeEdgeCurvature(nextFwd).meanSignedCurvature());
                if (nextSign * curSign > 0.0) {
                    TrackEdge nextCanon = canonicalEdge(graph, nextFwd);
                    if (visited.add(TrackEdgeKey.of(nextCanon))) {
                        result.add(nextCanon);
                        queue.add(nextCanon);
                    }
                }
            }

            // Walk backward out of cur.node1 (transparently stepping across 1-block Create junction bridges)
            TrackEdge curRev = findReverse(graph, cur);
            if (curRev != null) {
                double curRevSign = Math.signum(CantMath.analyzeEdgeCurvature(curRev).meanSignedCurvature());
                TrackEdge nextBack = findUniqueDegree2Continuation(graph, curRev);
                if (isJunctionBridgeEdge(graph, nextBack)) {
                    nextBack = findUniqueDegree2Continuation(graph, nextBack);
                }
                if (nextBack != null && nextBack.isTurn() && (nextBack.getEdgeData() == null || !nextBack.getEdgeData().hasIntersections())) {
                    double backSign = Math.signum(CantMath.analyzeEdgeCurvature(nextBack).meanSignedCurvature());
                    if (backSign * curRevSign > 0.0) {
                        TrackEdge backCanon = canonicalEdge(graph, nextBack);
                        if (visited.add(TrackEdgeKey.of(backCanon))) {
                            result.add(backCanon);
                            queue.add(backCanon);
                        }
                    }
                }
            }
        }
        return result;
    }

    @Nullable
    private static TrackEdge findUniqueDegree2Continuation(TrackGraph graph, TrackEdge enteringEdge) {
        Map<TrackNode, TrackEdge> out = graph.getConnectionsFrom(enteringEdge.node2);
        if (out == null || out.size() != 2) {
            return null;
        }
        // TrackEdge#getDirection(false) already points forward into node2 (pos(1.0) - pos(0.75))
        Vec3 arriveDir = enteringEdge.getDirection(false);
        for (TrackEdge cand : out.values()) {
            if (cand == null || cand.isInterDimensional() || cand.node2.equals(enteringEdge.node1)) {
                continue;
            }
            if (!enteringEdge.canTravelTo(cand)) {
                continue;
            }
            if (arriveDir.dot(cand.getDirection(true)) >= ALIGN_DOT_THRESHOLD) {
                return cand;
            }
        }
        return null;
    }

    public static TrackEdge canonicalEdge(TrackGraph graph, TrackEdge edge) {
        if (TrackEdgeKey.isCanonicalDirection(edge)) {
            return edge;
        }
        TrackEdge rev = findReverse(graph, edge);
        return rev != null ? rev : edge;
    }

    @Nullable
    public static TrackEdge findReverse(TrackGraph graph, TrackEdge edge) {
        Map<TrackNode, TrackEdge> from2 = graph.getConnectionsFrom(edge.node2);
        return from2 != null ? from2.get(edge.node1) : null;
    }

    public record TrackGraphEdgeMatch(TrackGraph graph, TrackEdge edge) {
    }

    @Nullable
    public static TrackGraphEdgeMatch findEdgeInGraphs(TrackEdgeKey key) {
        for (TrackGraph graph : Create.RAILWAYS.trackNetworks.values()) {
            for (TrackNodeLocation loc : graph.getNodes()) {
                if (loc.getDimension() == null || !loc.getDimension().location().equals(key.dimension())) {
                    continue;
                }
                if (!key.matchesNodeA(loc)) {
                    continue;
                }
                TrackNode nodeA = graph.locateNode(loc);
                if (nodeA == null) {
                    continue;
                }
                Map<TrackNode, TrackEdge> out = graph.getConnectionsFrom(nodeA);
                if (out == null) {
                    continue;
                }
                for (TrackEdge edge : out.values()) {
                    if (edge != null && key.matchesNodeB(edge.node2.getLocation())) {
                        return new TrackGraphEdgeMatch(graph, edge);
                    }
                }
            }
        }
        return null;
    }

    private List<TrackEdgeKey> pruneMissingEdgesForDimension(ServerLevel level) {
        List<TrackEdgeKey> missing = new ArrayList<>();
        var dimId = level.dimension().location();
        for (TrackEdgeKey key : entries.keySet()) {
            if (!key.dimension().equals(dimId)) {
                continue;
            }
            if (findEdgeInGraphs(key) == null) {
                missing.add(key);
            }
        }
        for (TrackEdgeKey k : missing) {
            entries.remove(k);
        }
        return missing;
    }
}
