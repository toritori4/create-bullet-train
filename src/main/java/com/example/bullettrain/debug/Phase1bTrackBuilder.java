package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import com.example.bullettrain.track.ModTrackMaterials;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.content.trains.track.TrackPropagator;
import com.simibubi.create.content.trains.track.TrackShape;
import java.util.Locale;
import java.util.Map;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/**
 * Offline/pre-test world builder for Stage 1B verification courses (refused while recording or moving):
 * <ul>
 *   <li><b>HSR Course ({@code 1B-T1} &amp; {@code 1B-T2}):</b> {@code HighSpeedTrackBlock} straight lead-in -&gt;
 *       2-edge continuous 90-deg grand curve ({@code XO -> PD -> ZO}, R ~= 60 b) -&gt; straight -&gt; degree-3 turnout
 *       with diverging siding -&gt; straight run, with initial continuous 10 deg cant + 1-hop recalculation.</li>
 *   <li><b>Conventional Course ({@code 1B-T3}):</b> Standard {@code create:track} straight lead-in -&gt;
 *       zero-cant tighter curve ({@code XO -> PD -> ZO}, R ~= 32 b) -&gt; straight run for Standard vs Passive
 *       vs Active Lookahead tilting bogey comparison.</li>
 * </ul>
 */
public final class Phase1bTrackBuilder {
    private static final ResourceLocation CREATE_TRACK_ID = ResourceLocation.fromNamespaceAndPath("create", "track");

    public record CourseResult(
            String courseName,
            BlockPos startPos,
            BlockPos curveMidJunctionPos,
            BlockPos turnoutPos,
            BlockPos endPos,
            int curveEdgesConfigured,
            int oneHopUpdatedEdges,
            int graphNodeCount
    ) {
    }

    private Phase1bTrackBuilder() {
    }

    public static CourseResult buildHsrCurveTurnoutCourse(
            ServerLevel level,
            BlockPos origin,
            double cantDegrees,
            double transitionLength
    ) {
        TrackBlock trackBlock = ModBlocks.HIGH_SPEED_TRACK.get();
        TrackMaterial mat = ModTrackMaterials.HIGH_SPEED_SLAB;

        int x0 = origin.getX();
        int y = origin.getY();
        int z0 = origin.getZ();

        int curveStartX = x0 + 120;
        BlockPos pStart = new BlockPos(curveStartX, y, z0);
        BlockPos pMid = new BlockPos(curveStartX + 42, y, z0 + 18);
        BlockPos pCurveEnd = new BlockPos(curveStartX + 60, y, z0 + 60);
        BlockPos turnoutPos = new BlockPos(pCurveEnd.getX(), y, pCurveEnd.getZ() + 50);
        BlockPos sidingEnd = new BlockPos(turnoutPos.getX() + 14, y, turnoutPos.getZ() + 36);

        ensureGroundArea(level, Math.min(x0, curveStartX) - 4, curveStartX + 90, y, z0 - 4, z0 + 210);
        clearTrackEndpoints(level, pStart, pMid, pCurveEnd, turnoutPos, sidingEnd);

        // 1. Lead-in straight XO: x0 .. x0 + 120 (z = z0)
        placeStraightX(level, trackBlock, x0, y, z0, 121);

        // 2. Two-edge continuous 90-degree grand curve (R ~= 60 b):
        //    Edge 1: (curveStartX, y, z0) [XO, rawAxis (+1,0,0)] -> (curveStartX + 42, y, z0 + 18) [PD, rawAxis (-1,0,-1)]
        //    Edge 2: (curveStartX + 42, y, z0 + 18) [PD, rawAxis (+1,0,+1)] -> (curveStartX + 60, y, z0 + 60) [ZO, rawAxis (0,0,-1)]
        connectBezier(
                level,
                trackBlock,
                mat,
                pStart, TrackShape.XO, new Vec3(1.0, 0.0, 0.0),
                pMid, TrackShape.PD, new Vec3(-1.0, 0.0, -1.0)
        );
        connectBezier(
                level,
                trackBlock,
                mat,
                pMid, TrackShape.PD, new Vec3(1.0, 0.0, 1.0),
                pCurveEnd, TrackShape.ZO, new Vec3(0.0, 0.0, -1.0)
        );

        // 3. Straight ZO after curve: z0 + 60 .. z0 + 190, with degree-3 turnout at z0 + 110
        placeStraightZ(level, trackBlock, pCurveEnd.getX(), y, pCurveEnd.getZ(), 131);

        connectBezier(
                level,
                trackBlock,
                mat,
                turnoutPos, TrackShape.ZO, new Vec3(0.0, 0.0, 1.0),
                sidingEnd, TrackShape.ZO, new Vec3(0.0, 0.0, -1.0)
        );
        placeStraightZ(level, trackBlock, sidingEnd.getX(), y, sidingEnd.getZ(), 24);

        // 4. Register all segments and curve endpoints into Create's TrackGraph
        TrackGraph graph = propagateLineX(level, trackBlock, x0, y, z0, 121);
        for (BlockPos ep : new BlockPos[]{pStart, pMid, pCurveEnd, turnoutPos, sidingEnd}) {
            TrackGraph g = TrackPropagator.onRailAdded(level, ep, level.getBlockState(ep));
            if (g != null) graph = g;
        }
        TrackGraph g3 = propagateLineZ(level, trackBlock, pCurveEnd.getX(), y, pCurveEnd.getZ(), 131);
        if (g3 != null) graph = g3;
        TrackGraph g4 = propagateLineZ(level, trackBlock, sidingEnd.getX(), y, sidingEnd.getZ(), 24);
        if (g4 != null) graph = g4;

        // 5. Apply continuous cant to both grand-curve edges and run 1-hop recalculation
        int configured = 0;
        int oneHop = 0;
        if (graph != null) {
            HighSpeedTrackSavedData cantData = HighSpeedTrackSavedData.get(level);
            TrackEdge e1 = findCurveEdgeNear(graph, level, pStart, pMid);
            if (e1 != null) {
                oneHop = cantData.setEdgeCant(
                        level,
                        graph,
                        e1,
                        Math.toRadians(cantDegrees),
                        transitionLength,
                        CantEdgeConfig.BoundaryMode.AUTO,
                        true,
                        false
                );
                configured = HighSpeedTrackSavedData.collectContinuousSameDirectionCurveEdges(graph, e1).size();
            }
        }

        BlockPos endPos = new BlockPos(pCurveEnd.getX(), y, pCurveEnd.getZ() + 130);
        int nodes = graph != null ? graph.getNodes().size() : 0;
        CreateBulletTrain.LOGGER.info(
                "[Phase1B] Built HSR Curve+Turnout course: start={} mid={} turnout={} end={} cant={}deg Lt={}b curveEdges={} oneHop={}",
                origin.toShortString(), pMid.toShortString(), turnoutPos.toShortString(), endPos.toShortString(),
                String.format(Locale.ROOT, "%.1f", cantDegrees), String.format(Locale.ROOT, "%.1f", transitionLength),
                configured, oneHop
        );
        return new CourseResult("hsr_curve_turnout", origin, pMid, turnoutPos, endPos, configured, oneHop, nodes);
    }

