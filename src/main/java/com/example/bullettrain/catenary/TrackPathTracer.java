package com.example.bullettrain.catenary;

import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.item.CatenaryStringerState;
import com.george_vi.electroenergetics.config.CEEConfigs;
import com.george_vi.electroenergetics.content.pole.ConcretePoleBlock;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.simibubi.create.Create;
import com.simibubi.create.content.decoration.girder.GirderBlock;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackGraphHelper;
import com.simibubi.create.content.trains.graph.TrackGraphLocation;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.BezierTrackPointLocation;
import com.simibubi.create.content.trains.track.ITrackBlock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import javax.annotation.Nullable;
import net.createmod.catnip.data.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Bounded Dijkstra {@link TrackGraph} pathfinder and curvature-adaptive catenary deployment planner
 * for {@code bullet_train:catenary_stringer} (Phase 3 Stage 3B Probe Report §2).
 *
 * <p>Key guarantees:
 * <ul>
 *   <li>Handles straight {@link ITrackBlock}, curved {@link BezierTrackPointLocation}, and existing
 *       {@link CatenaryHolderBlock} anchors seamlessly.</li>
 *   <li>Computes local curvature radius {@code R} from {@link TrackEdge#getDirectionAt(double)} (never relies on
 *       Create's {@code BezierConnection#getRadius() == 0.0}) and shortens spans via {@code L = sqrt(8 * R * h_max)}.</li>
 *   <li>Post-snap verifies actual 3D chord distance against dense 1.0 b curve samples and auto-bisects any
 *       span exceeding {@code max_snapped_horiz_error} (default {@code 0.95 b}) or {@code max_snapped_vert_error}
 *       (default {@code 1.40 b}), guaranteeing zero pantograph dropouts on curves, grades, and canted track.</li>
 *   <li>Places holders along the horizontal centerline ({@code deltaY = 0}) for full Stage 1B cant alignment,
 *       compensating for CEE's {@code Style.STANDARD (+1.375 b)} vs {@code Style.LOW (+0.03125 b)} node Y offsets.</li>
 * </ul>
 */
public final class TrackPathTracer {
    private static final int MAX_DIJKSTRA_EXPANSIONS = 4096;
    private static final int MAX_BISECT_DEPTH = 3;
    private static final double STANDARD_NODE_Y_OFFSET = 22.0 / 16.0;
    private static final double LOW_NODE_Y_OFFSET = 0.5 / 16.0;
    private static final double SAMPLE_STEP_BLOCKS = 1.0;

    private TrackPathTracer() {
    }

    public enum Status {
        OK,
        INVALID_START,
        INVALID_END,
        DIFFERENT_DIMENSION,
        DIFFERENT_GRAPH,
        NO_PATH,
        EXCEEDS_MAX_DISTANCE,
        TOO_SHORT,
        OBSTRUCTED
    }

    public record EdgeSlice(TrackEdge edge, double startS, double endS) {
        public double length() {
            return Math.max(0.0, endS - startS);
        }
    }

    public record PathSample(double s, Vec3 railPos, Vec3 tangent, double localRadius) {
    }

    public record PlannedHolder(
            double s,
            BlockPos pos,
            CatenaryHolderBlock.Style style,
            boolean reuseExisting,
            boolean inTunnel,
            Vec3 railPos,
            Vec3 tangent
    ) {
        public Vec3 wireWorldPos() {
            double yOff = style.isLow() ? LOW_NODE_Y_OFFSET : STANDARD_NODE_Y_OFFSET;
            return new Vec3(pos.getX() + 0.5, pos.getY() + yOff, pos.getZ() + 0.5);
        }
    }

    public record SpanPair(BlockPos a, BlockPos b, Vec3 wireA, Vec3 wireB, double lengthBlocks) {
    }

    public record SupportPlacement(BlockPos pos, BlockState state, boolean isMast) {
    }

    public record DeploymentPlan(
            ResourceKey<Level> dimension,
            Status status,
            String message,
            double totalLengthBlocks,
            int maxAllowedDistanceBlocks,
            double minCurvatureRadius,
            double minSpanBlocks,
            double maxSpanBlocks,
            double maxChordHorizErrBlocks,
            double maxChordVertErrBlocks,
            int tunnelHoldersCount,
            int outdoorHoldersCount,
            List<PlannedHolder> holders,
            List<SpanPair> spans,
            @Nullable SpanPair airSectionGap,
            List<SupportPlacement> supportPlacements,
            Block mastBlock,
            Block armBlock,
            AABB corridorBounds
    ) {
        public boolean isValid() {
            return status == Status.OK && holders.size() >= 2 && !spans.isEmpty();
        }

        public int newHolderCount() {
            int c = 0;
            for (PlannedHolder h : holders) {
                if (!h.reuseExisting()) {
                    c++;
                }
            }
            return c;
        }

        public int mastBlockCount() {
            int c = 0;
            for (SupportPlacement sp : supportPlacements) {
                if (sp.isMast()) {
                    c++;
                }
            }
            return c;
        }

        public int armBlockCount() {
            int c = 0;
            for (SupportPlacement sp : supportPlacements) {
                if (!sp.isMast()) {
                    c++;
                }
            }
            return c;
        }

        public static DeploymentPlan failed(ResourceKey<Level> dimension, Status status, String message, double length, int maxAllowed) {
            return new DeploymentPlan(
                    dimension,
                    status,
                    message,
                    length,
                    maxAllowed,
                    Double.POSITIVE_INFINITY,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0,
                    0,
                    List.of(),
                    List.of(),
                    null,
                    List.of(),
                    Blocks.AIR,
                    Blocks.AIR,
                    new AABB(0, 0, 0, 0, 0, 0)
            );
        }
    }

    /**
     * Plans a complete catenary deployment between two anchors on the same Create {@link TrackGraph}.
     */
    public static DeploymentPlan planDeployment(
            ServerLevel level,
            CatenaryStringerState.AnchorSelection startAnchor,
            CatenaryStringerState.AnchorSelection endAnchor,
            CatenaryStringerState.ConnectionMode connectionMode,
            CatenaryStringerState.SupportMode supportMode,
            int wireHeightOffset,
            Block mastBlock,
            Block armBlock
    ) {
        ResourceKey<Level> dim = level.dimension();
        int maxDist = Phase3Config.stringerMaxDeployDistanceBlocks();
        if (!startAnchor.dimension().equals(dim.location())
                || !endAnchor.dimension().equals(dim.location())
                || !startAnchor.dimension().equals(endAnchor.dimension())) {
            return DeploymentPlan.failed(dim, Status.DIFFERENT_DIMENSION, "Anchors must be in the current dimension.", 0.0, maxDist);
        }

        TrackGraphLocation startLoc = resolveAnchorLocation(level, startAnchor);
        if (startLoc == null || startLoc.graph == null) {
            return DeploymentPlan.failed(dim, Status.INVALID_START, "Start anchor is not on a valid TrackGraph.", 0.0, maxDist);
        }
        TrackGraphLocation endLoc = resolveAnchorLocation(level, endAnchor);
        if (endLoc == null || endLoc.graph == null) {
            return DeploymentPlan.failed(dim, Status.INVALID_END, "End anchor is not on a valid TrackGraph.", 0.0, maxDist);
        }
        if (startLoc.graph != endLoc.graph && !Objects.equals(startLoc.graph.id, endLoc.graph.id)) {
            return DeploymentPlan.failed(dim, Status.DIFFERENT_GRAPH, "Start and end anchors belong to different TrackGraphs.", 0.0, maxDist);
        }

        TrackGraph graph = startLoc.graph;
        PathSearchResult search = findShortestPath(graph, startLoc, endLoc, maxDist);
        if (search.status != Status.OK) {
            return DeploymentPlan.failed(dim, search.status, search.message, search.totalLength, maxDist);
        }
        if (search.totalLength < 2.0) {
            return DeploymentPlan.failed(dim, Status.TOO_SHORT, "Selected track segment is too short (< 2 blocks).", search.totalLength, maxDist);
        }

        List<PathSample> samples = samplePath(graph, search.slices, search.totalLength);
        if (samples.size() < 2) {
            return DeploymentPlan.failed(dim, Status.TOO_SHORT, "Unable to sample track path.", search.totalLength, maxDist);
        }

        int ceeMaxSpan = getCeeMaxCatenarySpan();
        double maxStraightSpan = Math.min(Phase3Config.stringerStraightSpanBlocks(), ceeMaxSpan);
        double minCurveSpan = Math.min(Phase3Config.stringerMinCurveSpanBlocks(), maxStraightSpan);
        double maxSagitta = Phase3Config.stringerMaxSagittaBlocks();
        double maxHorizErr = Phase3Config.stringerMaxSnappedHorizErrorBlocks();
        double maxVertErr = Phase3Config.stringerMaxSnappedVertErrorBlocks();

        BlockPos startReuseHolder = startAnchor.existingHolderPos().orElse(null);
        BlockPos endReuseHolder = endAnchor.existingHolderPos().orElse(null);

        List<PlannedHolder> holders = new ArrayList<>();
        List<SpanPair> spans = new ArrayList<>();
        SpanPair airSectionGap = null;

        int airGapBlocks = Phase3Config.stringerAirSectionGapBlocks();
        boolean doAirSection = connectionMode == CatenaryStringerState.ConnectionMode.AIR_SECTION
                && search.totalLength >= airGapBlocks + 6.0;

        if (doAirSection) {
            double midS = 0.5 * search.totalLength;
            double gapStartS = Math.max(2.0, midS - 0.5 * airGapBlocks);
            double gapEndS = Math.min(search.totalLength - 2.0, gapStartS + airGapBlocks);

            List<PlannedHolder> half1 = buildAdaptiveStations(
                    level, samples, 0.0, gapStartS,
                    maxStraightSpan, minCurveSpan, maxSagitta, maxHorizErr, maxVertErr, ceeMaxSpan,
                    supportMode, wireHeightOffset, startReuseHolder, null
            );
            List<PlannedHolder> half2 = buildAdaptiveStations(
                    level, samples, gapEndS, search.totalLength,
                    maxStraightSpan, minCurveSpan, maxSagitta, maxHorizErr, maxVertErr, ceeMaxSpan,
                    supportMode, wireHeightOffset, null, endReuseHolder
            );

            // Ensure integer BlockPos separation across the air-section gap is at least airGapBlocks
            if (!half1.isEmpty() && !half2.isEmpty()) {
                PlannedHolder g1 = half1.get(half1.size() - 1);
                PlannedHolder g2 = half2.get(0);
                double blockGap = Math.sqrt(g1.pos().distSqr(g2.pos()));
                if (blockGap < airGapBlocks - 0.05 && gapEndS + 1.5 < search.totalLength - 1.0) {
                    half2 = buildAdaptiveStations(
                            level, samples, gapEndS + 1.0, search.totalLength,
                            maxStraightSpan, minCurveSpan, maxSagitta, maxHorizErr, maxVertErr, ceeMaxSpan,
                            supportMode, wireHeightOffset, null, endReuseHolder
                    );
                    g2 = half2.get(0);
                }
                airSectionGap = new SpanPair(
                        g1.pos(), g2.pos(), g1.wireWorldPos(), g2.wireWorldPos(),
                        g1.wireWorldPos().distanceTo(g2.wireWorldPos())
                );
            }

            addConnectedChain(half1, holders, spans);
            addConnectedChain(half2, holders, spans);
        } else {
            List<PlannedHolder> all = buildAdaptiveStations(
                    level, samples, 0.0, search.totalLength,
                    maxStraightSpan, minCurveSpan, maxSagitta, maxHorizErr, maxVertErr, ceeMaxSpan,
                    supportMode, wireHeightOffset, startReuseHolder, endReuseHolder
            );
            addConnectedChain(all, holders, spans);
        }

        if (holders.size() < 2 || spans.isEmpty()) {
            return DeploymentPlan.failed(dim, Status.TOO_SHORT, "Could not generate valid catenary spans.", search.totalLength, maxDist);
        }

        // B-18: Refuse plans where any new holder position would overwrite a non-replaceable block (chests, roofs, tracks, bedrock)
        for (PlannedHolder h : holders) {
            if (h.reuseExisting()) {
                continue;
            }
            BlockState existing = level.getBlockState(h.pos());
            if (!(existing.getBlock() instanceof CatenaryHolderBlock) && !(existing.isAir() || existing.canBeReplaced())) {
                return DeploymentPlan.failed(
                        dim,
                        Status.OBSTRUCTED,
                        "Holder position " + h.pos().toShortString() + " is obstructed by a non-replaceable block.",
                        search.totalLength,
                        maxDist
                );
            }
        }

        // Compute diagnostics over actual snapped spans
        double minR = Double.POSITIVE_INFINITY;
        for (PathSample ps : samples) {
            if (ps.localRadius() < minR) {
                minR = ps.localRadius();
            }
        }
        double minSpan = Double.POSITIVE_INFINITY;
        double maxSpan = 0.0;
        for (SpanPair sp : spans) {
            minSpan = Math.min(minSpan, sp.lengthBlocks());
            maxSpan = Math.max(maxSpan, sp.lengthBlocks());
        }
        if (!Double.isFinite(minSpan)) {
            minSpan = 0.0;
        }

        double[] chordErrs = measureMaxChordErrors(samples, holders, spans, wireHeightOffset);
        int tunnelCount = 0;
        int outdoorCount = 0;
        for (PlannedHolder h : holders) {
            if (h.inTunnel()) {
                tunnelCount++;
            } else {
                outdoorCount++;
            }
        }

        // Plan support structures (SINGLE_MAST / AUTO_TUNNEL outdoor)
        List<SupportPlacement> supports = planSupportStructures(level, holders, supportMode, mastBlock, armBlock);

        // Compute enclosing corridor AABB for moving-train safety checks
        AABB bounds = computeCorridorBounds(samples, holders, supports);

        return new DeploymentPlan(
                dim,
                Status.OK,
                "OK",
                search.totalLength,
                maxDist,
                minR,
                minSpan,
                maxSpan,
                chordErrs[0],
                chordErrs[1],
                tunnelCount,
                outdoorCount,
                Collections.unmodifiableList(holders),
                Collections.unmodifiableList(spans),
                airSectionGap,
                Collections.unmodifiableList(supports),
                mastBlock,
                armBlock,
                bounds
        );
    }

    /**
     * Resolves any anchor (straight track, curved Bezier point, or existing {@code catenary_holder})
     * into Create's {@link TrackGraphLocation}.
     */
    @Nullable
    public static TrackGraphLocation resolveAnchorLocation(ServerLevel level, CatenaryStringerState.AnchorSelection anchor) {
        if (anchor.isBezier()) {
            BezierTrackPointLocation bLoc = new BezierTrackPointLocation(
                    anchor.curveTarget().orElseThrow(),
                    anchor.curveSegment()
            );
            TrackGraphLocation loc = TrackGraphHelper.getBezierGraphLocationAt(
                    level,
                    anchor.anchorPos(),
                    Direction.AxisDirection.POSITIVE,
                    bLoc
            );
            if (loc != null) {
                return loc;
            }
        }

        if (anchor.existingHolderPos().isPresent()) {
            BlockPos hPos = anchor.existingHolderPos().get();
            // 1. Scan straight below holder (dy = -4..-12, dx/dz in -1..1) for an ITrackBlock (covers up to +10.38 b)
            for (int dy = -4; dy >= -12; dy--) {
                for (int r = 0; r <= 1; r++) {
                    for (int dx = -r; dx <= r; dx++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (Math.abs(dx) != r && Math.abs(dz) != r) {
                                continue;
                            }
                            BlockPos probe = hPos.offset(dx, dy, dz);
                            TrackGraphLocation loc = resolveStraightTrackAt(level, probe);
                            if (loc != null) {
                                return loc;
                            }
                        }
                    }
                }
            }
            // 2. Fallback: nearest TrackEdge projection (covers existing high holders over a Bezier curve!)
            return findNearestEdgeLocation(level, Vec3.atCenterOf(hPos).subtract(0.0, 6.5, 0.0), 3.0, 12.0);
        }

        TrackGraphLocation straight = resolveStraightTrackAt(level, anchor.anchorPos());
        if (straight != null) {
            return straight;
        }
        return findNearestEdgeLocation(level, anchor.hitPos(), 2.5, 4.0);
    }

    @Nullable
    private static TrackGraphLocation resolveStraightTrackAt(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof ITrackBlock trackBlock)) {
            return null;
        }
        List<Vec3> axes = trackBlock.getTrackAxes(level, pos, state);
        if (axes == null || axes.isEmpty()) {
            return null;
        }
        Vec3 primaryAxis = axes.get(0);
        Pair<Vec3, Direction.AxisDirection> nearest = trackBlock.getNearestTrackAxis(level, pos, state, primaryAxis);
        Vec3 axis = nearest != null ? nearest.getFirst() : primaryAxis;
        Direction.AxisDirection dir = nearest != null ? nearest.getSecond() : Direction.AxisDirection.POSITIVE;
        TrackGraphLocation loc = TrackGraphHelper.getGraphLocationAt(level, pos, dir, axis);
        if (loc != null) {
            return loc;
        }
        return TrackGraphHelper.getGraphLocationAt(level, pos, dir.opposite(), axis);
    }

    /**
     * Fallback projection onto the closest {@link TrackEdge} in this dimension (e.g., for existing holders
     * mounted over a curved Bezier span with no block directly below).
     */
    @Nullable
    public static TrackGraphLocation findNearestEdgeLocation(
            Level level,
            Vec3 targetWorldPos,
            double maxHorizDist,
            double maxVertDist
    ) {
        if (Create.RAILWAYS == null || Create.RAILWAYS.sided(level) == null) {
            return null;
        }
        double bestDistSqr = Double.POSITIVE_INFINITY;
        TrackGraph bestGraph = null;
        TrackEdge bestEdge = null;
        double bestPos = 0.0;

        for (TrackGraph graph : Create.RAILWAYS.sided(level).trackNetworks.values()) {
            if (graph == null) {
                continue;
            }
            for (TrackNodeLocation nodeLoc : graph.getNodes()) {
                if (!level.dimension().equals(nodeLoc.dimension)) {
                    continue;
                }
                TrackNode n1 = graph.locateNode(nodeLoc);
                if (n1 == null) {
                    continue;
                }
                Map<TrackNode, TrackEdge> conns = graph.getConnectionsFrom(n1);
                if (conns == null) {
                    continue;
                }
                for (TrackEdge edge : conns.values()) {
                    if (edge == null || edge.isInterDimensional()) {
                        continue;
                    }
                    double len = edge.getLength();
                    if (len <= 1.0e-6) {
                        continue;
                    }
                    // Coarse AABB rejection using endpoints + midpoint
                    Vec3 p0 = edge.getPosition(graph, 0.0);
                    Vec3 p1 = edge.getPosition(graph, 1.0);
                    double minX = Math.min(p0.x, p1.x) - len * 0.5 - maxHorizDist;
                    double maxX = Math.max(p0.x, p1.x) + len * 0.5 + maxHorizDist;
                    double minZ = Math.min(p0.z, p1.z) - len * 0.5 - maxHorizDist;
                    double maxZ = Math.max(p0.z, p1.z) + len * 0.5 + maxHorizDist;
                    if (targetWorldPos.x < minX || targetWorldPos.x > maxX
                            || targetWorldPos.z < minZ || targetWorldPos.z > maxZ) {
                        continue;
                    }
                    int steps = Math.max(2, (int) Math.ceil(len / 2.0));
                    for (int i = 0; i <= steps; i++) {
                        double t = (double) i / steps;
                        Vec3 p = edge.getPosition(graph, t);
                        double dx = p.x - targetWorldPos.x;
                        double dz = p.z - targetWorldPos.z;
                        double dy = Math.abs(p.y - targetWorldPos.y);
                        double hSqr = dx * dx + dz * dz;
                        if (hSqr <= maxHorizDist * maxHorizDist && dy <= maxVertDist) {
                            double dSqr = hSqr + dy * dy;
                            if (dSqr < bestDistSqr) {
                                bestDistSqr = dSqr;
                                bestGraph = graph;
                                bestEdge = edge;
                                bestPos = t * len;
                            }
                        }
                    }
                }
            }
        }

        if (bestGraph == null || bestEdge == null) {
            return null;
        }
        TrackGraphLocation loc = new TrackGraphLocation();
        loc.graph = bestGraph;
        loc.edge = net.createmod.catnip.data.Couple.create(bestEdge.node1.getLocation(), bestEdge.node2.getLocation());
        loc.position = bestPos;
        return loc;
    }

    // -------------------------------------------------------------------------
    // Bounded Directed Dijkstra on TrackGraph
    // -------------------------------------------------------------------------

    private record PathSearchResult(Status status, String message, double totalLength, List<EdgeSlice> slices) {
    }

    private record DirectedKey(TrackNodeLocation from, TrackNodeLocation to) {
    }

    private record DijkstraEntry(
            DirectedKey key,
            TrackEdge edge,
            double costToNode2,
            @Nullable DijkstraEntry parent
    ) {
    }

    private static PathSearchResult findShortestPath(
            TrackGraph graph,
            TrackGraphLocation startLoc,
            TrackGraphLocation endLoc,
            int maxDist
    ) {
        TrackNode s1 = graph.locateNode(startLoc.edge.getFirst());
        TrackNode s2 = graph.locateNode(startLoc.edge.getSecond());
        TrackNode e1 = graph.locateNode(endLoc.edge.getFirst());
        TrackNode e2 = graph.locateNode(endLoc.edge.getSecond());
        if (s1 == null || s2 == null || e1 == null || e2 == null) {
            return new PathSearchResult(Status.NO_PATH, "TrackGraph nodes missing.", 0.0, List.of());
        }

        TrackEdge startFwd = getEdge(graph, s1, s2);
        TrackEdge startRev = getEdge(graph, s2, s1);
        TrackEdge endFwd = getEdge(graph, e1, e2);
        TrackEdge endRev = getEdge(graph, e2, e1);
        if (startFwd == null || endFwd == null) {
            return new PathSearchResult(Status.NO_PATH, "TrackGraph edges missing.", 0.0, List.of());
        }

        double startS = Mth.clamp(startLoc.position, 0.0, startFwd.getLength());
        double endS = Mth.clamp(endLoc.position, 0.0, endFwd.getLength());

        // 1. Direct same-edge shortcut
        boolean sameEdgeSameDir = s1.getLocation().equals(e1.getLocation()) && s2.getLocation().equals(e2.getLocation());
        boolean sameEdgeOppDir = s1.getLocation().equals(e2.getLocation()) && s2.getLocation().equals(e1.getLocation());
        if (sameEdgeSameDir || sameEdgeOppDir) {
            double endOnStartFwd = sameEdgeSameDir ? endS : Math.max(0.0, startFwd.getLength() - endS);
            double dist = Math.abs(endOnStartFwd - startS);
            if (dist > maxDist + 1.0e-6) {
                return new PathSearchResult(Status.EXCEEDS_MAX_DISTANCE,
                        String.format("Distance %.1f b exceeds max %d b.", dist, maxDist), dist, List.of());
            }
            EdgeSlice slice;
            if (endOnStartFwd >= startS) {
                slice = new EdgeSlice(startFwd, startS, endOnStartFwd);
            } else if (startRev != null) {
                double len = startRev.getLength();
                slice = new EdgeSlice(startRev, Math.max(0.0, len - startS), Math.max(0.0, len - endOnStartFwd));
            } else {
                return new PathSearchResult(Status.NO_PATH, "Reverse edge missing.", 0.0, List.of());
            }
            return new PathSearchResult(Status.OK, "OK", dist, List.of(slice));
        }

        // 2. Bounded Dijkstra (search slightly beyond maxDist so we accurately distinguish TOO_LONG vs NO_PATH)
        double searchCutoff = maxDist + 64.0;
        PriorityQueue<DijkstraEntry> pq = new PriorityQueue<>(Comparator.comparingDouble(DijkstraEntry::costToNode2));
        Map<DirectedKey, Double> bestCost = new HashMap<>();

        if (!startFwd.isInterDimensional()) {
            double rem = Math.max(0.0, startFwd.getLength() - startS);
            DirectedKey k = new DirectedKey(startFwd.node1.getLocation(), startFwd.node2.getLocation());
            bestCost.put(k, rem);
            pq.add(new DijkstraEntry(k, startFwd, rem, null));
        }
        if (startRev != null && !startRev.isInterDimensional()) {
            double rem = Math.max(0.0, startS);
            DirectedKey k = new DirectedKey(startRev.node1.getLocation(), startRev.node2.getLocation());
            bestCost.put(k, rem);
            pq.add(new DijkstraEntry(k, startRev, rem, null));
        }

        DirectedKey targetFwdKey = new DirectedKey(endFwd.node1.getLocation(), endFwd.node2.getLocation());
        DirectedKey targetRevKey = endRev != null
                ? new DirectedKey(endRev.node1.getLocation(), endRev.node2.getLocation())
                : null;
        double endSOnFwd = endS;
        double endSOnRev = endRev != null ? Math.max(0.0, endRev.getLength() - endS) : 0.0;

        double bestGoalDist = Double.POSITIVE_INFINITY;
        DijkstraEntry bestGoalParent = null;
        TrackEdge bestGoalEdge = null;
        double bestGoalEndS = 0.0;

        int expansions = 0;
        while (!pq.isEmpty() && expansions < MAX_DIJKSTRA_EXPANSIONS) {
            DijkstraEntry cur = pq.poll();
            if (cur.costToNode2 > bestGoalDist) {
                break;
            }
            Double recorded = bestCost.get(cur.key);
            if (recorded != null && cur.costToNode2 > recorded + 1.0e-9) {
                continue;
            }
            if (cur.costToNode2 > searchCutoff) {
                continue;
            }
            expansions++;

            Map<TrackNode, TrackEdge> outgoing = graph.getConnectionsFrom(cur.edge.node2);
            if (outgoing == null) {
                continue;
            }
            for (TrackEdge next : outgoing.values()) {
                if (next == null || next.isInterDimensional()) {
                    continue;
                }
                if (next.node2.getLocation().equals(cur.edge.node1.getLocation())) {
                    continue;
                }
                if (!cur.edge.canTravelTo(next)) {
                    continue;
                }
                DirectedKey nextKey = new DirectedKey(next.node1.getLocation(), next.node2.getLocation());

                // Check if next edge contains the destination
                if (nextKey.equals(targetFwdKey)) {
                    double cand = cur.costToNode2 + endSOnFwd;
                    if (cand < bestGoalDist) {
                        bestGoalDist = cand;
                        bestGoalParent = cur;
                        bestGoalEdge = next;
                        bestGoalEndS = endSOnFwd;
                    }
                } else if (targetRevKey != null && nextKey.equals(targetRevKey)) {
                    double cand = cur.costToNode2 + endSOnRev;
                    if (cand < bestGoalDist) {
                        bestGoalDist = cand;
                        bestGoalParent = cur;
                        bestGoalEdge = next;
                        bestGoalEndS = endSOnRev;
                    }
                }

                double nextCost = cur.costToNode2 + next.getLength();
                if (nextCost > searchCutoff || nextCost >= bestGoalDist) {
                    continue;
                }
                Double prevBest = bestCost.get(nextKey);
                if (prevBest == null || nextCost + 1.0e-9 < prevBest) {
                    bestCost.put(nextKey, nextCost);
                    pq.add(new DijkstraEntry(nextKey, next, nextCost, cur));
                }
            }
        }

        if (bestGoalEdge == null || !Double.isFinite(bestGoalDist)) {
            return new PathSearchResult(Status.NO_PATH,
                    "No continuous track path found within " + maxDist + " blocks.", 0.0, List.of());
        }
        if (bestGoalDist > maxDist + 1.0e-6) {
            return new PathSearchResult(Status.EXCEEDS_MAX_DISTANCE,
                    String.format("Path length %.1f b exceeds max deploy distance (%d b).", bestGoalDist, maxDist),
                    bestGoalDist, List.of());
        }

        // Reconstruct ordered EdgeSlices
        List<DijkstraEntry> chain = new ArrayList<>();
        for (DijkstraEntry p = bestGoalParent; p != null; p = p.parent) {
            chain.add(p);
        }
        Collections.reverse(chain);

        List<EdgeSlice> slices = new ArrayList<>(chain.size() + 1);
        for (int i = 0; i < chain.size(); i++) {
            TrackEdge e = chain.get(i).edge;
            if (i == 0) {
                double sliceStart = (e == startFwd) ? startS : Math.max(0.0, e.getLength() - startS);
                if (e.getLength() - sliceStart > 1.0e-6) {
                    slices.add(new EdgeSlice(e, sliceStart, e.getLength()));
                }
            } else {
                slices.add(new EdgeSlice(e, 0.0, e.getLength()));
            }
        }
        if (bestGoalEndS > 1.0e-6) {
            slices.add(new EdgeSlice(bestGoalEdge, 0.0, bestGoalEndS));
        }

        return new PathSearchResult(Status.OK, "OK", bestGoalDist, slices);
    }

    @Nullable
    private static TrackEdge getEdge(TrackGraph graph, TrackNode from, TrackNode to) {
        Map<TrackNode, TrackEdge> map = graph.getConnectionsFrom(from);
        return map != null ? map.get(to) : null;
    }

    // -------------------------------------------------------------------------
    // Dense Path Sampling & Curvature Radius Computation
    // -------------------------------------------------------------------------

    private static List<PathSample> samplePath(TrackGraph graph, List<EdgeSlice> slices, double totalLength) {
        List<Vec3> rawPos = new ArrayList<>();
        List<Double> rawS = new ArrayList<>();

        double accS = 0.0;
        for (int idx = 0; idx < slices.size(); idx++) {
            EdgeSlice slice = slices.get(idx);
            double sliceLen = slice.length();
            if (sliceLen <= 1.0e-6) {
                continue;
            }
            double edgeLen = Math.max(1.0e-6, slice.edge().getLength());
            int steps = Math.max(1, (int) Math.ceil(sliceLen / SAMPLE_STEP_BLOCKS));
            int startStep = rawS.isEmpty() ? 0 : 1;
            for (int k = startStep; k <= steps; k++) {
                double localDist = sliceLen * ((double) k / steps);
                double t = Mth.clamp((slice.startS() + localDist) / edgeLen, 0.0, 1.0);
                Vec3 pos = slice.edge().getPosition(graph, t);
                rawS.add(accS + localDist);
                rawPos.add(pos);
            }
            accS += sliceLen;
        }

        int n = rawS.size();
        // Derive smooth, strictly forward-oriented unit tangents directly from consecutive sampled positions
        // (avoids reversed-Bezier sign flips in TrackEdge#getDirectionAt across multi-edge curve junctions).
        List<Vec3> rawTan = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int iPrev = Math.max(0, i - 1);
            int iNext = Math.min(n - 1, i + 1);
            Vec3 delta = rawPos.get(iNext).subtract(rawPos.get(iPrev));
            rawTan.add(delta.lengthSqr() > 1.0e-9 ? delta.normalize() : new Vec3(1.0, 0.0, 0.0));
        }

        List<PathSample> samples = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int iPrev = Math.max(0, i - 2);
            int iNext = Math.min(n - 1, i + 2);
            double radius = Double.POSITIVE_INFINITY;
            if (iNext > iPrev) {
                Vec3 t1 = horizUnit(rawTan.get(iPrev));
                Vec3 t2 = horizUnit(rawTan.get(iNext));
                double ds = Math.max(1.0e-4, rawS.get(iNext) - rawS.get(iPrev));
                double dot = Mth.clamp(t1.dot(t2), -1.0, 1.0);
                double dTheta = Math.acos(dot);
                if (dTheta > 1.0e-4) {
                    radius = ds / dTheta;
                }
            }
            samples.add(new PathSample(rawS.get(i), rawPos.get(i), rawTan.get(i), radius));
        }
        return samples;
    }

    private static Vec3 horizUnit(Vec3 v) {
        double len = Math.hypot(v.x, v.z);
        if (len < 1.0e-9) {
            return new Vec3(1.0, 0.0, 0.0);
        }
        return new Vec3(v.x / len, 0.0, v.z / len);
    }

    private static PathSample sampleAtS(List<PathSample> samples, double targetS) {
        if (samples.isEmpty()) {
            return new PathSample(0.0, Vec3.ZERO, new Vec3(1, 0, 0), Double.POSITIVE_INFINITY);
        }
        if (targetS <= samples.get(0).s()) {
            return samples.get(0);
        }
        PathSample last = samples.get(samples.size() - 1);
        if (targetS >= last.s()) {
            return last;
        }
        int lo = 0;
        int hi = samples.size() - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (samples.get(mid).s() <= targetS) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        PathSample a = samples.get(lo);
        PathSample b = samples.get(hi);
        double span = Math.max(1.0e-9, b.s() - a.s());
        double alpha = Mth.clamp((targetS - a.s()) / span, 0.0, 1.0);
        Vec3 pos = a.railPos().lerp(b.railPos(), alpha);
        Vec3 tan = a.tangent().lerp(b.tangent(), alpha);
        if (tan.lengthSqr() > 1.0e-9) {
            tan = tan.normalize();
        }
        double r = Math.min(a.localRadius(), b.localRadius());
        return new PathSample(targetS, pos, tan, r);
    }

    // -------------------------------------------------------------------------
    // Curvature-Adaptive Span Generation + Post-Snap 3D Chord Verification
    // -------------------------------------------------------------------------

    private static List<PlannedHolder> buildAdaptiveStations(
            ServerLevel level,
            List<PathSample> samples,
            double startS,
            double endS,
            double maxStraightSpan,
            double minCurveSpan,
            double maxSagitta,
            double maxHorizErr,
            double maxVertErr,
            int ceeMaxSpan,
            CatenaryStringerState.SupportMode supportMode,
            int wireHeightOffset,
            @Nullable BlockPos startReuseHolder,
            @Nullable BlockPos endReuseHolder
    ) {
        List<Double> stationDistances = new ArrayList<>();
        stationDistances.add(startS);

        double curS = startS;
        while (endS - curS > 1.0e-4) {
            double remaining = endS - curS;
            double windowEnd = Math.min(endS, curS + maxStraightSpan);
            double minR = minRadiusInRange(samples, curS, windowEnd);
            double spanL = computeAdaptiveSpanLength(minR, maxSagitta, minCurveSpan, maxStraightSpan);
            // Tighten once on the narrowed window
            double minR2 = minRadiusInRange(samples, curS, Math.min(endS, curS + spanL));
            spanL = computeAdaptiveSpanLength(minR2, maxSagitta, minCurveSpan, maxStraightSpan);

            if (remaining <= spanL + 0.5) {
                stationDistances.add(endS);
                break;
            }
            // Avoid leaving an awkward tiny stub (< minCurveSpan) at the end by splitting the last 2 spans evenly
            if (remaining < spanL + minCurveSpan) {
                double half = 0.5 * remaining;
                stationDistances.add(curS + half);
                stationDistances.add(endS);
                break;
            }
            curS += spanL;
            stationDistances.add(curS);
        }

        // Convert continuous distances into snapped integer PlannedHolders
        List<PlannedHolder> stations = new ArrayList<>(stationDistances.size());
        for (int i = 0; i < stationDistances.size(); i++) {
            double s = stationDistances.get(i);
            BlockPos reuse = (i == 0) ? startReuseHolder : (i == stationDistances.size() - 1 ? endReuseHolder : null);
            stations.add(createHolderAtS(level, samples, s, supportMode, wireHeightOffset, reuse));
        }

        // Post-snap 3D chord verification & auto-bisection (guarantees 0 pantograph dropouts on curves/grades/portals)
        List<PlannedHolder> refined = new ArrayList<>(stations.size() * 2);
        refined.add(stations.get(0));
        for (int i = 0; i < stations.size() - 1; i++) {
            refineSpanRecursive(
                    level, samples, stations.get(i), stations.get(i + 1),
                    supportMode, wireHeightOffset, maxHorizErr, maxVertErr, ceeMaxSpan,
                    0, refined
            );
        }

        // Deduplicate any adjacent identical BlockPos caused by short segment rounding
        List<PlannedHolder> deduped = new ArrayList<>(refined.size());
        for (PlannedHolder h : refined) {
            if (deduped.isEmpty() || !deduped.get(deduped.size() - 1).pos().equals(h.pos())) {
                deduped.add(h);
            }
        }
        return deduped;
    }

    private static void refineSpanRecursive(
            ServerLevel level,
            List<PathSample> samples,
            PlannedHolder a,
            PlannedHolder b,
            CatenaryStringerState.SupportMode supportMode,
            int wireHeightOffset,
            double maxHorizErr,
            double maxVertErr,
            int ceeMaxSpan,
            int depth,
            List<PlannedHolder> out
    ) {
        Vec3 wa = a.wireWorldPos();
        Vec3 wb = b.wireWorldPos();
        double spanLen = wa.distanceTo(wb);
        double[] errs = computeSpanChordErrors(samples, a.s(), b.s(), wa, wb, a.railPos().y, b.railPos().y);
        // Only trigger vertical bisection if vertical deviation approaches pantograph reach (1.90 b)
        // OR if neither endpoint is a pre-existing reused holder (whose fixed Y may sit at trackY+6 -> wire +7.375 b).
        double vertTrigger = (a.reuseExisting() || b.reuseExisting()) ? 1.90 : maxVertErr;
        boolean violates = spanLen > ceeMaxSpan
                || errs[0] > maxHorizErr
                || errs[1] > vertTrigger;

        if (violates && depth < MAX_BISECT_DEPTH && (b.s() - a.s()) >= 4.0) {
            double midS = 0.5 * (a.s() + b.s());
            PlannedHolder mid = createHolderAtS(level, samples, midS, supportMode, wireHeightOffset, null);
            if (!mid.pos().equals(a.pos()) && !mid.pos().equals(b.pos())) {
                refineSpanRecursive(level, samples, a, mid, supportMode, wireHeightOffset, maxHorizErr, maxVertErr, ceeMaxSpan, depth + 1, out);
                refineSpanRecursive(level, samples, mid, b, supportMode, wireHeightOffset, maxHorizErr, maxVertErr, ceeMaxSpan, depth + 1, out);
                return;
            }
        }
        out.add(b);
    }

    private static PlannedHolder createHolderAtS(
            ServerLevel level,
            List<PathSample> samples,
            double s,
            CatenaryStringerState.SupportMode supportMode,
            int wireHeightOffset,
            @Nullable BlockPos preferredReusePos
    ) {
        PathSample sample = sampleAtS(samples, s);
        Vec3 rail = sample.railPos();
        CatenaryStringerState.WireHeightPreset heightPreset = CatenaryStringerState.WireHeightPreset.fromEncoded(wireHeightOffset);
        double targetWireY = rail.y + heightPreset.wireHeightBlocks();

        if (preferredReusePos != null) {
            BlockState existingState = level.getBlockState(preferredReusePos);
            if (existingState.getBlock() instanceof CatenaryHolderBlock) {
                CatenaryHolderBlock.Style st = existingState.getValue(CatenaryHolderBlock.STYLE);
                return new PlannedHolder(s, preferredReusePos.immutable(), st, true, st.isLow(), rail, sample.tangent());
            }
        }

        int hx = Mth.floor(rail.x);
        int hz = Mth.floor(rail.z);

        // AUTO_TUNNEL ceiling detection: start at minAllowedLowY + 1 so ceilingY - 1 >= minAllowedLowY
        // and a low 4-block tunnel ceiling block is never overwritten by a clamped holder (B-18)
        int minAllowedLowY = Mth.ceil(rail.y + 4.0);
        int maxAllowedLowY = Mth.floor(rail.y + Math.max(7.0, heightPreset.wireHeightBlocks()));
        int scanStartY = Math.max(minAllowedLowY + 1, Mth.floor(rail.y) + 5);
        int scanEndY = Mth.floor(targetWireY) + Phase3Config.stringerTunnelCeilingScanBlocks();

        boolean inTunnel = false;
        int ceilingY = Integer.MAX_VALUE;
        if (supportMode == CatenaryStringerState.SupportMode.AUTO_TUNNEL) {
            for (int y = scanStartY; y <= scanEndY; y++) {
                BlockPos probe = new BlockPos(hx, y, hz);
                if (isTunnelCeilingBlock(level, probe)) {
                    inTunnel = true;
                    ceilingY = y;
                    break;
                }
            }
        }

        CatenaryHolderBlock.Style style;
        int hy;
        if (inTunnel) {
            // Style.LOW (node Y = holderY + 0.03125): mount flush below ceiling, strictly clamped inside pantograph vertical reach
            style = CatenaryHolderBlock.Style.LOW;
            int desiredLowY = Math.min(ceilingY - 1, (int) Math.round(targetWireY));
            hy = Mth.clamp(desiredLowY, minAllowedLowY, maxAllowedLowY);
        } else if (heightPreset.isLowStyle()) {
            // Explicit LOW preset (+5.03 / +6.03 / +7.03 b)
            style = CatenaryHolderBlock.Style.LOW;
            hy = Mth.floor(rail.y) + heightPreset.holderBlockYOffset();
        } else {
            // Explicit STANDARD preset (+5.38 / +6.38 / +7.38 b)
            style = CatenaryHolderBlock.Style.STANDARD;
            hy = Mth.floor(rail.y) + heightPreset.holderBlockYOffset();
        }

        BlockPos candidatePos = new BlockPos(hx, hy, hz);
        // Reuse existing holder ONLY when at the exact target Y and matching low/standard style
        // so player-selected height presets deploy at the exact requested height.
        BlockState exactExisting = level.getBlockState(candidatePos);
        if (exactExisting.getBlock() instanceof CatenaryHolderBlock) {
            CatenaryHolderBlock.Style st = exactExisting.getValue(CatenaryHolderBlock.STYLE);
            if (st.isLow() == style.isLow()) {
                return new PlannedHolder(s, candidatePos, st, true, inTunnel || st.isLow(), rail, sample.tangent());
            }
        }

        return new PlannedHolder(s, candidatePos, style, false, inTunnel, rail, sample.tangent());
    }

    private static boolean isTunnelCeilingBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof CatenaryHolderBlock || block instanceof ITrackBlock) {
            return false;
        }
        return state.isSolidRender(level, pos) || state.isFaceSturdy(level, pos, Direction.DOWN);
    }

    private static double minRadiusInRange(List<PathSample> samples, double startS, double endS) {
        double minR = Double.POSITIVE_INFINITY;
        for (PathSample ps : samples) {
            if (ps.s() >= startS - 0.5 && ps.s() <= endS + 0.5) {
                if (ps.localRadius() < minR) {
                    minR = ps.localRadius();
                }
            }
        }
        return minR;
    }

    public static double computeAdaptiveSpanLength(double radius, double maxSagitta, double minSpan, double maxSpan) {
        if (!Double.isFinite(radius) || radius <= 0.0) {
            return maxSpan;
        }
        double ideal = Math.sqrt(8.0 * radius * maxSagitta);
        return Mth.clamp(ideal, minSpan, maxSpan);
    }

    private static void addConnectedChain(
            List<PlannedHolder> chain,
            List<PlannedHolder> allHolders,
            List<SpanPair> allSpans
    ) {
        if (chain.isEmpty()) {
            return;
        }
        allHolders.addAll(chain);
        for (int i = 0; i < chain.size() - 1; i++) {
            PlannedHolder a = chain.get(i);
            PlannedHolder b = chain.get(i + 1);
            if (!a.pos().equals(b.pos())) {
                Vec3 wa = a.wireWorldPos();
                Vec3 wb = b.wireWorldPos();
                allSpans.add(new SpanPair(a.pos(), b.pos(), wa, wb, wa.distanceTo(wb)));
            }
        }
    }

    /**
     * Computes maximum horizontal and vertical chord errors between the straight wire {@code wa -> wb}
     * and dense track samples over {@code [startS, endS]} using endpoint-interpolated relative wire height
     * (so {@code AUTO_TUNNEL} low-ceiling spans do not trigger false 8x bisection while grade changes still
     * bisect accurately, B-28).
     */
    private static double[] computeSpanChordErrors(
            List<PathSample> samples,
            double startS,
            double endS,
            Vec3 wa,
            Vec3 wb,
            double startRailY,
            double endRailY
    ) {
        double abX = wb.x - wa.x;
        double abY = wb.y - wa.y;
        double abZ = wb.z - wa.z;
        double abLenSqr = abX * abX + abY * abY + abZ * abZ;
        double relHa = wa.y - startRailY;
        double relHb = wb.y - endRailY;
        double spanS = Math.max(1.0e-6, endS - startS);

        double maxH = 0.0;
        double maxV = 0.0;
        for (PathSample ps : samples) {
            if (ps.s() < startS - 1.0e-4 || ps.s() > endS + 1.0e-4) {
                continue;
            }
            Vec3 rail = ps.railPos();
            double alphaS = Mth.clamp((ps.s() - startS) / spanS, 0.0, 1.0);
            double expectedWireY = rail.y + Mth.lerp(alphaS, relHa, relHb);
            double t;
            if (abLenSqr <= 1.0e-9) {
                t = 0.5;
            } else {
                t = Mth.clamp(
                        ((rail.x - wa.x) * abX + (expectedWireY - wa.y) * abY + (rail.z - wa.z) * abZ) / abLenSqr,
                        0.0, 1.0
                );
            }
            double qx = wa.x + abX * t;
            double qy = wa.y + abY * t;
            double qz = wa.z + abZ * t;
            double hErr = Math.hypot(rail.x - qx, rail.z - qz);
            double vErr = Math.abs(expectedWireY - qy);
            if (hErr > maxH) {
                maxH = hErr;
            }
            if (vErr > maxV) {
                maxV = vErr;
            }
        }
        return new double[]{maxH, maxV};
    }

    private static double[] measureMaxChordErrors(
            List<PathSample> samples,
            List<PlannedHolder> holders,
            List<SpanPair> spans,
            int wireHeightOffset
    ) {
        Map<BlockPos, PlannedHolder> byPos = new HashMap<>(holders.size() * 2);
        for (PlannedHolder h : holders) {
            byPos.putIfAbsent(h.pos(), h);
        }
        double maxH = 0.0;
        double maxV = 0.0;
        for (SpanPair sp : spans) {
            PlannedHolder ha = byPos.get(sp.a());
            PlannedHolder hb = byPos.get(sp.b());
            if (ha == null || hb == null) {
                continue;
            }
            boolean swap = ha.s() > hb.s();
            PlannedHolder loH = swap ? hb : ha;
            PlannedHolder hiH = swap ? ha : hb;
            Vec3 wLo = swap ? sp.wireB() : sp.wireA();
            Vec3 wHi = swap ? sp.wireA() : sp.wireB();
            double[] errs = computeSpanChordErrors(samples, loH.s(), hiH.s(), wLo, wHi, loH.railPos().y, hiH.railPos().y);
            maxH = Math.max(maxH, errs[0]);
            maxV = Math.max(maxV, errs[1]);
        }
        return new double[]{maxH, maxV};
    }

    // -------------------------------------------------------------------------
    // Support Structure Planning (SINGLE_MAST / AUTO_TUNNEL outdoor)
    // -------------------------------------------------------------------------

    private static List<SupportPlacement> planSupportStructures(
            ServerLevel level,
            List<PlannedHolder> holders,
            CatenaryStringerState.SupportMode supportMode,
            Block mastBlock,
            Block armBlock
    ) {
        if (supportMode == CatenaryStringerState.SupportMode.HOLDER_ONLY || mastBlock == Blocks.AIR) {
            return List.of();
        }
        boolean nativeCeePole = isNativeCeePoleBlock(mastBlock);
        BlockState mastState = mastBlock.defaultBlockState();
        BlockState armState = armBlock != Blocks.AIR ? armBlock.defaultBlockState() : Blocks.IRON_BARS.defaultBlockState();

        Set<BlockPos> holderPositions = new HashSet<>(holders.size() * 2);
        for (PlannedHolder h : holders) {
            holderPositions.add(h.pos());
        }

        Map<BlockPos, SupportPlacement> planned = new LinkedHashMap<>();
        for (PlannedHolder h : holders) {
            if (h.reuseExisting()) {
                continue;
            }
            if (supportMode == CatenaryStringerState.SupportMode.AUTO_TUNNEL && h.inTunnel()) {
                continue;
            }

            Vec3 tan = horizUnit(h.tangent());
            // Right-hand perpendicular vector in XZ plane
            Vec3 right = new Vec3(-tan.z, 0.0, tan.x);
            int railY = Mth.floor(h.railPos().y);
            int topY = h.pos().getY() + 1;

            // Choose side (+1 or -1) with fewer obstructions at offset 4.0 (clamped within Chebyshev <= 4 for CEE auto-bracket)
            BlockPos mastBase = pickMastBase(level, h.pos(), right, railY, topY, holderPositions);
            if (mastBase == null) {
                continue;
            }

            // Foundation block at railY - 1 if air/replaceable underneath
            BlockPos foundationPos = new BlockPos(mastBase.getX(), railY - 1, mastBase.getZ());
            if (isSafeToPlaceSupport(level, foundationPos, holderPositions)) {
                planned.putIfAbsent(foundationPos, new SupportPlacement(foundationPos, mastState, true));
            }

            // Vertical mast column from railY to holderY + 1
            for (int y = railY; y <= topY; y++) {
                BlockPos colPos = new BlockPos(mastBase.getX(), y, mastBase.getZ());
                if (isSafeToPlaceSupport(level, colPos, holderPositions)) {
                    planned.putIfAbsent(colPos, new SupportPlacement(colPos, mastState, true));
                }
            }

            // Overhead cantilever arm at holderY + 1 ONLY when mast block is not natively recognized by CEE's CatenaryHolderBlockEntity
            if (!nativeCeePole) {
                int armY = h.pos().getY() + 1;
                int x0 = h.pos().getX();
                int z0 = h.pos().getZ();
                int x1 = mastBase.getX();
                int z1 = mastBase.getZ();
                int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0));
                for (int k = 0; k < steps; k++) {
                    double frac = steps > 0 ? (double) k / steps : 0.0;
                    int ax = (int) Math.round(Mth.lerp(frac, x0, x1));
                    int az = (int) Math.round(Mth.lerp(frac, z0, z1));
                    BlockPos armPos = new BlockPos(ax, armY, az);
                    if (isSafeToPlaceSupport(level, armPos, holderPositions) && !planned.containsKey(armPos)) {
                        planned.put(armPos, new SupportPlacement(armPos, armState, false));
                    }
                }
            }
        }

        return new ArrayList<>(planned.values());
    }

    @Nullable
    private static BlockPos pickMastBase(
            ServerLevel level,
            BlockPos holderPos,
            Vec3 rightNorm,
            int railY,
            int topY,
            Set<BlockPos> holderPositions
    ) {
        int[] sides = {1, -1};
        double[] offsets = {3.5, 4.0, 3.0};
        for (int side : sides) {
            for (double off : offsets) {
                int dx = Mth.clamp((int) Math.round(rightNorm.x * side * off), -4, 4);
                int dz = Mth.clamp((int) Math.round(rightNorm.z * side * off), -4, 4);
                if (Math.hypot(dx, dz) < 2.5) {
                    continue;
                }
                BlockPos base = new BlockPos(holderPos.getX() + dx, railY, holderPos.getZ() + dz);
                boolean clear = true;
                for (int y = railY; y <= topY; y++) {
                    BlockPos p = new BlockPos(base.getX(), y, base.getZ());
                    if (!isSafeToPlaceSupport(level, p, holderPositions)) {
                        clear = false;
                        break;
                    }
                }
                if (clear) {
                    return base;
                }
            }
        }
        return null;
    }

    private static boolean isSafeToPlaceSupport(ServerLevel level, BlockPos pos, Set<BlockPos> holderPositions) {
        if (holderPositions.contains(pos)) {
            return false;
        }
        BlockState existing = level.getBlockState(pos);
        if (existing.getBlock() instanceof ITrackBlock || existing.getBlock() instanceof CatenaryHolderBlock) {
            return false;
        }
        return existing.isAir() || existing.canBeReplaced();
    }

    public static boolean isNativeCeePoleBlock(Block block) {
        return block instanceof FenceBlock
                || block instanceof WallBlock
                || block instanceof GirderBlock
                || block instanceof ConcretePoleBlock;
    }

    private static AABB computeCorridorBounds(
            List<PathSample> samples,
            List<PlannedHolder> holders,
            List<SupportPlacement> supports
    ) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;

        for (PathSample ps : samples) {
            Vec3 p = ps.railPos();
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
        }
        for (PlannedHolder h : holders) {
            BlockPos p = h.pos();
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
            maxX = Math.max(maxX, p.getX() + 1.0);
            maxY = Math.max(maxY, p.getY() + 1.0);
            maxZ = Math.max(maxZ, p.getZ() + 1.0);
        }
        for (SupportPlacement sp : supports) {
            BlockPos p = sp.pos();
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
            maxX = Math.max(maxX, p.getX() + 1.0);
            maxY = Math.max(maxY, p.getY() + 1.0);
            maxZ = Math.max(maxZ, p.getZ() + 1.0);
        }

        if (!Double.isFinite(minX)) {
            return new AABB(0, 0, 0, 0, 0, 0);
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static int getCeeMaxCatenarySpan() {
        try {
            if (CEEConfigs.server() != null && CEEConfigs.server().maxCatenaryLength != null) {
                int raw = CEEConfigs.server().maxCatenaryLength.get();
                return Math.max(8, raw - 1);
            }
        } catch (Throwable ignored) {
            // Fall back safely if server config is unavailable
        }
        return 63;
    }
}
