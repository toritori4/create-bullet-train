package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.FeederTopologyIndex;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/**
 * Pre-test world setup helper for {@code /btdebug phase0b build_catenary}.
 *
 * <p>Strictly for offline/pre-test world preparation (refused whenever telemetry recording is active
 * or any train is in motion). Places {@code electroenergetics:catenary_holder} along the straight
 * Phase 0A +X test track, registers nodes synchronously via {@link InfrastructureSavedData#registerOrUpdateNodes},
 * and connects spans via {@link InfrastructureSavedData#connectCatenary}:
 * <ul>
 *   <li><b>Feeder 1 (x = 0..1498):</b> 40-block nominal spans including a diagonal 4-section corner crossing
 *       around {@code x = 320} ({@code z-1 -> z+1}) for {@code 0B-T1} (CEE Issue #278 avoidance test).</li>
 *   <li><b>Air-Section (x = 1498 | 1500):</b> Unconnected galvanic gap between Feeder 1 and Feeder 2 for {@code 0B-T3}.</li>
 *   <li><b>Feeder 2 (x = 1500..2300):</b> Independent continuous catenary feeder (40-block spans).</li>
 * </ul>
 */
public final class Phase0bCatenaryBuilder {
    private static final ResourceLocation CREATE_TRACK_ID = ResourceLocation.fromNamespaceAndPath("create", "track");
    private static final ResourceLocation CATENARY_HOLDER_ID = ResourceLocation.fromNamespaceAndPath("electroenergetics", "catenary_holder");
    private static final int HOLDER_HEIGHT_ABOVE_TRACK = 5; // y = -60 + 5 = -55 (within panto 5.5 +/- 2.0)
    private static final int FEEDER1_END_X = 1498;
    private static final int FEEDER2_START_X = 1500;
    private static final int FEEDER2_END_X = 2300;
    private static final int NOMINAL_SPAN_STEP = 40;

    public record BuildResult(
            BlockPos trackOrigin,
            int holderY,
            BlockPos feeder1Terminal,
            BlockPos feeder1End,
            BlockPos feeder2Terminal,
            BlockPos feeder2End,
            BlockPos diagonalSpanStart,
            BlockPos diagonalSpanEnd,
            int holdersPlaced,
            int feeder1Spans,
            int feeder2Spans,
            int pregeneratedChunks,
            String feeder1Id,
            String feeder2Id,
            boolean feedersDistinct
    ) {
    }

    private Phase0bCatenaryBuilder() {
    }

