package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.FeederTopologyIndex;
import com.example.bullettrain.registry.ModBlocks;
import com.george_vi.electroenergetics.CEEBlocks;
import com.george_vi.electroenergetics.CEEWireTypes;
import com.george_vi.electroenergetics.content.electronic_components.resistor.ResistorBlockEntity;
import com.george_vi.electroenergetics.content.electronic_components.resistor.ResistorDevice;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.george_vi.electroenergetics.devices.device.DevicesSavedData;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackPropagator;
import com.simibubi.create.content.trains.track.TrackShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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

/**
 * Offline pre-test world builder helpers for Phase 2 Stage 2B ({@code 2B-T1} regen absorber placement &amp;
 * {@code 2B-T2} plain + Shinkansen portal-hood test tunnels).
 *
 * <p>NEVER called during train motion or active telemetry recording (strictly guarded in {@link Phase2bCommands}).
 */
public final class Phase2bWorldBuilder {

    private Phase2bWorldBuilder() {
    }

    public record AbsorberPlacementResult(
            BlockPos absorberPos,
            BlockPos groundRodPos,
            BlockPos catenaryTerminalPos,
            boolean wiredHv,
            boolean wiredGnd
    ) {
    }

    public record TunnelBuildResult(
            int plainStartX,
            int plainEndX,
            int hoodStartX,
            int hoodEndX,
            int blocksPlaced
    ) {
    }

    /**
     * Places a {@code bullet_train:regen_absorber} at {@code absorberPos}, an adjacent CEE {@code ground_rod}
     * at {@code absorberPos.east(2)}, and connects Terminal 0 -&gt; {@code catenaryTerminalPos} (node 0) and
     * Terminal 1 -&gt; {@code ground_rod} (node 0) using CEE copper wire.
     */
    public static AbsorberPlacementResult placeAndWireAbsorber(
            ServerLevel level,
            BlockPos absorberPos,
            BlockPos catenaryTerminalPos
    ) {
        BlockPos gndPos = absorberPos.offset(0, 0, 2);
        level.setBlock(absorberPos, ModBlocks.REGEN_ABSORBER.get().defaultBlockState(), 3);
        level.setBlock(gndPos, CEEBlocks.GROUND_ROD.get().defaultBlockState(), 3);

        // Ensure CEE nodes exist on both newly placed electrical device blocks
        ModBlocks.REGEN_ABSORBER.get().ensureNodesExist(level, absorberPos, level.getBlockState(absorberPos));
        CEEBlocks.GROUND_ROD.get().ensureNodesExist(level, gndPos, level.getBlockState(gndPos));

        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        InWorldNode absorberHv = new InWorldNode(0, absorberPos);
        InWorldNode absorberGnd = new InWorldNode(1, absorberPos);
        InWorldNode catNode = new InWorldNode(0, catenaryTerminalPos);
        InWorldNode groundNode = new InWorldNode(0, gndPos);

        boolean wiredHv = true;
        if (!sd.isConnected(absorberHv, catNode)) {
            sd.connect(absorberHv, catNode, CEEWireTypes.COPPER.get());
        }
        boolean wiredGnd = true;
        if (!sd.isConnected(absorberGnd, groundNode)) {
            sd.connect(absorberGnd, groundNode, CEEWireTypes.COPPER.get());
        }
        return new AbsorberPlacementResult(absorberPos, gndPos, catenaryTerminalPos, wiredHv, wiredGnd);
    }

