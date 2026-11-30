package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.control.DirectedTrackEdge;
import com.example.bullettrain.control.TrackCursor;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackPropagator;
import com.simibubi.create.content.trains.track.TrackShape;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Pre-test world setup helper for {@code /btdebug phase0a build_track <length>}.
 *
 * <p>Strictly for offline/pre-test world preparation (refused whenever telemetry recording is active
 * or any train is in motion). Pregenerates chunks along +X, ensures continuous solid ground beneath
 * the track bed, places {@code create:track[shape=xo]}, and registers the line synchronously into
 * Create's {@link TrackGraph} via {@link TrackPropagator#onRailAdded}.
 */
public final class Phase0aTrackBuilder {
    private static final ResourceLocation CREATE_TRACK_ID = ResourceLocation.fromNamespaceAndPath("create", "track");
    private static final int DEFAULT_CONSOLE_Y = -60;

    public record BuildResult(
            BlockPos startPos,
            BlockPos endPos,
            int placedBlocks,
            int pregeneratedChunks,
            int groundBlocksRepaired,
            @Nullable UUID graphId,
            int graphNodeCount,
            double totalGraphEdgeLength,
            double continuousStraightLength
    ) {
    }

    private Phase0aTrackBuilder() {
    }

    /**
     * Resolves a safe default starting position when executed from Dedicated Server console (no entity).
     */
    public static BlockPos resolveConsoleStartPos(ServerLevel level) {
        level.getChunk(0, 0, ChunkStatus.FULL, true);
        int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 0);
        int y = (surfaceY > level.getMinBuildHeight() && surfaceY < level.getMaxBuildHeight() - 8)
                ? surfaceY
                : DEFAULT_CONSOLE_Y;
        return new BlockPos(0, y, 0);
    }

    /**
     * Builds a straight level +X Create track of {@code length} blocks starting at {@code startPos}.
     */
    public static BuildResult buildStraightTrackX(ServerLevel level, BlockPos startPos, int length) {
        Block block = BuiltInRegistries.BLOCK.get(CREATE_TRACK_ID);
        if (!(block instanceof TrackBlock trackBlock)) {
            throw new IllegalStateException("Block 'create:track' is not registered as a Create TrackBlock: " + block);
        }

        BlockState trackState = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.XO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        BlockState ballastState = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState airState = Blocks.AIR.defaultBlockState();

        int startX = startPos.getX();
        int startY = startPos.getY();
        int startZ = startPos.getZ();
        int endX = startX + length - 1;

        // 1. Pregenerate / load all chunks along the corridor (3-chunk width around track Z, +1 chunk padding at ends)
        int minCx = (startX >> 4) - 1;
        int maxCx = (endX >> 4) + 1;
        int centerCz = startZ >> 4;
        int pregeneratedChunks = 0;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int dz = -1; dz <= 1; dz++) {
                level.getChunk(cx, centerCz + dz, ChunkStatus.FULL, true);
                pregeneratedChunks++;
            }
        }

        // 2. Pass 1: Ensure continuous ground, clear loading gauge, and place all create:track[shape=xo] blocks first
        //    so TrackPropagator sees the complete straight track with zero temporary intermediate endpoint nodes.
        int groundRepaired = 0;

        for (int i = 0; i < length; i++) {
            int x = startX + i;
            BlockPos trackPos = new BlockPos(x, startY, startZ);

            // Ensure 3-block-wide solid ground directly beneath track ties (z-1 .. z+1)
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos belowPos = new BlockPos(x, startY - 1, startZ + dz);
                BlockState belowState = level.getBlockState(belowPos);
                if (!belowState.isSolidRender(level, belowPos)) {
                    level.setBlock(belowPos, ballastState, Block.UPDATE_CLIENTS);
                    groundRepaired++;
                }
                // Clear vertical clearance above the track bed (y+1 .. y+4) so trains never collide with obstructions
                for (int dy = 1; dy <= 4; dy++) {
                    BlockPos clearPos = new BlockPos(x, startY + dy, startZ + dz);
                    if (!level.getBlockState(clearPos).isAir()) {
                        level.setBlock(clearPos, airState, Block.UPDATE_CLIENTS);
                    }
                }
                // Also clear z-1 and z+1 at track level so ties sit unobstructed
                if (dz != 0) {
                    BlockPos sidePos = new BlockPos(x, startY, startZ + dz);
                    if (!level.getBlockState(sidePos).isAir()) {
                        level.setBlock(sidePos, airState, Block.UPDATE_CLIENTS);
                    }
                }
            }

            // Place track through standard Level#setBlock (UPDATE_ALL)
            level.setBlock(trackPos, trackState, Block.UPDATE_ALL);
        }

        // 3. Pass 2: Synchronously register the entire track into Create's TrackGraph along +X.
        //    Stepping every 16 blocks guarantees every segment stays far below TrackPropagator's 1000-step frontier cap
        //    and merges into one single contiguous straight TrackGraph even beyond player simulation distance.
        TrackGraph registeredGraph = null;
        for (int i = 0; i < length; i += 16) {
            BlockPos pos = new BlockPos(startX + i, startY, startZ);
            TrackGraph g = TrackPropagator.onRailAdded(level, pos, trackState);
            if (g != null) {
                registeredGraph = g;
            }
        }
        BlockPos endPos = new BlockPos(endX, startY, startZ);
        TrackGraph gEnd = TrackPropagator.onRailAdded(level, endPos, trackState);
        if (gEnd != null) {
            registeredGraph = gEnd;
        }

        UUID graphId = null;
        int nodeCount = 0;
        double totalEdgeLength = 0.0;
        double continuousLength = 0.0;

        if (registeredGraph != null) {
            graphId = registeredGraph.id;
            Set<TrackNodeLocation> nodeLocs = registeredGraph.getNodes();
            nodeCount = nodeLocs.size();
            totalEdgeLength = sumUndirectedEdgeLength(registeredGraph, nodeLocs);
            continuousLength = measureContinuousStraightX(registeredGraph, startPos);
        }

        CreateBulletTrain.LOGGER.info(
                "[Phase0A] Built straight track: {} -> {} ({} blocks, {} chunks pregen, {} ground repaired, "
                        + "graph={}, nodes={}, totalEdgeLen={}, continuousLen={})",
                startPos.toShortString(),
                endPos.toShortString(),
                length,
                pregeneratedChunks,
                groundRepaired,
                graphId,
                nodeCount,
                String.format(java.util.Locale.ROOT, "%.2f", totalEdgeLength),
                String.format(java.util.Locale.ROOT, "%.2f", continuousLength)
        );

        return new BuildResult(
                startPos,
                endPos,
                length,
                pregeneratedChunks,
                groundRepaired,
                graphId,
                nodeCount,
                totalEdgeLength,
                continuousLength
        );
    }

    private static double sumUndirectedEdgeLength(TrackGraph graph, Set<TrackNodeLocation> nodeLocs) {
        double doubled = 0.0;
        for (TrackNodeLocation loc : nodeLocs) {
            TrackNode node = graph.locateNode(loc);
            if (node == null) {
                continue;
            }
            Map<TrackNode, TrackEdge> connections = graph.getConnectionsFrom(node);
            if (connections == null) {
                continue;
            }
            for (TrackEdge edge : connections.values()) {
                if (edge != null) {
                    doubled += edge.getLength();
                }
            }
        }
        return doubled * 0.5;
    }

    private static double measureContinuousStraightX(TrackGraph graph, BlockPos startPos) {
        // Locate the westernmost node at/near startPos and walk forward along +X via TrackCursor.findNextStraightEdge
        TrackNode startNode = null;
        double bestDistSq = Double.MAX_VALUE;
        double targetX = startPos.getX();
        double targetY = startPos.getY();
        double targetZ = startPos.getZ() + 0.5;

        for (TrackNodeLocation loc : graph.getNodes()) {
            TrackNode n = graph.locateNode(loc);
            if (n == null) {
                continue;
            }
            var p = loc.getLocation();
            double dx = p.x - targetX;
            double dy = p.y - targetY;
            double dz = p.z - targetZ;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                startNode = n;
            }
        }
        if (startNode == null) {
            return 0.0;
        }

        // Pick the outgoing edge pointing in +X
        DirectedTrackEdge current = null;
        Map<TrackNode, TrackEdge> firstOut = graph.getConnectionsFrom(startNode);
        if (firstOut != null) {
            for (TrackEdge e : firstOut.values()) {
                if (e != null && e.getDirection(true).x > 0.875) {
                    current = new DirectedTrackEdge(e);
                    break;
                }
            }
        }
        if (current == null) {
            return 0.0;
        }

        double total = 0.0;
        int guard = 0;
        while (current != null && guard++ < 2048) {
            total += current.length();
            current = TrackCursor.findNextStraightEdge(graph, current);
        }
        return total;
    }
}