    /**
     * Resolves the existing straight +X test track origin {@code (startX, trackY, trackZ)} by inspecting
     * any Loconautics train (including ghost trains on a headless server), then Create's {@link TrackGraph}
     * registry, then falling back to scanning {@code create:track} near {@code (0, -60, 0)}.
     */
    public static BlockPos detectTrackOrigin(ServerLevel level) {
        int trackY = -60;
        int trackZ = 0;
        int startX = 0;
        boolean found = false;

        // 1. Inspect any Loconautics train in this level (including GHOST residency before player join)
        for (SableTrain train : SableTrainRegistry.all()) {
            if (train.level() != level || train.car() == null || train.car().carriage() == null) {
                continue;
            }
            var carriage = train.car().carriage();
            TrackGraph graph = carriage.graph();
            TravellingPoint tp = carriage.leading();
            if (graph != null && tp != null && tp.edge != null) {
                Vec3 p = tp.getPosition(graph);
                trackY = Mth.floor(p.y);
                trackZ = Mth.floor(p.z);
                startX = findWesternmostTrackX(graph, level, trackY, trackZ, Mth.floor(p.x));
                found = true;
                break;
            }
        }

        // 2. Fallback: inspect Create's global TrackGraph registry in this dimension
        if (!found && Create.RAILWAYS != null && Create.RAILWAYS.trackNetworks != null) {
            TrackGraph largest = null;
            int maxNodes = 0;
            for (TrackGraph g : Create.RAILWAYS.trackNetworks.values()) {
                if (g != null && g.getNodes().size() > maxNodes) {
                    largest = g;
                    maxNodes = g.getNodes().size();
                }
            }
            if (largest != null) {
                double minX = Double.POSITIVE_INFINITY;
                Vec3 bestPos = null;
                for (TrackNodeLocation loc : largest.getNodes()) {
                    if (level.dimension().equals(loc.dimension)) {
                        Vec3 v = loc.getLocation();
                        if (v.x < minX) {
                            minX = v.x;
                            bestPos = v;
                        }
                    }
                }
                if (bestPos != null) {
                    startX = Mth.floor(bestPos.x);
                    trackY = Mth.floor(bestPos.y);
                    trackZ = Mth.floor(bestPos.z);
                    found = true;
                }
            }
        }

        // 3. Fallback: probe around (0, -60, 0) for create:track
        if (!found) {
            Block trackBlock = BuiltInRegistries.BLOCK.get(CREATE_TRACK_ID);
            level.getChunk(0, 0, ChunkStatus.FULL, true);
            for (int y = -64; y <= 128; y++) {
                if (level.getBlockState(new BlockPos(0, y, 0)).is(trackBlock)) {
                    trackY = y;
                    trackZ = 0;
                    found = true;
                    break;
                }
            }
            if (!found) {
                BlockPos fallback = Phase0aTrackBuilder.resolveConsoleStartPos(level);
                trackY = fallback.getY();
                trackZ = fallback.getZ();
            }
        }

        return new BlockPos(startX, trackY, trackZ);
    }

    private static int findWesternmostTrackX(
            TrackGraph graph,
            ServerLevel level,
            int trackY,
            int trackZ,
            int fallbackX
    ) {
        double minX = Double.POSITIVE_INFINITY;
        for (TrackNodeLocation loc : graph.getNodes()) {
            if (!level.dimension().equals(loc.dimension)) {
                continue;
            }
            Vec3 v = loc.getLocation();
            if (Math.abs(v.y - trackY) <= 2.0 && Math.abs(v.z - (trackZ + 0.5)) <= 2.0) {
                if (v.x < minX) {
                    minX = v.x;
                }
            }
        }
        return Double.isFinite(minX) ? Mth.floor(minX) : fallbackX;
    }

    /**
     * Places and connects both test feeders along the +X straight track corridor.
     */
    public static BuildResult buildTwoFeederCatenary(ServerLevel level, BlockPos trackOrigin) {
        Block rawBlock = BuiltInRegistries.BLOCK.get(CATENARY_HOLDER_ID);
        if (!(rawBlock instanceof CatenaryHolderBlock holderBlock)) {
            throw new IllegalStateException("Block 'electroenergetics:catenary_holder' is not registered as CatenaryHolderBlock: " + rawBlock);
        }
        BlockState holderState = holderBlock.defaultBlockState();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);

        int baseX = trackOrigin.getX();
        int trackY = trackOrigin.getY();
        int trackZ = trackOrigin.getZ();
        int holderY = trackY + HOLDER_HEIGHT_ABOVE_TRACK;

