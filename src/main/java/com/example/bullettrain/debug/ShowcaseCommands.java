package com.example.bullettrain.debug;

import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.registry.ModItems;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackShape;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Daylight exhibition helper for Stage 3D-1 visual review:
 * {@code /btdebug showcase models} or {@code /btdebug showcase models <x> <y> <z>}.
 *
 * <p>Places all 9 refreshed Stage 3D-1 blocks/items cleanly on a daylight exhibition pad with labels,
 * refusing execution if any consist is moving or telemetry recording is active.
 */
public final class ShowcaseCommands {
    private final Phase0aOrchestrator orchestrator;

    public ShowcaseCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("showcase")
                                .then(Commands.literal("models")
                                        .executes(ctx -> buildShowcaseNearPlayer(ctx.getSource()))
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .executes(ctx -> buildShowcaseAt(
                                                                        ctx.getSource(),
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z")
                                                                )))))))
        );
    }

    private int buildShowcaseNearPlayer(CommandSourceStack source) {
        BlockPos origin = BlockPos.containing(source.getPosition()).offset(-14, 0, -8);
        return buildShowcaseAt(source, origin.getX(), origin.getY(), origin.getZ());
    }

    private int buildShowcaseAt(CommandSourceStack source, int ox, int oy, int oz) {
        if (orchestrator.isAnyRecordingActive()) {
            source.sendFailure(Component.literal("[Showcase] Refused while telemetry recording is active."));
            return 0;
        }
        if (orchestrator.isAnyConsistMoving()) {
            source.sendFailure(Component.literal("[Showcase] Refused while a train is moving (zero BlockState writes during motion)."));
            return 0;
        }

        ServerLevel level = source.getLevel();
        level.setDayTime(6000L);
        level.setWeatherParameters(12000, 0, false, false);

        // Clear exhibition volume & build clean smooth-stone floor pad (30 x 11)
        for (int dx = 0; dx <= 29; dx++) {
            for (int dz = 0; dz <= 10; dz++) {
                BlockPos floor = new BlockPos(ox + dx, oy - 1, oz + dz);
                level.setBlock(floor, Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_ALL);
                for (int dy = 0; dy <= 7; dy++) {
                    level.setBlock(new BlockPos(ox + dx, oy + dy, oz + dz), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }
        // Subtle light-gray backdrop wall behind exhibition row for crisp silhouette readability
        for (int dx = 0; dx <= 29; dx++) {
            for (int dy = 0; dy <= 5; dy++) {
                level.setBlock(new BlockPos(ox + dx, oy + dy, oz), Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(), Block.UPDATE_ALL);
            }
        }

        int rowZ = oz + 4;

        // 1. High-Speed Slab Track (5-block straight section along Z) + 2. Transponder beside/on track
        BlockState hst = ModBlocks.HIGH_SPEED_TRACK.get().defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.ZO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        for (int dz = 2; dz <= 7; dz++) {
            level.setBlock(new BlockPos(ox + 3, oy, oz + dz), hst, Block.UPDATE_ALL);
        }
        placePedestalWithSign(level, ox + 3, oy, oz + 8, "high_speed_track", "Concrete Slab");
        level.setBlock(new BlockPos(ox + 6, oy, rowZ), ModBlocks.TRANSPONDER.get().defaultBlockState(), Block.UPDATE_ALL);
        placeLabelSign(level, ox + 6, oy, rowZ + 2, "transponder", "ATC Balise");

        // 3. Pantograph (roof-height pedestal, front & side angles)
        level.setBlock(new BlockPos(ox + 9, oy, rowZ), Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(ox + 9, oy + 1, rowZ), Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(ox + 9, oy + 2, rowZ),
                ModBlocks.PANTOGRAPH.get().defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH),
                Block.UPDATE_ALL);
        placeSignOnSouth(level, ox + 9, oy, rowZ, "pantograph", "Single-Arm");

        // 4. Bogey Pantograph (roof-height pedestal, side-by-side comparison)
        level.setBlock(new BlockPos(ox + 12, oy, rowZ), Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(ox + 12, oy + 1, rowZ), Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(ox + 12, oy + 2, rowZ),
                ModBlocks.BOGEY_PANTOGRAPH.get().defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.EAST),
                Block.UPDATE_ALL);
        placeSignOnSouth(level, ox + 12, oy, rowZ, "bogey_pantograph", "Bogey-Direct");

        // 5. Traction Motor (front + side orientation pair)
        level.setBlock(new BlockPos(ox + 15, oy, rowZ),
                ModBlocks.TRACTION_MOTOR.get().defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH),
                Block.UPDATE_ALL);
        level.setBlock(new BlockPos(ox + 17, oy, rowZ),
                ModBlocks.TRACTION_MOTOR.get().defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.EAST),
                Block.UPDATE_ALL);
        placeLabelSign(level, ox + 16, oy, rowZ + 2, "traction_motor", "Front & Side");

        // 6. Train Computer
        level.setBlock(new BlockPos(ox + 20, oy, rowZ), ModBlocks.TRAIN_COMPUTER.get().defaultBlockState(), Block.UPDATE_ALL);
        placeLabelSign(level, ox + 20, oy, rowZ + 2, "train_computer", "ATC/ATO Brass");

        // 7. Compact UPS
        level.setBlock(new BlockPos(ox + 22, oy, rowZ), ModBlocks.COMPACT_UPS.get().defaultBlockState(), Block.UPDATE_ALL);
        placeLabelSign(level, ox + 22, oy, rowZ + 2, "compact_ups", "10s Backup");

        // 8. Regen Absorber
        level.setBlock(new BlockPos(ox + 24, oy, rowZ), ModBlocks.REGEN_ABSORBER.get().defaultBlockState(), Block.UPDATE_ALL);
        placeLabelSign(level, ox + 24, oy, rowZ + 2, "regen_absorber", "HV Resistor");

        // 9. Catenary Stringer (displayed in GlowItemFrame on pedestal + given to player)
        BlockPos framePedestal = new BlockPos(ox + 27, oy + 1, rowZ);
        level.setBlock(new BlockPos(ox + 27, oy, rowZ), Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(framePedestal, Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        placeSignOnSouth(level, ox + 27, oy, rowZ, "catenary_stringer", "3D Tool");

        GlowItemFrame frame = new GlowItemFrame(level, framePedestal.south(), Direction.SOUTH);
        frame.setItem(new ItemStack(ModItems.CATENARY_STRINGER.get()), false);
        level.addFreshEntity(frame);

        if (source.getEntity() instanceof ServerPlayer player) {
            ItemStack stringer = new ItemStack(ModItems.CATENARY_STRINGER.get());
            if (!player.getInventory().contains(stringer)) {
                player.getInventory().add(stringer);
            }
        }

        source.sendSuccess(
                () -> Component.literal(String.format(
                        "[Showcase] Built Stage 3D-1 9-model daylight exhibition at (%d, %d, %d) .. (%d, %d, %d). "
                                + "Stand near (%d, %d, %d) facing NORTH for best overview.",
                        ox, oy, oz, ox + 29, oy + 5, oz + 10,
                        ox + 15, oy + 2, oz + 12
                )),
                true
        );
        return 1;
    }

    private static void placePedestalWithSign(ServerLevel level, int x, int y, int z, String line1, String line2) {
        BlockPos p = new BlockPos(x, y, z);
        level.setBlock(p, Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        placeSignOnSouth(level, x, y, z, line1, line2);
    }

    private static void placeLabelSign(ServerLevel level, int x, int y, int z, String line1, String line2) {
        BlockPos p = new BlockPos(x, y - 1, z);
        level.setBlock(p, Blocks.POLISHED_ANDESITE.defaultBlockState(), Block.UPDATE_ALL);
        BlockPos sp = new BlockPos(x, y, z);
        level.setBlock(sp, Blocks.SPRUCE_SIGN.defaultBlockState(), Block.UPDATE_ALL);
        writeSignText(level, sp, line1, line2);
    }

    private static void placeSignOnSouth(ServerLevel level, int x, int y, int z, String line1, String line2) {
        BlockPos sp = new BlockPos(x, y, z + 1);
        level.setBlock(sp, Blocks.SPRUCE_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.SOUTH), Block.UPDATE_ALL);
        writeSignText(level, sp, line1, line2);
    }

    private static void writeSignText(ServerLevel level, BlockPos pos, String line1, String line2) {
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sbe) {
            SignText text = sbe.getFrontText()
                    .setMessage(0, Component.literal(line1))
                    .setMessage(1, Component.literal(line2));
            sbe.setText(text, true);
            sbe.setChanged();
        }
    }
}
