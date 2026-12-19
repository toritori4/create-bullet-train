package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.FeederTopologyIndex;
import com.example.bullettrain.catenary.CatenaryDeploymentService;
import com.example.bullettrain.catenary.CatenaryStringerManager;
import com.example.bullettrain.catenary.TrackPathTracer;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.item.CatenaryStringerState;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.track.CantEdgeConfig;
import com.example.bullettrain.track.HighSpeedTrackSavedData;
import com.example.bullettrain.track.ModTrackMaterials;
import com.george_vi.electroenergetics.CEEBlocks;
import com.george_vi.electroenergetics.CEEItems;
import com.george_vi.electroenergetics.CEEWireTypes;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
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
import net.createmod.catnip.data.Couple;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Automated verification and operator commands for Phase 3 Stage 3B ({@code /btdebug phase3b ...}).
 */
public final class Phase3bCommands {
    private static final UUID CONSOLE_TX_OWNER = UUID.fromString("3b000000-0000-4000-8000-000000000001");
    private static final GameProfile SURVIVAL_TEST_PROFILE = new GameProfile(
            UUID.fromString("3b000000-0000-4000-8000-000000000002"),
            "bt_phase3b_survival"
    );

    private final Phase0aOrchestrator orchestrator;

    public Phase3bCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase3b")
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
                                                .executes(ctx -> startRecording(ctx.getSource(), StringArgumentType.getString(ctx, "test_id"), 1))
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .executes(ctx -> startRecording(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "test_id"),
                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                        )))))
                                .then(Commands.literal("stop")
                                        .executes(ctx -> stopRecording(ctx.getSource())))
                                .then(Commands.literal("status")
                                        .executes(ctx -> showStatus(ctx.getSource())))
                                .then(Commands.literal("deploy")
                                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                                        .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                                        .then(Commands.argument("conn", StringArgumentType.word())
                                                                                                .then(Commands.argument("sup", StringArgumentType.word())
                                                                                                        .then(Commands.argument("height", IntegerArgumentType.integer(5, 1038))
                                                                                                                .executes(ctx -> executeDeploy(
                                                                                                                        ctx.getSource(),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "z2"),
                                                                                                                        StringArgumentType.getString(ctx, "conn"),
                                                                                                                        StringArgumentType.getString(ctx, "sup"),
                                                                                                                        IntegerArgumentType.getInteger(ctx, "height"),
                                                                                                                        null, null, 1
                                                                                                                ))
                                                                                                                .then(Commands.argument("mast_block", StringArgumentType.string())
                                                                                                                        .then(Commands.argument("log_test_id", StringArgumentType.word())
                                                                                                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                                                                                                        .executes(ctx -> executeDeploy(
                                                                                                                                                ctx.getSource(),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "z2"),
                                                                                                                                                StringArgumentType.getString(ctx, "conn"),
                                                                                                                                                StringArgumentType.getString(ctx, "sup"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "height"),
                                                                                                                                                StringArgumentType.getString(ctx, "mast_block"),
                                                                                                                                                StringArgumentType.getString(ctx, "log_test_id"),
                                                                                                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                                                                                                        )))))))))))))))
                                .then(Commands.literal("undo")
                                        .executes(ctx -> executeUndo(ctx.getSource(), null, 1))
                                        .then(Commands.argument("log_test_id", StringArgumentType.word())
                                                .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                        .executes(ctx -> executeUndo(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "log_test_id"),
                                                                IntegerArgumentType.getInteger(ctx, "run_no")
                                                        )))))
                                .then(Commands.literal("survival_test")
                                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                                        .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                                        .then(Commands.argument("sup", StringArgumentType.word())
                                                                                                .then(Commands.argument("sufficient", BoolArgumentType.bool())
                                                                                                        .then(Commands.argument("mast_block", StringArgumentType.string())
                                                                                                                .then(Commands.argument("log_test_id", StringArgumentType.word())
                                                                                                                        .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                                                                                                .executes(ctx -> executeSurvivalTest(
                                                                                                                                        ctx.getSource(),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "z2"),
                                                                                                                                        StringArgumentType.getString(ctx, "sup"),
                                                                                                                                        BoolArgumentType.getBool(ctx, "sufficient"),
                                                                                                                                        StringArgumentType.getString(ctx, "mast_block"),
                                                                                                                                        StringArgumentType.getString(ctx, "log_test_id"),
                                                                                                                                        IntegerArgumentType.getInteger(ctx, "run_no")
                                                                                                                                ))))))))))))))
                                .then(Commands.literal("clear_corridor")
                                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                                        .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                                        .executes(ctx -> clearCorridor(
                                                                                                ctx.getSource(),
                                                                                                IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z2")
                                                                                        )))))))))
                                .then(Commands.literal("build_curve_spur")
                                        .then(Commands.argument("start_x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("cant_deg", DoubleArgumentType.doubleArg(0.0, 12.0))
                                                                        .executes(ctx -> buildCurveSpur(
                                                                                ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "start_x"),
                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                DoubleArgumentType.getDouble(ctx, "cant_deg")
                                                                        )))))))
                                .then(Commands.literal("restore_straight")
                                        .then(Commands.argument("start_x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .executes(ctx -> restoreStraight(
                                                                        ctx.getSource(),
                                                                        IntegerArgumentType.getInteger(ctx, "start_x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z")
                                                                ))))))
                                .then(Commands.literal("link_holder")
                                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                                        .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                                        .executes(ctx -> linkHolders(
                                                                                                ctx.getSource(),
                                                                                                IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z2")
                                                                                        )))))))))
                                .then(Commands.literal("reconnect_substation2")
                                        .executes(ctx -> reconnectSubstation2(ctx.getSource()))))
        );
    }

    private int startRecording(CommandSourceStack source, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase3bRecording(source.getServer(), testId, runNo);
            source.sendSuccess(() -> Component.literal("[Phase3B] Started driving CSV logging: " + file), true);
            return 1;
        } catch (IOException e) {
            source.sendFailure(Component.literal("[Phase3B] Failed to start logging: " + e.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack source) {
        Path closed = orchestrator.stopPhase3aRecording();
        source.sendSuccess(() -> Component.literal(closed != null
                ? "[Phase3B] Stopped CSV logging: " + closed
                : "[Phase3B] No active CSV logging."), true);
        return 1;
    }

    private int showStatus(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        int spans = sd.getAllCatenaryConnections().size();
        boolean hasTx = CatenaryStringerManager.peekTransaction(CONSOLE_TX_OWNER) != null;
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] max_dist=%d straight_span=%d cee_max=%d sagitta=%.2f air_gap=%d wire_per_span=%d total_catenary_spans=%d console_undo_ready=%s tick_ms=%.2f",
                Phase3Config.stringerMaxDeployDistanceBlocks(),
                Phase3Config.stringerStraightSpanBlocks(),
                TrackPathTracer.getCeeMaxCatenarySpan(),
                Phase3Config.stringerMaxSagittaBlocks(),
                Phase3Config.stringerAirSectionGapBlocks(),
                Phase3Config.stringerCopperWirePerSpan(),
                spans,
                hasTx,
                orchestrator.lastServerTickMs()
        )), false);
        return 1;
    }

    private int executeDeploy(
            CommandSourceStack source,
            int x1, int y1, int z1,
            int x2, int y2, int z2,
            String connRaw,
            String supRaw,
            int heightOffset,
            @Nullable String mastBlockId,
            @Nullable String logTestId,
            int runNo
    ) {
        ServerLevel level = source.getLevel();
        MinecraftServer server = source.getServer();
        CatenaryStringerState.ConnectionMode conn = CatenaryStringerState.ConnectionMode.parse(connRaw);
        CatenaryStringerState.SupportMode sup = CatenaryStringerState.SupportMode.parse(supRaw);
        Block mastBlock = resolveMastBlockArg(mastBlockId);
        Block armBlock = CatenaryDeploymentService.resolveArmBlock();

        BlockPos p1 = new BlockPos(x1, y1, z1);
        BlockPos p2 = new BlockPos(x2, y2, z2);
        CatenaryStringerState.AnchorSelection a1 = CatenaryStringerState.AnchorSelection.trackBlock(
                level.dimension().location(), p1, Vec3.atCenterOf(p1));
        CatenaryStringerState.AnchorSelection a2 = CatenaryStringerState.AnchorSelection.trackBlock(
                level.dimension().location(), p2, Vec3.atCenterOf(p2));

        long t0 = System.nanoTime();
        TrackPathTracer.DeploymentPlan plan = TrackPathTracer.planDeployment(
                level, a1, a2, conn, sup, heightOffset, mastBlock, armBlock
        );

        if (!plan.isValid()) {
            double execMs = (System.nanoTime() - t0) / 1_000_000.0;
            if (logTestId != null && !logTestId.isEmpty()) {
                tryWriteOpsRow(server, logTestId, runNo, true, new Phase3bTelemetryLogger.OpsRow(
                        server.getTickCount(), logTestId, "DEPLOY_REJECTED", plan.status().name(), false,
                        conn.getSerializedName(), sup.getSerializedName(), heightOffset,
                        plan.totalLengthBlocks(), plan.maxAllowedDistanceBlocks(),
                        plan.minCurvatureRadius(), plan.minSpanBlocks(), plan.maxSpanBlocks(),
                        plan.maxChordHorizErrBlocks(), plan.maxChordVertErrBlocks(),
                        0, 0, 0, 0, 0, false, 0, false, true, execMs, orchestrator.lastServerTickMs(),
                        0, 0, 0, 0, 0, true
                ));
            }
            source.sendSuccess(() -> Component.literal(String.format(
                    Locale.ROOT,
                    "[Phase3B] Deploy rejected: status=%s len=%.1f max=%d msg=%s",
                    plan.status().name(), plan.totalLengthBlocks(), plan.maxAllowedDistanceBlocks(), plan.message()
            )), true);
            return 0;
        }

        CatenaryDeploymentService.DeployResult res = CatenaryDeploymentService.deploy(
                level, null, plan, orchestrator.ceeBridge(), true
        );
        if (res.success() && res.undoTransaction() != null) {
            CatenaryStringerManager.recordExternalTransaction(CONSOLE_TX_OWNER, res.undoTransaction());
        }

        int distinctFeeders = countDistinctFeeders(level, plan.holders());
        double execMs = (System.nanoTime() - t0) / 1_000_000.0;

        if (logTestId != null && !logTestId.isEmpty()) {
            tryWriteOpsRow(server, logTestId, runNo, true, new Phase3bTelemetryLogger.OpsRow(
                    server.getTickCount(), logTestId, "DEPLOY", res.reasonCode(), res.success(),
                    conn.getSerializedName(), sup.getSerializedName(), heightOffset,
                    plan.totalLengthBlocks(), plan.maxAllowedDistanceBlocks(),
                    plan.minCurvatureRadius(), plan.minSpanBlocks(), plan.maxSpanBlocks(),
                    plan.maxChordHorizErrBlocks(), plan.maxChordVertErrBlocks(),
                    plan.tunnelHoldersCount(), plan.outdoorHoldersCount(),
                    res.holdersPlaced(), res.spansConnected(), res.supportBlocksPlaced(),
                    plan.airSectionGap() != null, distinctFeeders,
                    false, true, execMs, orchestrator.lastServerTickMs(),
                    0, 0, 0, 0, 0, true
            ));
        }

        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] Deploy %s: len=%.1fb minR=%.1f span=%.1f..%.1f err(h=%.3f,v=%.3f) holders=%d(tun=%d,out=%d) spans=%d sup=%d airGap=%s feeders=%d time=%.2fms",
                res.success() ? "OK" : "FAIL:" + res.reasonCode(),
                plan.totalLengthBlocks(),
                Double.isFinite(plan.minCurvatureRadius()) ? plan.minCurvatureRadius() : 9999.0,
                plan.minSpanBlocks(), plan.maxSpanBlocks(),
                plan.maxChordHorizErrBlocks(), plan.maxChordVertErrBlocks(),
                res.holdersPlaced(), plan.tunnelHoldersCount(), plan.outdoorHoldersCount(),
                res.spansConnected(), res.supportBlocksPlaced(),
                plan.airSectionGap() != null, distinctFeeders, execMs
        )), true);
        return res.success() ? 1 : 0;
    }

    private int executeUndo(CommandSourceStack source, @Nullable String logTestId, int runNo) {
        ServerLevel level = source.getLevel();
        MinecraftServer server = source.getServer();
        CatenaryDeploymentService.UndoTransaction tx = CatenaryStringerManager.peekTransaction(CONSOLE_TX_OWNER);
        if (tx == null) {
            source.sendFailure(Component.literal("[Phase3B] No console deployment transaction to undo."));
            return 0;
        }

        long t0 = System.nanoTime();
        CatenaryDeploymentService.UndoResult res = CatenaryDeploymentService.undo(
                level, null, tx, orchestrator.ceeBridge()
        );
        if (res.success()) {
            CatenaryStringerManager.popExternalTransaction(CONSOLE_TX_OWNER);
        }
        int[] leftovers = countLeftoversAfterUndo(level, tx);
        double execMs = (System.nanoTime() - t0) / 1_000_000.0;

        if (logTestId != null && !logTestId.isEmpty()) {
            tryWriteOpsRow(server, logTestId, runNo, false, new Phase3bTelemetryLogger.OpsRow(
                    server.getTickCount(), logTestId, "UNDO", res.reasonCode(), res.success(),
                    "normal", "auto_tunnel", 6,
                    0.0, Phase3Config.stringerMaxDeployDistanceBlocks(),
                    999999.0, 0.0, 0.0, 0.0, 0.0,
                    0, 0, 0, 0, 0, false, 0, false, true, execMs, orchestrator.lastServerTickMs(),
                    res.spansRemoved(), res.holdersRemoved(), res.supportsRemoved(),
                    leftovers[0], leftovers[1], true
            ));
        }

        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] Undo %s: spans=%d holders=%d supports=%d skipped=%d leftovers(blocks=%d,wires=%d) time=%.2fms",
                res.success() ? "OK" : "FAIL:" + res.reasonCode(),
                res.spansRemoved(), res.holdersRemoved(), res.supportsRemoved(),
                res.skippedModifiedBlocks(), leftovers[0], leftovers[1], execMs
        )), true);
        return res.success() ? 1 : 0;
    }

    /**
     * Executes a full real-inventory survival test using a NeoForge {@link FakePlayer} in SURVIVAL mode:
     * validates either (a) insufficient-material strict refusal (0 blocks placed), or (b) exact consumption
     * + deployment + Undo zero-leftover &amp; 100% material refund!
     */
    private int executeSurvivalTest(
            CommandSourceStack source,
            int x1, int y1, int z1,
            int x2, int y2, int z2,
            String supRaw,
            boolean sufficient,
            String mastBlockId,
            String logTestId,
            int runNo
    ) {
        ServerLevel level = source.getLevel();
        MinecraftServer server = source.getServer();
        CatenaryStringerState.SupportMode sup = CatenaryStringerState.SupportMode.parse(supRaw);
        Block mastBlock = resolveMastBlockArg(mastBlockId);
        Block armBlock = CatenaryDeploymentService.resolveArmBlock();

        BlockPos p1 = new BlockPos(x1, y1, z1);
        BlockPos p2 = new BlockPos(x2, y2, z2);
        CatenaryStringerState.AnchorSelection a1 = CatenaryStringerState.AnchorSelection.trackBlock(
                level.dimension().location(), p1, Vec3.atCenterOf(p1));
        CatenaryStringerState.AnchorSelection a2 = CatenaryStringerState.AnchorSelection.trackBlock(
                level.dimension().location(), p2, Vec3.atCenterOf(p2));

        long t0 = System.nanoTime();
        TrackPathTracer.DeploymentPlan plan = TrackPathTracer.planDeployment(
                level, a1, a2, CatenaryStringerState.ConnectionMode.NORMAL, sup, 6, mastBlock, armBlock
        );
        if (!plan.isValid()) {
            source.sendFailure(Component.literal("[Phase3B] Survival test plan invalid: " + plan.message()));
            return 0;
        }

        FakePlayer tester = FakePlayerFactory.get(level, SURVIVAL_TEST_PROFILE);
        tester.gameMode.changeGameModeForPlayer(GameType.SURVIVAL);
        tester.getInventory().clearContent();

        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        CatenaryDeploymentService.MaterialCost expected = CatenaryDeploymentService.computeMaterialCost(plan, null, sd);
        int giveHolders = sufficient ? expected.requiredHolders() : Math.max(0, expected.requiredHolders() - 1);
        int giveWires = expected.requiredCopperWires();
        int giveMasts = expected.requiredMastBlocks();
        int giveArms = expected.requiredArmBlocks();

        stockInventory(tester.getInventory(), CEEBlocks.CATENARY_HOLDER.asItem(), giveHolders);
        stockInventory(tester.getInventory(), CEEItems.COPPER_WIRE.asItem(), giveWires);
        stockInventory(tester.getInventory(), mastBlock.asItem(), giveMasts);
        stockInventory(tester.getInventory(), armBlock.asItem(), giveArms);

        CatenaryDeploymentService.DeployResult deployRes = CatenaryDeploymentService.deploy(
                level, tester, plan, orchestrator.ceeBridge(), false
        );

        if (!sufficient) {
            double execMs = (System.nanoTime() - t0) / 1_000_000.0;
            boolean inventoryUntouched = countInv(tester.getInventory(), CEEBlocks.CATENARY_HOLDER.asItem()) == giveHolders
                    && countInv(tester.getInventory(), CEEItems.COPPER_WIRE.asItem()) == giveWires;
            tryWriteOpsRow(server, logTestId, runNo, true, new Phase3bTelemetryLogger.OpsRow(
                    server.getTickCount(), logTestId, "SURVIVAL_SHORT", deployRes.reasonCode(), deployRes.success(),
                    "normal", sup.getSerializedName(), 6,
                    plan.totalLengthBlocks(), plan.maxAllowedDistanceBlocks(),
                    plan.minCurvatureRadius(), plan.minSpanBlocks(), plan.maxSpanBlocks(),
                    plan.maxChordHorizErrBlocks(), plan.maxChordVertErrBlocks(),
                    plan.tunnelHoldersCount(), plan.outdoorHoldersCount(),
                    deployRes.holdersPlaced(), deployRes.spansConnected(), deployRes.supportBlocksPlaced(),
                    false, 0, true, false, execMs, orchestrator.lastServerTickMs(),
                    0, 0, 0, 0, 0, inventoryUntouched
            ));
            source.sendSuccess(() -> Component.literal(String.format(
                    Locale.ROOT,
                    "[Phase3B] Survival SHORT test: rejected=%s code=%s placed=%d invUntouched=%s",
                    !deployRes.success(), deployRes.reasonCode(), deployRes.holdersPlaced(), inventoryUntouched
            )), true);
            return !deployRes.success() && inventoryUntouched ? 1 : 0;
        }

        // Sufficient survival test: deploy succeeded -> verify consumption -> undo -> verify 0 leftovers & 100% refund
        int afterDeployHolders = countInv(tester.getInventory(), CEEBlocks.CATENARY_HOLDER.asItem());
        int afterDeployWires = countInv(tester.getInventory(), CEEItems.COPPER_WIRE.asItem());
        int distinctFeeders = countDistinctFeeders(level, plan.holders());

        CatenaryDeploymentService.UndoResult undoRes = CatenaryDeploymentService.undo(
                level, tester, deployRes.undoTransaction(), orchestrator.ceeBridge()
        );
        int[] leftovers = deployRes.undoTransaction() != null
                ? countLeftoversAfterUndo(level, deployRes.undoTransaction())
                : new int[]{99, 99};

        int afterUndoHolders = countInv(tester.getInventory(), CEEBlocks.CATENARY_HOLDER.asItem());
        int afterUndoWires = countInv(tester.getInventory(), CEEItems.COPPER_WIRE.asItem());
        int afterUndoMasts = countInv(tester.getInventory(), mastBlock.asItem());
        int afterUndoArms = countInv(tester.getInventory(), armBlock.asItem());

        boolean consumedOk = afterDeployHolders == 0 && afterDeployWires == 0;
        boolean refundExact = consumedOk
                && afterUndoHolders == giveHolders
                && afterUndoWires == giveWires
                && afterUndoMasts == giveMasts
                && afterUndoArms == giveArms;
        double execMs = (System.nanoTime() - t0) / 1_000_000.0;

        tryWriteOpsRow(server, logTestId, runNo, true, new Phase3bTelemetryLogger.OpsRow(
                server.getTickCount(), logTestId, "SURVIVAL_DEPLOY_UNDO", deployRes.reasonCode(),
                deployRes.success() && undoRes.success(),
                "normal", sup.getSerializedName(), 6,
                plan.totalLengthBlocks(), plan.maxAllowedDistanceBlocks(),
                plan.minCurvatureRadius(), plan.minSpanBlocks(), plan.maxSpanBlocks(),
                plan.maxChordHorizErrBlocks(), plan.maxChordVertErrBlocks(),
                plan.tunnelHoldersCount(), plan.outdoorHoldersCount(),
                deployRes.holdersPlaced(), deployRes.spansConnected(), deployRes.supportBlocksPlaced(),
                false, distinctFeeders, true, true, execMs, orchestrator.lastServerTickMs(),
                undoRes.spansRemoved(), undoRes.holdersRemoved(), undoRes.supportsRemoved(),
                leftovers[0], leftovers[1], refundExact
        ));

        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] Survival DEPLOY+UNDO (%s): holders=%d(tun=%d,out=%d) spans=%d sup=%d leftovers(b=%d,w=%d) refundExact=%s",
                sup.getSerializedName(),
                deployRes.holdersPlaced(), plan.tunnelHoldersCount(), plan.outdoorHoldersCount(),
                deployRes.spansConnected(), deployRes.supportBlocksPlaced(),
                leftovers[0], leftovers[1], refundExact
        )), true);
        return (deployRes.success() && undoRes.success() && refundExact && leftovers[0] == 0 && leftovers[1] == 0) ? 1 : 0;
    }

    private int clearCorridor(CommandSourceStack source, int x1, int y1, int z1, int x2, int y2, int z2) {
        ServerLevel level = source.getLevel();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minY = Math.min(y1, y2);
        int maxY = Math.max(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);

        List<CatenaryConnection> toRemoveSpans = new ArrayList<>();
        for (CatenaryConnection cc : sd.getAllCatenaryConnections()) {
            if (inBox(cc.pos1(), minX, maxX, minY, maxY, minZ, maxZ)
                    || inBox(cc.pos2(), minX, maxX, minY, maxY, minZ, maxZ)) {
                toRemoveSpans.add(cc);
            }
        }
        for (CatenaryConnection cc : toRemoveSpans) {
            sd.removeCatenary(cc.pos1(), cc.pos2());
        }

        int holdersCleared = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    BlockState st = level.getBlockState(p);
                    if (st.getBlock() instanceof CatenaryHolderBlock) {
                        sd.removeNodes(p);
                        level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                        holdersCleared++;
                    }
                }
            }
        }
        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        orchestrator.ceeBridge().forceRefreshFeederTopology(level);

        int finalHolders = holdersCleared;
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] Cleared corridor: spans=%d holders=%d",
                toRemoveSpans.size(), finalHolders
        )), true);
        return 1;
    }

    /**
     * Temporarily replaces a straight +X corridor from {@code startX} onward with a continuous 2-edge
     * 90-degree {@code HighSpeedTrackBlock} grand curve (R ~= 56-60 b, {@code cantDeg} continuous cant)
     * plus +Z tangent runout so a 6-car EMU on the corridor can run {@code 3B-T1} curve verification live.
     */
    private int buildCurveSpur(CommandSourceStack source, int startX, int y, int z0, double cantDeg) {
        ServerLevel level = source.getLevel();
        net.minecraft.world.phys.AABB spurBox = new net.minecraft.world.phys.AABB(startX - 16, y - 4, z0 - 16, startX + 80, y + 12, z0 + 200);
        if (CatenaryDeploymentService.isMovingTrainOccupyingCorridor(level, spurBox)) {
            source.sendFailure(Component.literal("[Phase3B] Refused build_curve_spur while a train is moving."));
            return 0;
        }
        TrackBlock hst = ModBlocks.HIGH_SPEED_TRACK.get();
        TrackMaterial mat = ModTrackMaterials.HIGH_SPEED_SLAB;

        // Load chunks covering the curve spur
        for (int cx = (startX - 16) >> 4; cx <= (startX + 80) >> 4; cx++) {
            for (int cz = (z0 - 16) >> 4; cz <= (z0 + 210) >> 4; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
            }
        }

        // Cleanly clear old track blocks first so TrackBlock#onRemove cleans old TrackGraph edges properly
        for (int x = startX - 8; x <= startX + 24; x++) {
            BlockPos p = new BlockPos(x, y, z0);
            if (!level.getBlockState(p).isAir()) {
                level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
        }

        // Convert approach segment (startX - 8 .. startX) to HighSpeedTrackBlock + build 2-edge 90-deg curve
        BlockPos pStart = new BlockPos(startX, y, z0);
        BlockPos pMid = new BlockPos(startX + 42, y, z0 + 18);
        BlockPos pCurveEnd = new BlockPos(startX + 60, y, z0 + 60);
        int runoutEndZ = z0 + 190;

        for (int x = startX - 8; x <= startX; x++) {
            BlockPos p = new BlockPos(x, y, z0);
            level.setBlock(p.below(), Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(p, hst.defaultBlockState()
                    .setValue(TrackBlock.SHAPE, TrackShape.XO)
                    .setValue(TrackBlock.HAS_BE, x == startX)
                    .setValue(BlockStateProperties.WATERLOGGED, false), Block.UPDATE_ALL);
        }

        for (BlockPos ep : new BlockPos[]{pMid, pCurveEnd}) {
            level.setBlock(ep.below(), Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(ep, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }

        connectCurveBezier(level, hst, mat, pStart, TrackShape.XO, new Vec3(1, 0, 0), pMid, TrackShape.PD, new Vec3(-1, 0, -1));
        connectCurveBezier(level, hst, mat, pMid, TrackShape.PD, new Vec3(1, 0, 1), pCurveEnd, TrackShape.ZO, new Vec3(0, 0, -1));

        for (int z = pCurveEnd.getZ() + 1; z <= runoutEndZ; z++) {
            BlockPos p = new BlockPos(pCurveEnd.getX(), y, z);
            level.setBlock(p.below(), Blocks.SMOOTH_STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(p, hst.defaultBlockState()
                    .setValue(TrackBlock.SHAPE, TrackShape.ZO)
                    .setValue(TrackBlock.HAS_BE, false)
                    .setValue(BlockStateProperties.WATERLOGGED, false), Block.UPDATE_ALL);
        }

        // Propagate EVERY block across the seam (startX-10 .. startX) + curve endpoints + every Z runout block
        TrackGraph graph = null;
        for (int x = startX - 10; x <= startX; x++) {
            BlockPos p = new BlockPos(x, y, z0);
            TrackGraph g = TrackPropagator.onRailAdded(level, p, level.getBlockState(p));
            if (g != null) graph = g;
        }
        for (BlockPos ep : new BlockPos[]{pStart, pMid, pCurveEnd}) {
            TrackGraph g = TrackPropagator.onRailAdded(level, ep, level.getBlockState(ep));
            if (g != null) graph = g;
        }
        for (int z = pCurveEnd.getZ() + 1; z <= runoutEndZ; z++) {
            BlockPos p = new BlockPos(pCurveEnd.getX(), y, z);
            TrackGraph g = TrackPropagator.onRailAdded(level, p, level.getBlockState(p));
            if (g != null) graph = g;
        }

        // Configure continuous cant on both curve edges via batch-apply
        int configured = 0;
        if (graph != null) {
            HighSpeedTrackSavedData cantData = HighSpeedTrackSavedData.get(level);
            TrackEdge e1 = findCurveEdgeNear(graph, level, pStart, pMid);
            if (e1 != null) {
                cantData.setEdgeCant(
                        level,
                        graph,
                        e1,
                        Math.toRadians(cantDeg),
                        16.0,
                        CantEdgeConfig.BoundaryMode.AUTO,
                        true,
                        false
                );
                configured = HighSpeedTrackSavedData.collectContinuousSameDirectionCurveEdges(graph, e1).size();
            }
        }

        int finalConfigured = configured;
        source.sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT,
                "[Phase3B] Built R~56b %.1fdeg cant curve spur: start=%s mid=%s curveEnd=%s runoutEnd=(%d,%d,%d) cantEdges=%d",
                cantDeg, pStart.toShortString(), pMid.toShortString(), pCurveEnd.toShortString(),
                pCurveEnd.getX(), y, runoutEndZ, finalConfigured
        )), true);
        return 1;
    }

    private int restoreStraight(CommandSourceStack source, int startX, int y, int z0) {
        ServerLevel level = source.getLevel();
        net.minecraft.world.phys.AABB spurBox = new net.minecraft.world.phys.AABB(startX - 16, y - 4, z0 - 16, startX + 80, y + 12, z0 + 200);
        if (CatenaryDeploymentService.isMovingTrainOccupyingCorridor(level, spurBox)) {
            source.sendFailure(Component.literal("[Phase3B] Refused restore_straight while a train is moving."));
            return 0;
        }
        Block rawTrack = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "track"));
        TrackBlock stdTrack = (TrackBlock) rawTrack;

        BlockPos pStart = new BlockPos(startX, y, z0);
        BlockPos pMid = new BlockPos(startX + 42, y, z0 + 18);
        BlockPos pCurveEnd = new BlockPos(startX + 60, y, z0 + 60);
        int runoutEndZ = z0 + 190;

        for (BlockPos ep : new BlockPos[]{pStart, pMid, pCurveEnd}) {
            level.setBlock(ep, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        for (int z = pCurveEnd.getZ() + 1; z <= runoutEndZ; z++) {
            level.setBlock(new BlockPos(pCurveEnd.getX(), y, z), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        BlockState straight = stdTrack.defaultBlockState()
                .setValue(TrackBlock.SHAPE, TrackShape.XO)
                .setValue(TrackBlock.HAS_BE, false)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        for (int x = startX - 8; x <= startX + 24; x++) {
            BlockPos p = new BlockPos(x, y, z0);
            level.setBlock(p, straight, Block.UPDATE_ALL);
        }
        for (int x = startX - 10; x <= startX + 26; x++) {
            BlockPos p = new BlockPos(x, y, z0);
            TrackPropagator.onRailAdded(level, p, level.getBlockState(p));
        }
        source.sendSuccess(() -> Component.literal("[Phase3B] Restored straight +X track at startX=" + startX + " z=" + z0), true);
        return 1;
    }

    @Nullable
    private static TrackEdge findCurveEdgeNear(TrackGraph graph, ServerLevel level, BlockPos p1, BlockPos p2) {
        Vec3 v1 = Vec3.atBottomCenterOf(p1);
        Vec3 v2 = Vec3.atBottomCenterOf(p2);
        TrackEdge best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (TrackNodeLocation loc : graph.getNodes()) {
            if (!level.dimension().equals(loc.dimension)) continue;
            TrackNode n = graph.locateNode(loc);
            if (n == null) continue;
            var conns = graph.getConnectionsFrom(n);
            if (conns == null) continue;
            for (TrackEdge edge : conns.values()) {
                if (edge == null || !edge.isTurn()) continue;
                double dA = edge.node1.getLocation().getLocation().distanceTo(v1)
                        + edge.node2.getLocation().getLocation().distanceTo(v2);
                if (dA < bestScore) {
                    bestScore = dA;
                    best = edge;
                }
            }
        }
        return bestScore < 6.0 ? best : null;
    }

    /**
     * Restores the Substation 2 HV feeder wire to {@code (1505, -54, -10)} by locating the nearest
     * substation HV terminal node in {@code x=[1480..1535], z=[-30..10]} and ensuring a copper connection.
     */
    private int reconnectSubstation2(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        for (int cx = 1472 >> 4; cx <= 1552 >> 4; cx++) {
            for (int cz = -32 >> 4; cz <= 16 >> 4; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
            }
        }
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        BlockPos holderPos = new BlockPos(1505, -54, -10);
        if (!(level.getBlockState(holderPos).getBlock() instanceof CatenaryHolderBlock)) {
            level.setBlock(holderPos, CEEBlocks.CATENARY_HOLDER.get().defaultBlockState(), Block.UPDATE_ALL);
        }
        sd.registerOrUpdateNodes(holderPos, List.of(0));
        InWorldNode holderNode = new InWorldNode(0, holderPos);

        // Find nearest non-holder, non-ground HV terminal node (e.g. Substation 2 connector / transformer secondary)
        List<InWorldNode> candidates = new ArrayList<>();
        for (InWorldNode node : sd.getNodes()) {
            BlockPos p = node.sourcePos();
            if (p.equals(holderPos)) continue;
            if (p.getX() >= 1480 && p.getX() <= 1535 && p.getZ() >= -30 && p.getZ() <= 10) {
                Block b = level.getBlockState(p).getBlock();
                if (!(b instanceof CatenaryHolderBlock)) {
                    candidates.add(node);
                }
            }
        }
        // Pick the highest-Y non-holder connector/terminal closest to (1505, -54, -10) with fewest connections (open HV lead)
        InWorldNode best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        StringBuilder diag = new StringBuilder();
        for (InWorldNode c : candidates) {
            int deg = sd.getConnections(c).size();
            String bname = BuiltInRegistries.BLOCK.getKey(level.getBlockState(c.sourcePos()).getBlock()).getPath();
            if (bname.contains("ground")) continue;
            double dist = Math.sqrt(c.sourcePos().distSqr(holderPos));
            diag.append(bname).append("@").append(c.sourcePos().toShortString()).append("#").append(c.id()).append("(deg=").append(deg).append(") ");
            if (bname.contains("connector") || bname.contains("hv_switch") || bname.contains("transformer")) {
                double score = dist + deg * 4.0 - (c.sourcePos().getY() + 60) * 1.5;
                if (score < bestScore) {
                    bestScore = score;
                    best = c;
                }
            }
        }

        if (best != null && !sd.isConnected(best, holderNode)) {
            sd.connect(best, holderNode, CEEWireTypes.COPPER.get());
        }
        // Also ensure (1505,-54,-10) connects east to (1545,-54,-10) if present
        BlockPos eastPos = new BlockPos(1545, -54, -10);
        if (level.getBlockState(eastPos).getBlock() instanceof CatenaryHolderBlock) {
            sd.registerOrUpdateNodes(eastPos, List.of(0));
            if (!sd.getAllCatenaryConnections().contains(new CatenaryConnection(holderPos, eastPos))) {
                sd.connectCatenary(holderPos, eastPos);
            }
        }
        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        orchestrator.ceeBridge().forceRefreshFeederTopology(level);

        String bestStr = best != null ? best.sourcePos().toShortString() + "#" + best.id() : "NONE";
        String diagStr = diag.toString();
        source.sendSuccess(() -> Component.literal("[Phase3B] reconnect_substation2 -> " + bestStr + " | nearby: " + diagStr), true);
        return best != null ? 1 : 0;
    }

    private int linkHolders(CommandSourceStack source, int x1, int y1, int z1, int x2, int y2, int z2) {
        ServerLevel level = source.getLevel();
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        BlockPos a = new BlockPos(x1, y1, z1);
        BlockPos b = new BlockPos(x2, y2, z2);
        sd.registerOrUpdateNodes(a, List.of(0));
        sd.registerOrUpdateNodes(b, List.of(0));
        if (!sd.getAllCatenaryConnections().contains(new CatenaryConnection(a, b))) {
            sd.connectCatenary(a, b);
        }
        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        orchestrator.ceeBridge().forceRefreshFeederTopology(level);
        source.sendSuccess(() -> Component.literal("[Phase3B] Linked catenary holders " + a.toShortString() + " <-> " + b.toShortString()), true);
        return 1;
    }

    private static void connectCurveBezier(
            ServerLevel level,
            TrackBlock trackBlock,
            TrackMaterial mat,
            BlockPos pos1,
            TrackShape shape1,
            Vec3 axis1Raw,
            BlockPos pos2,
            TrackShape shape2,
            Vec3 axis2Raw
    ) {
        BlockState s1 = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, shape1)
                .setValue(TrackBlock.HAS_BE, true)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        BlockState s2 = trackBlock.defaultBlockState()
                .setValue(TrackBlock.SHAPE, shape2)
                .setValue(TrackBlock.HAS_BE, true)
                .setValue(BlockStateProperties.WATERLOGGED, false);
        // Preserve existing TrackBlockEntity when a junction block hosts two curves (e.g. pMid)
        if (!level.getBlockState(pos1).equals(s1)) {
            level.setBlock(pos1, s1, Block.UPDATE_ALL);
        }
        if (!level.getBlockState(pos2).equals(s2)) {
            level.setBlock(pos2, s2, Block.UPDATE_ALL);
        }

        Vec3 start1 = trackBlock.getCurveStart(level, pos1, s1, axis1Raw);
        Vec3 start2 = trackBlock.getCurveStart(level, pos2, s2, axis2Raw);
        Vec3 normal = new Vec3(0.0, 1.0, 0.0);

        BezierConnection primary = new BezierConnection(
                Couple.create(pos1, pos2),
                Couple.create(start1, start2),
                Couple.create(axis1Raw.normalize(), axis2Raw.normalize()),
                Couple.create(normal, normal),
                true, false, mat
        );
        if (level.getBlockEntity(pos1) instanceof TrackBlockEntity tbe1) {
            tbe1.addConnection(primary);
        }
        if (level.getBlockEntity(pos2) instanceof TrackBlockEntity tbe2) {
            tbe2.addConnection(primary.secondary());
        }
    }

    private static boolean inBox(BlockPos p, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        return p.getX() >= minX && p.getX() <= maxX
                && p.getY() >= minY && p.getY() <= maxY
                && p.getZ() >= minZ && p.getZ() <= maxZ;
    }

    private static int countDistinctFeeders(ServerLevel level, List<TrackPathTracer.PlannedHolder> holders) {
        if (holders.isEmpty()) {
            return 0;
        }
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        FeederTopologyIndex idx = new FeederTopologyIndex();
        idx.refresh(sd, null, level.getServer().getTickCount(), true);
        Set<String> feeders = new HashSet<>();
        for (TrackPathTracer.PlannedHolder h : holders) {
            String f = idx.resolveFeederId(sd, new InWorldNode(0, h.pos()));
            if (!FeederTopologyIndex.FEEDER_NONE.equals(f)) {
                feeders.add(f);
            }
        }
        return feeders.size();
    }

    private static int[] countLeftoversAfterUndo(ServerLevel level, CatenaryDeploymentService.UndoTransaction tx) {
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        int leftoverBlocks = 0;
        for (CatenaryDeploymentService.PlacedBlockRecord rec : tx.placedHolders()) {
            if (level.getBlockState(rec.pos()).getBlock() instanceof CatenaryHolderBlock) {
                leftoverBlocks++;
            }
        }
        for (CatenaryDeploymentService.PlacedBlockRecord rec : tx.placedSupports()) {
            if (level.getBlockState(rec.pos()).is(rec.placedState().getBlock())) {
                leftoverBlocks++;
            }
        }
        int leftoverWires = 0;
        Set<CatenaryConnection> conns = sd.getAllCatenaryConnections();
        for (TrackPathTracer.SpanPair sp : tx.createdSpans()) {
            if (conns.contains(new CatenaryConnection(sp.a(), sp.b()))) {
                leftoverWires++;
            }
        }
        return new int[]{leftoverBlocks, leftoverWires};
    }

    private static Block resolveMastBlockArg(@Nullable String mastBlockId) {
        if (mastBlockId != null && !mastBlockId.isEmpty() && !"default".equalsIgnoreCase(mastBlockId)) {
            try {
                Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(mastBlockId));
                if (CatenaryDeploymentService.isValidMastBlock(b)) {
                    return b;
                }
            } catch (Exception ignored) {
            }
        }
        return CatenaryDeploymentService.resolveMastBlock(null);
    }

    private static void stockInventory(Inventory inv, Item item, int count) {
        int remaining = count;
        int maxStack = Math.max(1, item.getDefaultMaxStackSize());
        while (remaining > 0) {
            int batch = Math.min(remaining, maxStack);
            inv.add(new ItemStack(item, batch));
            remaining -= batch;
        }
    }

    private static int countInv(Inventory inv, Item item) {
        int total = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                total += st.getCount();
            }
        }
        return total;
    }

    private static void tryWriteOpsRow(
            MinecraftServer server,
            String testId,
            int runNo,
            boolean overwrite,
            Phase3bTelemetryLogger.OpsRow row
    ) {
        try {
            Phase3bTelemetryLogger.writeOpsRow(server, testId, runNo, overwrite, row);
        } catch (IOException ignored) {
        }
    }
}