    public static CourseResult buildConventionalCurveCourse(ServerLevel level, BlockPos origin) {
        Block raw = BuiltInRegistries.BLOCK.get(CREATE_TRACK_ID);
        if (!(raw instanceof TrackBlock trackBlock)) {
            throw new IllegalStateException("Block create:track is not a TrackBlock: " + raw);
        }
        TrackMaterial mat = TrackMaterial.ANDESITE;
        int x0 = origin.getX();
        int y = origin.getY();
        int z0 = origin.getZ();

        int curveStartX = x0 + 100;
        BlockPos pStart = new BlockPos(curveStartX, y, z0);
        BlockPos pMid = new BlockPos(curveStartX + 23, y, z0 + 9);
        BlockPos pCurveEnd = new BlockPos(curveStartX + 32, y, z0 + 32);

        ensureGroundArea(level, x0 - 4, curveStartX + 50, y, z0 - 4, z0 + 150);
        clearTrackEndpoints(level, pStart, pMid, pCurveEnd);

        placeStraightX(level, trackBlock, x0, y, z0, 101);

        // Tighter conventional un-canted curve (R ~= 32 b):
        //   (curveStartX, y, z0) [XO] -> (+23, +9) [PD] -> (+32, +32) [ZO]
        connectBezier(
                level,
                trackBlock,
                mat,
                pStart, TrackShape.XO, new Vec3(1.0, 0.0, 0.0),
                pMid, TrackShape.PD, new Vec3(-1.0, 0.0, -1.0)
        );
        connectBezier(
                level,
                trackBlock,
                mat,
                pMid, TrackShape.PD, new Vec3(1.0, 0.0, 1.0),
                pCurveEnd, TrackShape.ZO, new Vec3(0.0, 0.0, -1.0)
        );

        placeStraightZ(level, trackBlock, pCurveEnd.getX(), y, pCurveEnd.getZ(), 101);

        TrackGraph graph = propagateLineX(level, trackBlock, x0, y, z0, 101);
        for (BlockPos ep : new BlockPos[]{pStart, pMid, pCurveEnd}) {
            TrackGraph g = TrackPropagator.onRailAdded(level, ep, level.getBlockState(ep));
            if (g != null) graph = g;
        }
        TrackGraph g3 = propagateLineZ(level, trackBlock, pCurveEnd.getX(), y, pCurveEnd.getZ(), 101);
        if (g3 != null) graph = g3;

        BlockPos endPos = new BlockPos(pCurveEnd.getX(), y, pCurveEnd.getZ() + 100);
        int nodes = graph != null ? graph.getNodes().size() : 0;
        CreateBulletTrain.LOGGER.info(
                "[Phase1B] Built Conventional Tight Curve course (R~=32b, 0 deg cant): start={} mid={} end={} nodes={}",
                origin.toShortString(), pMid.toShortString(), endPos.toShortString(), nodes
        );
        return new CourseResult("conventional_curve", origin, pMid, pCurveEnd, endPos, 0, 0, nodes);
    }