    /**
     * Inserts or removes a real CEE {@code creative_resistor} in series between two adjacent catenary
     * holders (default Feeder 2 {@code (1505,-54,-10) <-> (1545,-54,-10)}) to construct a reproducible
     * high-impedance feeder section for {@code 2B-T1} absorber activation ({@code > 15.5 kV}) and
     * overvoltage fade ({@code 18.0 -> 19.5 kV}, {@code <= 20.0 kV}) verification.
     */
    public static String setHighZFeederSection(
            ServerLevel level,
            BlockPos holderA,
            BlockPos holderB,
            boolean enable,
            double resistanceOhm
    ) {
        BlockPos resPos = new BlockPos(
                (holderA.getX() + holderB.getX()) / 2,
                holderA.getY(),
                holderA.getZ() + 2
        );
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        InWorldNode nodeA = new InWorldNode(0, holderA);
        InWorldNode nodeB = new InWorldNode(0, holderB);

        if (enable) {
            sd.removeCatenary(holderA, holderB);
            level.setBlock(resPos, CEEBlocks.CREATIVE_RESISTOR.get().defaultBlockState(), 3);
            CEEBlocks.CREATIVE_RESISTOR.get().ensureNodesExist(level, resPos, level.getBlockState(resPos));
            if (level.getBlockEntity(resPos) instanceof ResistorBlockEntity rbe) {
                rbe.setResistance(resistanceOhm);
            }
            ResistorDevice dev = DevicesSavedData.load(level).getDevice(resPos, ResistorDevice.class);
            if (dev != null && dev.properties != null) {
                dev.properties.resistance = resistanceOhm;
            }
            InWorldNode r0 = new InWorldNode(0, resPos);
            InWorldNode r1 = new InWorldNode(1, resPos);
            if (!sd.isConnected(nodeA, r0)) {
                sd.connect(nodeA, r0, CEEWireTypes.COPPER.get());
            }
            if (!sd.isConnected(r1, nodeB)) {
                sd.connect(r1, nodeB, CEEWireTypes.COPPER.get());
            }
            sd.setDirty();
            sd.wireSimulationState.reloadLazyConnections();
            return "ENABLED high-Z series creative_resistor (" + resistanceOhm + " Ohm) at " + resPos.toShortString()
                    + " between " + holderA.toShortString() + " and " + holderB.toShortString();
        } else {
            sd.removeNodes(resPos);
            level.setBlock(resPos, Blocks.AIR.defaultBlockState(), 3);
            sd.connectCatenary(holderA, holderB);
            sd.setDirty();
            sd.wireSimulationState.reloadLazyConnections();
            return "RESTORED direct catenary span " + holderA.toShortString() + " <-> " + holderB.toShortString()
                    + " (removed resistor at " + resPos.toShortString() + ")";
        }
    }

    public record ParallelLineResult(
            int lineNumber,
            int trackZ,
            BlockPos trackStart,
            BlockPos trackEnd,
            BlockPos substationTerminal,
            BlockPos absorberPos,
            String feederId,
            int catenarySpans
    ) {
    }

