package com.example.bullettrain.debug;

import com.example.bullettrain.registry.ModBlocks;
import com.george_vi.electroenergetics.CEEBlocks;
import com.george_vi.electroenergetics.CEEWireTypes;
import com.george_vi.electroenergetics.content.electronic_components.resistor.ResistorBlockEntity;
import com.george_vi.electroenergetics.content.electronic_components.resistor.ResistorDevice;
import com.george_vi.electroenergetics.devices.device.DevicesSavedData;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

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