    /**
     * Updates cant angle and transition length L_t on all High-Speed Slab curved edges in the server's TrackGraphs
     * (used by {@code /btdebug phase1b set_cant <deg> <Lt>} for {@code 1B-T2} long vs short L_t comparison).
     */
    public static int updateAllHighSpeedCurvesCant(
            ServerLevel level,
            double cantDegrees,
            double transitionLength,
            CantEdgeConfig.BoundaryMode mode
    ) {
        HighSpeedTrackSavedData cantData = HighSpeedTrackSavedData.get(level);
        int updatedCurves = 0;
        double cantRad = Math.toRadians(cantDegrees);
        for (TrackGraph graph : Create.RAILWAYS.trackNetworks.values()) {
            for (TrackNodeLocation loc : graph.getNodes()) {
                if (!level.dimension().equals(loc.getDimension())) {
                    continue;
                }
                TrackNode n = graph.locateNode(loc);
                if (n == null) {
                    continue;
                }
                Map<TrackNode, TrackEdge> out = graph.getConnectionsFrom(n);
                if (out == null) {
                    continue;
                }
                for (TrackEdge edge : out.values()) {
                    if (edge != null && edge.isTurn()
                            && com.example.bullettrain.track.TrackEdgeKey.isCanonicalDirection(edge)
                            && ModTrackMaterials.isHighSpeedSlabEdge(edge)) {
                        // Skip diverging siding curves directly attached to a degree-3 turnout node
                        Map<TrackNode, TrackEdge> deg1 = graph.getConnectionsFrom(edge.node1);
                        Map<TrackNode, TrackEdge> deg2 = graph.getConnectionsFrom(edge.node2);
                        if ((deg1 != null && deg1.size() >= 3) || (deg2 != null && deg2.size() >= 3)) {
                            continue;
                        }
                        var curv = com.example.bullettrain.api.CantMath.analyzeEdgeCurvature(edge);
                        double signedCant = Math.abs(curv.meanSignedCurvature()) > com.example.bullettrain.api.CantMath.CURVATURE_EPS
                                ? Math.copySign(Math.abs(cantRad), curv.meanSignedCurvature())
                                : cantRad;
                        cantData.setEdgeCant(level, graph, edge, signedCant, transitionLength, mode, false, false);
                        updatedCurves++;
                    }
                }
            }
        }
        return updatedCurves;
    }

    private static void clearTrackEndpoints(ServerLevel level, BlockPos... positions) {
        for (BlockPos pos : positions) {
            if (level.getBlockEntity(pos) instanceof TrackBlockEntity be) {
                be.removeInboundConnections(false);
                for (BlockPos connKey : new java.util.ArrayList<>(be.getConnections().keySet())) {
                    be.removeConnection(connKey);
                }
            }
            BlockState old = level.getBlockState(pos);
            if (!old.isAir()) {
                level.removeBlock(pos, false);
                if (old.getBlock() instanceof TrackBlock) {
                    TrackPropagator.onRailRemoved(level, pos, old);
                }
            }
        }
    }