    /**
     * Builds a complete parallel straight +X test line (track + independent catenary + regen_absorber)
     * for Part 2 ({@code 2B-T4}) 3-consist simultaneous endurance testing.
     */
    public static ParallelLineResult buildPart2ParallelLine(
            ServerLevel level,
            int lineNumber,
            int startX,
            int length,
            int trackY,
            int trackZ,
            Block markerBlock
    ) {
        Phase0aTrackBuilder.BuildResult trackRes = Phase0aTrackBuilder.buildStraightTrackX(
                level,
                new BlockPos(startX, trackY, trackZ),
                length
        );

        Block rawHolder = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("electroenergetics", "catenary_holder"));
        if (!(rawHolder instanceof CatenaryHolderBlock holderBlock)) {
            throw new IllegalStateException("Missing electroenergetics:catenary_holder");
        }
        BlockState holderState = holderBlock.defaultBlockState();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);

        int holderY = trackY + 6; // y = -60 + 6 = -54 (exact match to Line 1)
        List<BlockPos> holders = new ArrayList<>();
        int endX = startX + length - 15;
        for (int x = startX + 5; x <= endX; x += 40) {
            holders.add(new BlockPos(x, holderY, trackZ));
        }
        for (int i = 0; i < holders.size(); i++) {
            placeCatenaryMast(level, sd, holderState, holders.get(i), trackY, trackZ, i == 0 ? markerBlock : null);
        }
        int spans = connectCatenaryChain(sd, holders);

        BlockPos termPos = holders.get(0);
        BlockPos absorberCatPos = holders.size() > 1 ? holders.get(1) : termPos;
        BlockPos absorberPos = new BlockPos(absorberCatPos.getX(), trackY + 1, trackZ + 6);
        placeAndWireAbsorber(level, absorberPos, absorberCatPos);

        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();

        FeederTopologyIndex idx = new FeederTopologyIndex();
        idx.refresh(sd, null, level.getServer().getTickCount(), true);
        String feederId = idx.resolveFeederId(sd, new InWorldNode(0, termPos));

        return new ParallelLineResult(
                lineNumber,
                trackZ,
                trackRes.startPos(),
                trackRes.endPos(),
                termPos,
                absorberPos,
                feederId,
                spans
        );
    }

    /**
     * Extends straight +X tracks and catenary along Lines 1, 2, 3 ({@code z = -10, +10, +30}) WITHOUT
     * pre-generating lateral halo chunks ({@code |dz| > 0}), leaving the +/-12 chunk propagation zone
     * genuinely ungenerated for {@code 2B-T4} {@code *_ungen} testing.
     */
    public static String pregenBoxChunks(ServerLevel level, int minX, int maxX, int minZ, int maxZ) {
        int minCx = minX >> 4;
        int maxCx = maxX >> 4;
        int minCz = minZ >> 4;
        int maxCz = maxZ >> 4;
        int count = 0;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
                count++;
            }
        }
        return "Pregenerated " + count + " FULL chunks covering X=[" + minX + ".." + maxX + "], Z=[" + minZ + ".." + maxZ + "]";
    }

    public static String extendUngenCorridors(ServerLevel level, int startX, int length, int trackY) {
        Block rawTrack = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "track"));
        Block rawHolder = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("electroenergetics", "catenary_holder"));
        if (!(rawTrack instanceof TrackBlock trackBlock) || !(rawHolder instanceof CatenaryHolderBlock)) {
            throw new IllegalStateException("Missing create:track or electroenergetics:catenary_holder");
        }
        BlockState trackState = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.XO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        BlockState ballast = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState holderState = rawHolder.defaultBlockState();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);

        int[] lineZs = new int[]{-10, 10, 30};
        int holderY = trackY + 6;
        int totalSpans = 0;

        for (int trackZ : lineZs) {
            // Load ONLY the exact track chunk column (cz = trackZ >> 4), never lateral halo chunks
            int cz = trackZ >> 4;
            int minCx = (startX - 40) >> 4;
            int maxCx = (startX + length) >> 4;
            for (int cx = minCx; cx <= maxCx; cx++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
            }
            for (int x = startX; x < startX + length; x++) {
                BlockPos tp = new BlockPos(x, trackY, trackZ);
                BlockPos bp = new BlockPos(x, trackY - 1, trackZ);
                var chunk = level.getChunk(x >> 4, cz);
                if (!chunk.getBlockState(bp).isSolidRender(level, bp)) {
                    setBlockRawNoTick(chunk, bp, ballast);
                }
                // Write directly to LevelChunkSection without invoking BlockState#onPlace (which would
                // schedule 60,000 deferred LevelTicks TrackBlock#tick bombs on unloaded/non-ticking chunks).
                // Explicit TrackPropagator.onRailAdded below registers the full track into TrackGraph offline.
                setBlockRawNoTick(chunk, tp, trackState);
            }
            // Connect cleanly to existing western track at startX - 1
            TrackPropagator.onRailAdded(level, new BlockPos(startX - 1, trackY, trackZ), trackState);
            for (int i = 0; i < length; i += 16) {
                TrackPropagator.onRailAdded(level, new BlockPos(startX + i, trackY, trackZ), trackState);
            }
            TrackPropagator.onRailAdded(level, new BlockPos(startX + length - 1, trackY, trackZ), trackState);

            // Extend catenary from the actual easternmost existing holder <= startX (scans back up to 400 b)
            int anchorX = -1;
            for (int sx = startX; sx >= Math.max(0, startX - 400); sx--) {
                if (level.getBlockState(new BlockPos(sx, holderY, trackZ)).is(rawHolder)) {
                    anchorX = sx;
                    break;
                }
            }
            if (anchorX < 0) {
                anchorX = ((startX - 5) / 40) * 40 + 5;
            }
            List<BlockPos> holders = new ArrayList<>();
            BlockPos anchorPos = new BlockPos(anchorX, holderY, trackZ);
            if (!level.getBlockState(anchorPos).is(rawHolder)) {
                placeCatenaryMastRawNoTick(level, sd, holderState, anchorPos, trackY, trackZ);
            }
            holders.add(anchorPos);
            for (int x = anchorX + 40; x <= startX + length - 10; x += 40) {
                BlockPos hp = new BlockPos(x, holderY, trackZ);
                placeCatenaryMastRawNoTick(level, sd, holderState, hp, trackY, trackZ);
                holders.add(hp);
            }
            totalSpans += connectCatenaryChain(sd, holders);
        }

        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        return "Extended 3 parallel ungen-halo corridors (z=-10,+10,+30) from x=" + startX + " to x=" + (startX + length)
                + " (+" + totalSpans + " catenary spans; lateral +/-12 chunk halo kept ungenerated)";
    }

    private static void setBlockRawNoTick(net.minecraft.world.level.chunk.LevelChunk chunk, BlockPos pos, BlockState state) {
        int secIdx = chunk.getSectionIndex(pos.getY());
        chunk.getSection(secIdx).setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
        chunk.setUnsaved(true);
    }

    private static void placeCatenaryMastRawNoTick(
            ServerLevel level,
            InfrastructureSavedData sd,
            BlockState holderState,
            BlockPos holderPos,
            int trackY,
            int trackZ
    ) {
        setBlockRawNoTick(level.getChunk(holderPos.getX() >> 4, holderPos.getZ() >> 4), holderPos, holderState);
        sd.registerOrUpdateNodes(holderPos, List.of(0));
        int mastZ = trackZ + 4;
        BlockState mast = Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState();
        BlockState arm = Blocks.IRON_BARS.defaultBlockState();
        BlockPos fnd = new BlockPos(holderPos.getX(), trackY - 1, mastZ);
        var mastChunk = level.getChunk(fnd.getX() >> 4, fnd.getZ() >> 4);
        if (!mastChunk.getBlockState(fnd).isSolidRender(level, fnd)) {
            setBlockRawNoTick(mastChunk, fnd, Blocks.SMOOTH_STONE.defaultBlockState());
        }
        for (int y = trackY; y <= holderPos.getY() + 1; y++) {
            setBlockRawNoTick(mastChunk, new BlockPos(holderPos.getX(), y, mastZ), mast);
        }
        for (int z = Math.min(holderPos.getZ(), mastZ); z < Math.max(holderPos.getZ(), mastZ); z++) {
            BlockPos ap = new BlockPos(holderPos.getX(), holderPos.getY() + 1, z);
            setBlockRawNoTick(level.getChunk(ap.getX() >> 4, ap.getZ() >> 4), ap, arm);
        }
    }

    private static void placeCatenaryMast(
            ServerLevel level,
            InfrastructureSavedData sd,
            BlockState holderState,
            BlockPos holderPos,
            int trackY,
            int trackZ,
            @Nullable Block markerBlock
    ) {
        level.setBlock(holderPos, holderState, Block.UPDATE_ALL);
        sd.registerOrUpdateNodes(holderPos, List.of(0));
        int mastZ = trackZ + 4;
        BlockState mast = Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState();
        BlockState arm = Blocks.IRON_BARS.defaultBlockState();
        BlockPos fnd = new BlockPos(holderPos.getX(), trackY - 1, mastZ);
        if (!level.getBlockState(fnd).isSolidRender(level, fnd)) {
            level.setBlock(fnd, Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        for (int y = trackY; y <= holderPos.getY() + 1; y++) {
            BlockPos p = new BlockPos(holderPos.getX(), y, mastZ);
            level.setBlock(p, (y == trackY && markerBlock != null) ? markerBlock.defaultBlockState() : mast, Block.UPDATE_CLIENTS);
        }
        for (int z = Math.min(holderPos.getZ(), mastZ); z < Math.max(holderPos.getZ(), mastZ); z++) {
            level.setBlock(new BlockPos(holderPos.getX(), holderPos.getY() + 1, z), arm, Block.UPDATE_CLIENTS);
        }
    }

    private static int connectCatenaryChain(InfrastructureSavedData sd, List<BlockPos> holders) {
        Set<CatenaryConnection> existing = sd.getAllCatenaryConnections();
        int spans = 0;
        for (int i = 0; i < holders.size() - 1; i++) {
            BlockPos a = holders.get(i);
            BlockPos b = holders.get(i + 1);
            if (!existing.contains(new CatenaryConnection(a, b)) && !existing.contains(new CatenaryConnection(b, a))) {
                sd.connectCatenary(a, b);
            }
            spans++;
        }
        return spans;
    }

    /**
     * Builds two test tunnels along the straight test track ({@code y = trackY, z = trackZ}):
     * <ol>
     *   <li><b>Plain Tunnel ({@code x = 420..540}, 120 blocks):</b> solid stone box enclosing walls at
     *       {@code z +/- 3} and roof at {@code trackY + 8} (leaving clear space for {@code trackY + 6} catenary).</li>
     *   <li><b>Hooded Shinkansen Tunnel ({@code x = 920..1040}, 120 blocks):</b> identical interior bore
     *       preceded by a 20-block flared &amp; slatted acoustic portal hood ({@code x = 900..920}) with
     *       expanded {@code z +/- 5}, {@code trackY + 10} arch, alternating roof relief vents, and copper-grate
     *       / wool acoustic lining (symmetric on both ends for bidirectional testing).</li>
     * </ol>
     */
    public static TunnelBuildResult buildTestTunnels(ServerLevel level, int trackY, int trackZ) {
        int plainStart = 420;
        int plainEnd = 540;
        int hoodStart = 920;
        int hoodEnd = 1040;
        int placed = 0;

        BlockState wall = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState roof = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState hoodAcoustic = Blocks.GRAY_WOOL.defaultBlockState();
        BlockState hoodGrate = Blocks.COPPER_GRATE.defaultBlockState();

        // 1. Plain tunnel bore: x = 420..540, walls at z +/- 3 (y..y+8), roof at y+8 (z-3..z+3)
        for (int x = plainStart; x <= plainEnd; x++) {
            for (int dy = 0; dy <= 8; dy++) {
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ - 3), wall);
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ + 3), wall);
            }
            for (int dz = -2; dz <= 2; dz++) {
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + 8, trackZ + dz), roof);
            }
        }

        // 2. Hooded tunnel bore: x = 920..1040 (identical interior blockage cross-section as plain tunnel)
        for (int x = hoodStart; x <= hoodEnd; x++) {
            for (int dy = 0; dy <= 8; dy++) {
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ - 3), wall);
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ + 3), wall);
            }
            for (int dz = -2; dz <= 2; dz++) {
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + 8, trackZ + dz), roof);
            }
        }

        // 3. Flared + Slatted + Acoustic Shinkansen Portal Hoods at BOTH ends (x=900..919 and x=1041..1060)
        placed += buildPortalHoodSection(level, 900, 919, trackY, trackZ, hoodAcoustic, hoodGrate, roof);
        placed += buildPortalHoodSection(level, 1041, 1060, trackY, trackZ, hoodAcoustic, hoodGrate, roof);

        return new TunnelBuildResult(plainStart, plainEnd, hoodStart, hoodEnd, placed);
    }

    private static int buildPortalHoodSection(
            ServerLevel level,
            int xStart,
            int xEnd,
            int trackY,
            int trackZ,
            BlockState acousticWall,
            BlockState grate,
            BlockState roof
    ) {
        int placed = 0;
        for (int x = xStart; x <= xEnd; x++) {
            boolean isSlit = ((x - xStart) % 4) < 2; // Alternating 2-block relief slits in portal roof
            for (int dy = 0; dy <= 10; dy++) {
                BlockState sideBlock = (dy >= 2 && dy <= 5) ? acousticWall : roof;
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ - 5), sideBlock);
                placed += setIfAirOrTunnel(level, new BlockPos(x, trackY + dy, trackZ + 5), sideBlock);
            }
            for (int dz = -4; dz <= 4; dz++) {
                BlockPos rp = new BlockPos(x, trackY + 10, trackZ + dz);
                if (isSlit && Math.abs(dz) <= 2) {
                    // Open pressure-relief vent slit lined with copper grate at outer edges
                    level.setBlock(rp, Blocks.AIR.defaultBlockState(), 3);
                } else {
                    placed += setIfAirOrTunnel(level, rp, Math.abs(dz) == 3 ? grate : roof);
                }
            }
        }
        return placed;
    }

    private static int setIfAirOrTunnel(ServerLevel level, BlockPos pos, BlockState target) {
        BlockState existing = level.getBlockState(pos);
        if (existing.isAir()
                || existing.is(Blocks.STONE_BRICKS)
                || existing.is(Blocks.SMOOTH_STONE)
                || existing.is(Blocks.GRAY_WOOL)
                || existing.is(Blocks.COPPER_GRATE)) {
            level.setBlock(pos, target, 3);
            return 1;
        }
        return 0;
    }
}