        // 1. Pregenerate / load chunks along the entire catenary corridor (x = baseX .. baseX + 2300)
        int minCx = (baseX >> 4) - 1;
        int maxCx = ((baseX + FEEDER2_END_X) >> 4) + 1;
        int centerCz = trackZ >> 4;
        int pregenChunks = 0;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int dz = -1; dz <= 1; dz++) {
                level.getChunk(cx, centerCz + dz, ChunkStatus.FULL, true);
                pregenChunks++;
            }
        }

        // 2. Build ordered holder positions for Feeder 1 (dx = 0 .. 1498)
        //    Includes an explicit 3D diagonal section-boundary crossing around dx = 320 (crossing 16-block X boundaries
        //    diagonally in X, Y, and Z while staying strictly within panto_shoe_half_width_m (1.25) and vertical_reach (2.0)):
        //      (baseX + 304, holderY, trackZ - 1) -> (baseX + 336, holderY + 1, trackZ + 1) -> (baseX + 368, holderY, trackZ - 1)
        List<BlockPos> feeder1Holders = new ArrayList<>();
        for (int dx = 0; dx <= 280; dx += NOMINAL_SPAN_STEP) {
            feeder1Holders.add(new BlockPos(baseX + dx, holderY, trackZ));
        }
        BlockPos diagStart = new BlockPos(baseX + 304, holderY, trackZ - 1);
        BlockPos diagEnd = new BlockPos(baseX + 336, holderY + 1, trackZ + 1);
        BlockPos diagReturn = new BlockPos(baseX + 368, holderY, trackZ - 1);
        feeder1Holders.add(diagStart);
        feeder1Holders.add(diagEnd);
        feeder1Holders.add(diagReturn);
        for (int dx = 400; dx <= 1480; dx += NOMINAL_SPAN_STEP) {
            feeder1Holders.add(new BlockPos(baseX + dx, holderY, trackZ));
        }
        feeder1Holders.add(new BlockPos(baseX + FEEDER1_END_X, holderY, trackZ));

        // 3. Build ordered holder positions for Feeder 2 (x = 1500 .. 2300)
        //    Galvanically separated from Feeder 1 (no wire between 1498 and 1500).
        List<BlockPos> feeder2Holders = new ArrayList<>();
        for (int dx = FEEDER2_START_X; dx <= FEEDER2_END_X; dx += NOMINAL_SPAN_STEP) {
            feeder2Holders.add(new BlockPos(baseX + dx, holderY, trackZ));
        }

        // 4. Place all holders + clear loading gauge + synchronously register InWorldNode(0, pos)
        int holdersPlaced = 0;
        for (int i = 0; i < feeder1Holders.size(); i++) {
            BlockPos pos = feeder1Holders.get(i);
            placeHolderAndSupport(level, sd, holderBlock, holderState, pos, trackY, trackZ, i == 0 ? Blocks.GOLD_BLOCK : (i == feeder1Holders.size() - 1 ? Blocks.REDSTONE_BLOCK : null));
            holdersPlaced++;
        }
        for (int i = 0; i < feeder2Holders.size(); i++) {
            BlockPos pos = feeder2Holders.get(i);
            placeHolderAndSupport(level, sd, holderBlock, holderState, pos, trackY, trackZ, i == 0 ? Blocks.DIAMOND_BLOCK : null);
            holdersPlaced++;
        }

        // Remove any accidental pre-existing bridge between Feeder 1 end and Feeder 2 start
        BlockPos f1End = feeder1Holders.get(feeder1Holders.size() - 1);
        BlockPos f2Start = feeder2Holders.get(0);
        if (hasCatenarySpan(sd, f1End, f2Start)) {
            sd.removeCatenary(f1End, f2Start);
        }

        // 5. Connect consecutive spans inside Feeder 1 and Feeder 2 independently
        int f1Spans = connectChain(sd, feeder1Holders);
        int f2Spans = connectChain(sd, feeder2Holders);

        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();

        // 6. Verify 2 distinct galvanic feeder IDs immediately via FeederTopologyIndex
        FeederTopologyIndex verifyIndex = new FeederTopologyIndex();
        verifyIndex.refresh(sd, null, level.getServer().getTickCount(), true);
        BlockPos f1Term = feeder1Holders.get(0);
        BlockPos f2End = feeder2Holders.get(feeder2Holders.size() - 1);
        String feeder1Id = verifyIndex.resolveFeederId(sd, new InWorldNode(0, f1Term));
        String feeder2Id = verifyIndex.resolveFeederId(sd, new InWorldNode(0, f2Start));
        boolean distinct = !FeederTopologyIndex.FEEDER_NONE.equals(feeder1Id)
                && !FeederTopologyIndex.FEEDER_NONE.equals(feeder2Id)
                && !feeder1Id.equals(feeder2Id);

        CreateBulletTrain.LOGGER.info(
                "[Phase0B] Built 2-feeder test catenary: F1={}..{} ({} spans, id={}) | AirSection={}..{} | F2={}..{} ({} spans, id={}) | diag={}->{} | distinct={}",
                f1Term.toShortString(),
                f1End.toShortString(),
                f1Spans,
                feeder1Id,
                f1End.getX(),
                f2Start.getX(),
                f2Start.toShortString(),
                f2End.toShortString(),
                f2Spans,
                feeder2Id,
                diagStart.toShortString(),
                diagEnd.toShortString(),
                distinct
        );

        return new BuildResult(
                trackOrigin,
                holderY,
                f1Term,
                f1End,
                f2Start,
                f2End,
                diagStart,
                diagEnd,
                holdersPlaced,
                f1Spans,
                f2Spans,
                pregenChunks,
                feeder1Id,
                feeder2Id,
                distinct
        );
    }

    private static void placeHolderAndSupport(
            ServerLevel level,
            InfrastructureSavedData sd,
            CatenaryHolderBlock holderBlock,
            BlockState holderState,
            BlockPos holderPos,
            int trackY,
            int trackZ,
            @Nullable Block markerBaseBlock
    ) {
        // Place CatenaryHolderBlock and synchronously register node 0 (avoids waiting for scheduled block tick in far chunks)
        level.setBlock(holderPos, holderState, Block.UPDATE_ALL);
        sd.registerOrUpdateNodes(holderPos, List.of(0));

        // Place clean side mast outside loading gauge (at z = trackZ + 4) + overhead bracket at y = holderY + 1
        int mastZ = trackZ + 4;
        int minZ = Math.min(holderPos.getZ(), mastZ);
        int maxZ = Math.max(holderPos.getZ(), mastZ);
        BlockState mastState = Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState();
        BlockState armState = Blocks.IRON_BARS.defaultBlockState();

        // Solid foundation block at trackY - 1 under mast
        BlockPos foundation = new BlockPos(holderPos.getX(), trackY - 1, mastZ);
        if (!level.getBlockState(foundation).isSolidRender(level, foundation)) {
            level.setBlock(foundation, Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        }

        // Mast column from trackY to holderY + 1 (clear of train gauge z-1..z+1)
        for (int y = trackY; y <= holderPos.getY() + 1; y++) {
            BlockPos p = new BlockPos(holderPos.getX(), y, mastZ);
            if (y == trackY && markerBaseBlock != null) {
                level.setBlock(p, markerBaseBlock.defaultBlockState(), Block.UPDATE_CLIENTS);
            } else {
                level.setBlock(p, mastState, Block.UPDATE_CLIENTS);
            }
        }

        // Cantilever arm at holderY + 1 above the catenary holder
        for (int z = minZ; z < maxZ; z++) {
            BlockPos armPos = new BlockPos(holderPos.getX(), holderPos.getY() + 1, z);
            level.setBlock(armPos, armState, Block.UPDATE_CLIENTS);
        }
    }

    private static int connectChain(InfrastructureSavedData sd, List<BlockPos> holders) {
        int connected = 0;
        for (int i = 0; i < holders.size() - 1; i++) {
            BlockPos a = holders.get(i);
            BlockPos b = holders.get(i + 1);
            if (!hasCatenarySpan(sd, a, b)) {
                sd.connectCatenary(a, b);
            }
            connected++;
        }
        return connected;
    }

    private static boolean hasCatenarySpan(InfrastructureSavedData sd, BlockPos a, BlockPos b) {
        Set<CatenaryConnection> all = sd.getAllCatenaryConnections();
        return all.contains(new CatenaryConnection(a, b)) || all.contains(new CatenaryConnection(b, a));
    }
}