    private static void connectBezier(
            ServerLevel level,
            TrackBlock trackBlock,
            TrackMaterial material,
            BlockPos pos1,
            TrackShape shape1,
            Vec3 rawAxis1,
            BlockPos pos2,
            TrackShape shape2,
            Vec3 rawAxis2
    ) {
        BlockState state1 = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, shape1)
                .setValue(TrackBlock.HAS_BE, true)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        BlockState state2 = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, shape2)
                .setValue(TrackBlock.HAS_BE, true)
                .setValue(BlockStateProperties.WATERLOGGED, false);

        // Preserve existing TrackBlockEntity when a junction block hosts two curves (e.g. pMid)
        if (!level.getBlockState(pos1).equals(state1)) {
            level.setBlock(pos1, state1, Block.UPDATE_ALL);
        }
        if (!level.getBlockState(pos2).equals(state2)) {
            level.setBlock(pos2, state2, Block.UPDATE_ALL);
        }

        // Exact Create TrackPlacement curve-start convention: block edge face via getCurveStart + normalized axes
        Vec3 start1 = trackBlock.getCurveStart(level, pos1, state1, rawAxis1);
        Vec3 start2 = trackBlock.getCurveStart(level, pos2, state2, rawAxis2);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);

        BezierConnection primary = new BezierConnection(
                Couple.create(pos1, pos2),
                Couple.create(start1, start2),
                Couple.create(rawAxis1.normalize(), rawAxis2.normalize()),
                Couple.create(up, up),
                true,
                false,
                material
        );
        BezierConnection secondary = primary.secondary();

        if (level.getBlockEntity(pos1) instanceof TrackBlockEntity be1) {
            be1.addConnection(primary);
        }
        if (level.getBlockEntity(pos2) instanceof TrackBlockEntity be2) {
            be2.addConnection(secondary);
        }
    }

    private static void placeStraightX(ServerLevel level, TrackBlock trackBlock, int x0, int y, int z, int len) {
        BlockState state = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.XO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        for (int i = 0; i < len; i++) {
            BlockPos p = new BlockPos(x0 + i, y, z);
            if (!(level.getBlockState(p).getBlock() instanceof TrackBlock) || !level.getBlockState(p).getValue(TrackBlock.HAS_BE)) {
                level.setBlock(p, state, Block.UPDATE_ALL);
            }
        }
    }

    private static void placeStraightZ(ServerLevel level, TrackBlock trackBlock, int x, int y, int z0, int len) {
        BlockState state = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.ZO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        for (int i = 0; i < len; i++) {
            BlockPos p = new BlockPos(x, y, z0 + i);
            if (!(level.getBlockState(p).getBlock() instanceof TrackBlock) || !level.getBlockState(p).getValue(TrackBlock.HAS_BE)) {
                level.setBlock(p, state, Block.UPDATE_ALL);
            }
        }
    }

    private static TrackGraph propagateLineX(ServerLevel level, TrackBlock trackBlock, int x0, int y, int z, int len) {
        TrackGraph last = null;
        for (int i = 0; i < len; i += 16) {
            BlockPos p = new BlockPos(x0 + i, y, z);
            TrackGraph g = TrackPropagator.onRailAdded(level, p, level.getBlockState(p));
            if (g != null) last = g;
        }
        BlockPos end = new BlockPos(x0 + len - 1, y, z);
        TrackGraph gEnd = TrackPropagator.onRailAdded(level, end, level.getBlockState(end));
        return gEnd != null ? gEnd : last;
    }

    private static TrackGraph propagateLineZ(ServerLevel level, TrackBlock trackBlock, int x, int y, int z0, int len) {
        TrackGraph last = null;
        for (int i = 0; i < len; i += 16) {
            BlockPos p = new BlockPos(x, y, z0 + i);
            TrackGraph g = TrackPropagator.onRailAdded(level, p, level.getBlockState(p));
            if (g != null) last = g;
        }
        BlockPos end = new BlockPos(x, y, z0 + len - 1);
        TrackGraph gEnd = TrackPropagator.onRailAdded(level, end, level.getBlockState(end));
        return gEnd != null ? gEnd : last;
    }

    private static void ensureGroundArea(ServerLevel level, int minX, int maxX, int y, int minZ, int maxZ) {
        int cMinX = minX >> 4;
        int cMaxX = maxX >> 4;
        int cMinZ = minZ >> 4;
        int cMaxZ = maxZ >> 4;
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
            }
        }
        BlockState stone = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                mp.set(x, y - 1, z);
                if (!level.getBlockState(mp).isSolidRender(level, mp)) {
                    level.setBlock(mp, stone, Block.UPDATE_CLIENTS);
                }
                for (int dy = 1; dy <= 5; dy++) {
                    mp.set(x, y + dy, z);
                    if (!level.getBlockState(mp).isAir()) {
                        level.setBlock(mp, air, Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
    }

    private static TrackEdge findCurveEdgeNear(TrackGraph graph, ServerLevel level, BlockPos pos1, BlockPos pos2) {
        Vec3 c1 = Vec3.atBottomCenterOf(pos1);
        Vec3 c2 = Vec3.atBottomCenterOf(pos2);
        for (TrackNodeLocation loc : graph.getNodes()) {
            if (!level.dimension().equals(loc.getDimension())) {
                continue;
            }
            if (loc.getLocation().distanceToSqr(c1) > 4.0) {
                continue;
            }
            TrackNode n = graph.locateNode(loc);
            if (n == null) continue;
            Map<TrackNode, TrackEdge> out = graph.getConnectionsFrom(n);
            if (out == null) continue;
            for (TrackEdge edge : out.values()) {
                if (edge != null && edge.isTurn() && edge.node2.getLocation().getLocation().distanceToSqr(c2) <= 4.0) {
                    return edge;
                }
            }
        }
        return null;
    }
}
