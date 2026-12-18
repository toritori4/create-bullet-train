package com.example.bullettrain.debug;

import com.example.bullettrain.client.sound.ClientVvvfSoundManager;
import com.example.bullettrain.client.sound.VvvfSoundProfile;
import com.example.bullettrain.client.sound.VvvfSoundState;
import com.example.bullettrain.control.EmuManualDriveController;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import com.example.bullettrain.rollingstock.TractionMotorBlockEntity;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlockEntity;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Debug &amp; automated verification commands under {@code /btdebug phase3a ...} (Phase 3 Stage 3A §3-§4):
 * <ul>
 *   <li>{@code /btdebug phase3a start <test_id> <run_no>}</li>
 *   <li>{@code /btdebug phase3a stop}</li>
 *   <li>{@code /btdebug phase3a status}</li>
 *   <li>{@code /btdebug phase3a set_external_drive <bps|off>}</li>
 *   <li>{@code /btdebug phase3a set_virtual_equipment <off|4m2t|2m4t|6m|no_panto|none>}</li>
 *   <li>{@code /btdebug phase3a equip_consist <4m2t|2m4t|6m|no_panto|clear>} (strictly stationary &amp; idle)</li>
 *   <li>{@code /btdebug phase3a run_vvvf_cycle <run_no>}</li>
 * </ul>
 */
public final class Phase3aCommands {
    private final Phase0aOrchestrator orchestrator;

    public Phase3aCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("phase3a")
                                .then(Commands.literal("start")
                                        .then(Commands.argument("test_id", StringArgumentType.word())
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
                                .then(Commands.literal("set_external_drive")
                                        .then(Commands.literal("off")
                                                .executes(ctx -> setExternalDrive(ctx.getSource(), null)))
                                        .then(Commands.argument("bps", DoubleArgumentType.doubleArg(0.0, 120.0))
                                                .executes(ctx -> setExternalDrive(
                                                        ctx.getSource(),
                                                        DoubleArgumentType.getDouble(ctx, "bps")
                                                ))))
                                .then(Commands.literal("set_virtual_equipment")
                                        .then(Commands.argument("preset", StringArgumentType.word())
                                                .executes(ctx -> setVirtualEquipment(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "preset")
                                                ))))
                                .then(Commands.literal("equip_consist")
                                        .then(Commands.argument("preset", StringArgumentType.word())
                                                .executes(ctx -> equipConsist(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "preset")
                                                ))))
                                .then(Commands.literal("run_vvvf_cycle")
                                        .then(Commands.argument("run_no", IntegerArgumentType.integer(1, 999))
                                                .executes(ctx -> runVvvfCycle(
                                                        ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "run_no")
                                                ))))
                                .then(Commands.literal("test_analog")
                                        .then(Commands.argument("action", StringArgumentType.word())
                                                .executes(ctx -> testAnalogInput(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "action")
                                                )))))
        );
    }

    private int startRecording(CommandSourceStack source, String testId, int runNo) {
        try {
            Path file = orchestrator.startPhase3aRecording(source.getServer(), testId, runNo);
            source.sendSuccess(
                    () -> Component.literal("[Phase3A] Recording started -> " + file.toAbsolutePath()),
                    true
            );
            return 1;
        } catch (IOException ex) {
            source.sendFailure(Component.literal("[Phase3A] Failed to start recording: " + ex.getMessage()));
            return 0;
        }
    }

    private int stopRecording(CommandSourceStack source) {
        Path closed = orchestrator.stopPhase3aRecording();
        if (closed == null) {
            source.sendSuccess(() -> Component.literal("[Phase3A] Not currently recording."), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("[Phase3A] Recording saved -> " + closed.toAbsolutePath()), true);
        return 1;
    }

    private int showStatus(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        source.sendSuccess(() -> Component.literal("[Phase3A] " + orchestrator.formatPhase3aStatus(level)), false);
        return 1;
    }

    private int setExternalDrive(CommandSourceStack source, Double bps) {
        int count = orchestrator.setRawExternalDriveAll(bps);
        source.sendSuccess(
                () -> Component.literal(bps == null
                        ? "[Phase3A] Cleared raw external drive on " + count + " consist(s)."
                        : String.format(Locale.ROOT, "[Phase3A] Raw external drive set to %.1f b/s on %d consist(s).", bps, count)),
                true
        );
        return count;
    }

    private int testAnalogInput(CommandSourceStack source, String action) {
        String key = action.trim().toLowerCase(Locale.ROOT);
        if ("status".equals(key)) {
            source.sendSuccess(() -> Component.literal(orchestrator.formatManualAnalogStatus()), false);
            return 1;
        }
        EmuManualDriveController.SyntheticInput input = switch (key) {
            case "w", "forward" -> new EmuManualDriveController.SyntheticInput(true, false, false, false, 15, new Vector3d(1, 0, 0));
            case "s", "reverse", "brake" -> new EmuManualDriveController.SyntheticInput(false, true, false, false, 15, new Vector3d(1, 0, 0));
            case "space" -> new EmuManualDriveController.SyntheticInput(false, false, true, false, 15, new Vector3d(1, 0, 0));
            case "coast" -> new EmuManualDriveController.SyntheticInput(false, false, false, false, 15, new Vector3d(1, 0, 0));
            case "lock", "shift" -> new EmuManualDriveController.SyntheticInput(false, false, false, true, 15, new Vector3d(1, 0, 0));
            case "release", "off", "clear" -> null;
            default -> {
                source.sendFailure(Component.literal("[Phase3A] Unknown test_analog action '" + action + "'. Use w|s|space|coast|lock|release|status."));
                yield null;
            }
        };
        if (input == null && !"release".equals(key) && !"off".equals(key) && !"clear".equals(key)) {
            return 0;
        }
        int count = orchestrator.setSyntheticAnalogInputAll(input);
        source.sendSuccess(
                () -> Component.literal("[Phase3A] test_analog '" + key + "' applied to " + count + " consist(s). " + orchestrator.formatManualAnalogStatus()),
                true
        );
        return count;
    }

    private int setVirtualEquipment(CommandSourceStack source, String preset) {
        String key = preset.toLowerCase(Locale.ROOT);
        List<UUID> targets = orchestrator.commandTargetTrainIds();
        if (targets.isEmpty()) {
            source.sendFailure(Component.literal("[Phase3A] No active consists found."));
            return 0;
        }
        for (UUID id : targets) {
            TrainConsistSnapshot snap = orchestrator.getLastConsistSnapshot(id);
            int cars = snap != null ? snap.carCount() : 6;
            if ("off".equals(key) || "clear".equals(key)) {
                TrainConsistSnapshot.setVirtualEquipmentOverride(id, null);
            } else {
                TrainConsistSnapshot.VirtualEquipmentOverride ov = resolvePresetOverride(key, cars);
                if (ov == null) {
                    source.sendFailure(Component.literal("[Phase3A] Unknown preset '" + preset + "'. Use off|4m2t|2m4t|6m|no_panto|none."));
                    return 0;
                }
                TrainConsistSnapshot.setVirtualEquipmentOverride(id, ov);
            }
        }
        source.sendSuccess(
                () -> Component.literal("[Phase3A] Virtual equipment preset '" + key + "' applied to " + targets.size() + " consist(s)."),
                true
        );
        return targets.size();
    }

    /**
     * Strictly stationary, non-recording helper that physically places/removes real
     * {@code bullet_train:traction_motor} and {@code bullet_train:pantograph} blocks inside the target
     * consist's {@link ServerSubLevel} carriages so Stage 3A tests run on real physical blocks with
     * {@code virtual_equipment_active == false}.
     */
    private int equipConsist(CommandSourceStack source, String preset) {
        if (orchestrator.isAnyRecordingActive()) {
            source.sendFailure(Component.literal("[Phase3A] Refused equip_consist while telemetry recording is active."));
            return 0;
        }
        if (orchestrator.isAnyConsistMoving()) {
            source.sendFailure(Component.literal("[Phase3A] Refused equip_consist while any consist is moving (zero BlockState writes during motion!)."));
            return 0;
        }
        String key = preset.toLowerCase(Locale.ROOT);
        List<UUID> targets = orchestrator.commandTargetTrainIds();
        if (targets.isEmpty()) {
            source.sendFailure(Component.literal("[Phase3A] No active consists found."));
            return 0;
        }

        int totalMotorsPlaced = 0;
        int totalPantosPlaced = 0;
        int consistsUpdated = 0;

        for (UUID id : targets) {
            TrainConsistSnapshot consist = orchestrator.getLastConsistSnapshot(id);
            if (consist == null) {
                continue;
            }
            TrainConsistSnapshot.VirtualEquipmentOverride plan = "clear".equals(key)
                    ? new TrainConsistSnapshot.VirtualEquipmentOverride(List.of(), List.of())
                    : resolvePresetOverride(key, consist.carCount());
            if (plan == null) {
                source.sendFailure(Component.literal("[Phase3A] Unknown preset '" + preset + "'. Use 4m2t|2m4t|6m|no_panto|clear."));
                return 0;
            }

            // Clear any virtual override so physical blocks are strictly authoritative
            TrainConsistSnapshot.setVirtualEquipmentOverride(id, null);

            List<TrainConsistSnapshot.CarSnapshot> cars = consist.canonicalCars();
            for (int cIdx = 0; cIdx < cars.size(); cIdx++) {
                ServerSubLevel sub = cars.get(cIdx).subLevel();
                if (sub == null || sub.isRemoved()) {
                    continue;
                }
                net.minecraft.world.level.Level subLevelWorld = sub.getLevel();
                BoundingBox3ic plotBb = sub.getPlot().getBoundingBox();
                // 1. Remove any existing physical TractionMotor / Pantograph blocks strictly inside this car's plot
                for (TractionMotorBlockEntity motorBe : SubLevelBlocks.findAll(sub, TractionMotorBlockEntity.class)) {
                    BlockPos bp = motorBe.getBlockPos();
                    if (isInsidePlot(bp, plotBb)) {
                        subLevelWorld.setBlock(bp, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                for (PantographBlockEntity pantoBe : SubLevelBlocks.findAll(sub, PantographBlockEntity.class)) {
                    BlockPos bp = pantoBe.getBlockPos();
                    if (isInsidePlot(bp, plotBb)) {
                        subLevelWorld.setBlock(bp, Blocks.AIR.defaultBlockState(), 3);
                    }
                }

                // 2. Place requested physical TractionMotor block(s)
                int wantMotors = countOccurrences(plan.motorCanonicalIndices(), cIdx);
                for (int m = 0; m < wantMotors; m++) {
                    BlockPos motorPos = findSafePlacementPos(sub, false, m);
                    if (motorPos != null) {
                        subLevelWorld.setBlock(motorPos, ModBlocks.TRACTION_MOTOR.get().defaultBlockState(), 3);
                        totalMotorsPlaced++;
                    }
                }

                // 3. Place requested physical Pantograph block(s)
                int wantPantos = countOccurrences(plan.pantoCanonicalIndices(), cIdx);
                for (int p = 0; p < wantPantos; p++) {
                    BlockPos pantoPos = findSafePlacementPos(sub, true, p);
                    if (pantoPos != null) {
                        subLevelWorld.setBlock(pantoPos, ModBlocks.PANTOGRAPH.get().defaultBlockState(), 3);
                        totalPantosPlaced++;
                    }
                }
                TrainConsistSnapshot.invalidateCarEquipmentCache(sub.getUniqueId());
            }
            consistsUpdated++;
        }

        final int fConsists = consistsUpdated;
        final int fMotors = totalMotorsPlaced;
        final int fPantos = totalPantosPlaced;
        source.sendSuccess(
                () -> Component.literal(String.format(
                        Locale.ROOT,
                        "[Phase3A] Physically equipped %d consist(s) with preset '%s' (placed %d traction_motor, %d pantograph; virtual=false).",
                        fConsists,
                        key,
                        fMotors,
                        fPantos
                )),
                true
        );
        return fConsists;
    }

    private static BlockPos findSafePlacementPos(ServerSubLevel sub, boolean roofPantograph, int slotOffset) {
        BoundingBox3ic bb = sub.getPlot().getBoundingBox();
        BlockPos center = sub.getPlot().getCenterBlock();
        net.minecraft.world.level.Level subLevelWorld = sub.getLevel();

        // Stage 3D-2 Pre-Polish §1.1 (Option A): traction_motor MUST be placed directly adjacent along
        // a bogey's longitudinal axis (same Y, distance 1, matching Loconautics BearingAxleValidity).
        if (!roofPantograph) {
            List<BlockPos> airCandidates = new ArrayList<>();
            List<BlockPos> fallbackCandidates = new ArrayList<>();
            for (AbstractBogeyBlockEntity bogeyBe : SubLevelBlocks.findAll(sub, AbstractBogeyBlockEntity.class)) {
                if (bogeyBe == null || bogeyBe.isRemoved()) {
                    continue;
                }
                BlockPos bogeyPos = bogeyBe.getBlockPos();
                if (!isInsidePlot(bogeyPos, bb)) {
                    continue;
                }
                BlockState bogeyState = subLevelWorld.getBlockState(bogeyPos);
                Direction.Axis axis = TractionMotorAdjacency.bogeyAxis(bogeyState);
                if (axis == null) {
                    continue;
                }
                Direction[] dirs = (axis == Direction.Axis.X)
                        ? new Direction[]{Direction.EAST, Direction.WEST}
                        : new Direction[]{Direction.SOUTH, Direction.NORTH};
                for (Direction dir : dirs) {
                    BlockPos cand = bogeyPos.relative(dir);
                    if (!isInsidePlot(cand, bb)) {
                        continue;
                    }
                    BlockState cs = subLevelWorld.getBlockState(cand);
                    if (cs.isAir()) {
                        airCandidates.add(cand);
                    } else if (!(cs.getBlock() instanceof net.minecraft.world.level.block.EntityBlock)
                            && !TractionMotorAdjacency.isSupportedBogey(cs)) {
                        fallbackCandidates.add(cand);
                    }
                }
            }
            if (!airCandidates.isEmpty()) {
                return airCandidates.get(Math.floorMod(slotOffset, airCandidates.size()));
            }
            if (!fallbackCandidates.isEmpty()) {
                return fallbackCandidates.get(Math.floorMod(slotOffset, fallbackCandidates.size()));
            }
        }

        int minY = bb.minY();
        int maxY = bb.maxY();

        // Candidate horizontal offsets around carriage center for roof pantographs
        int[][] offsets = new int[][]{{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {2, 0}, {-2, 0}};

        for (int attempt = 0; attempt < offsets.length; attempt++) {
            int idx = (attempt + slotOffset) % offsets.length;
            int x = center.getX() + offsets[idx][0];
            int z = center.getZ() + offsets[idx][1];
            if (x < bb.minX() || x > bb.maxX() || z < bb.minZ() || z > bb.maxZ()) {
                continue;
            }
            // Scan top-down for highest non-air block to place cleanly above the carriage deck/roof
            for (int y = maxY; y >= minY; y--) {
                BlockPos below = new BlockPos(x, y, z);
                BlockState belowState = subLevelWorld.getBlockState(below);
                if (!belowState.isAir()) {
                    BlockPos above = below.above();
                    if (subLevelWorld.getBlockState(above).isAir()) {
                        return above;
                    }
                    break;
                }
            }
        }
        return center.above(2);
    }

    private static boolean isInsidePlot(BlockPos bp, BoundingBox3ic bb) {
        return bp.getX() >= bb.minX() && bp.getX() <= bb.maxX()
                && bp.getY() >= bb.minY() && bp.getY() <= bb.maxY()
                && bp.getZ() >= bb.minZ() && bp.getZ() <= bb.maxZ();
    }

    private static int countOccurrences(List<Integer> list, int value) {
        int c = 0;
        for (int v : list) {
            if (v == value) {
                c++;
            }
        }
        return c;
    }

    private static TrainConsistSnapshot.VirtualEquipmentOverride resolvePresetOverride(String key, int carCount) {
        List<Integer> motors = new ArrayList<>();
        List<Integer> pantos = new ArrayList<>();
        switch (key) {
            case "4m2t" -> {
                if (carCount >= 6) {
                    motors.addAll(List.of(1, 2, 3, 4));
                    pantos.addAll(List.of(1, 4));
                } else {
                    for (int i = 0; i < carCount; i++) {
                        motors.add(i);
                    }
                    pantos.add(0);
                    if (carCount >= 2) {
                        pantos.add(carCount - 1);
                    }
                }
            }
            case "4m2t_1p" -> {
                // 4 motors across both units (Cars 2,3,4,5) + single pantograph on Unit 0 (Car 2) for tie_open isolation test
                if (carCount >= 6) {
                    motors.addAll(List.of(1, 2, 3, 4));
                    pantos.add(1);
                } else {
                    for (int i = 0; i < carCount; i++) {
                        motors.add(i);
                    }
                    pantos.add(0);
                }
            }
            case "2m4t" -> {
                if (carCount >= 6) {
                    motors.addAll(List.of(1, 4));
                    pantos.addAll(List.of(1, 4));
                } else {
                    motors.add(0);
                    pantos.add(0);
                }
            }
            case "6m" -> {
                for (int i = 0; i < carCount; i++) {
                    motors.add(i);
                }
                if (carCount >= 6) {
                    pantos.addAll(List.of(1, 4));
                } else {
                    pantos.add(0);
                }
            }
            case "no_panto" -> {
                if (carCount >= 6) {
                    motors.addAll(List.of(1, 2, 3, 4));
                } else {
                    motors.add(0);
                }
            }
            case "none" -> {
                // 0 motors, 0 pantographs -> NON_ELECTRIFIED
            }
            default -> {
                return null;
            }
        }
        return new TrainConsistSnapshot.VirtualEquipmentOverride(motors, pantos);
    }

    /**
     * Executes the deterministic Stage 3A {@code 3A-T3} M-car / T-car / {@code NON_ELECTRIFIED} 3D VVVF
     * sound state-machine cycle and writes {@code run/logs/bullet_train/phase3a/3a_t3_vvvf_run<N>.csv}
     * with exact {@link ClientVvvfSoundManager#STAGE3A_CSV_HEADER} columns and {@code server_overhead_ms = 0.0}.
     */
    private int runVvvfCycle(CommandSourceStack source, int runNo) {
        try {
            Path dir = source.getServer().getServerDirectory()
                    .resolve("logs")
                    .resolve("bullet_train")
                    .resolve("phase3a");
            Files.createDirectories(dir);
            Path file = dir.resolve("3a_t3_vvvf_run" + runNo + ".csv");

            VvvfSoundState mState = new VvvfSoundState();
            VvvfSoundState tState = new VvvfSoundState();
            VvvfSoundState nonElecState = new VvvfSoundState();
            VvvfSoundProfile sic = VvvfSoundProfile.resolve("vvvf_sic_hsr");
            VvvfSoundProfile gto = VvvfSoundProfile.resolve("vvvf_gto_tilting");

            float mOffX = 1.0f;
            float mOffY = -0.5f;
            float mOffZ = 0.25f;
            Quaterniond carOrient = new Quaterniond().rotateY(Math.toRadians(30.0));
            Vector3d rotatedOffset = carOrient.transform(new Vector3d(mOffX, mOffY, mOffZ));

            int tick = 0;
            try (BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                bw.write(ClientVvvfSoundManager.STAGE3A_CSV_HEADER);
                bw.newLine();

                // Phase 1: Traction 0 -> 80 b/s (M-car async -> sync -> onepulse; T-car & NON_ELECTRIFIED silent on motor/gear/blower)
                for (int i = 0; i <= 80; i++) {
                    tick++;
                    float v = i;
                    writeTripleRoleRow(bw, tick, sic, v, 0.85f, 0.0f, true, false, 0.0f, "traction",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 2: Coasting at 70 b/s (M-car inverter=0, gear>0; T-car & NON_ELECTRIFIED aero>0, motor/gear/blower=0)
                for (int i = 0; i < 15; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, sic, 70.0f, 0.0f, 0.0f, true, false, 0.0f, "coast",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 3: Regen braking 70 -> 35 b/s
                for (int i = 0; i < 20; i++) {
                    tick++;
                    float v = 70.0f - i * 1.75f;
                    writeTripleRoleRow(bw, tick, sic, v, 0.0f, 0.80f, true, false, 0.0f, "regen",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 4: Forced disconnect / unit tie-open isolation at 55 b/s (1-tick cutout to 0.0 on inverter & blower)
                for (int i = 0; i < 10; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, sic, 55.0f, 0.70f, 0.0f, false, false, 0.0f, "disconnected",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 5: Re-energization ramp at 65 b/s
                for (int i = 0; i < 12; i++) {
                    tick++;
                    writeTripleRoleRow(bw, tick, sic, 65.0f, 0.75f, 0.0f, true, false, 0.0f, "re_energize",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 6: Tunnel entry at 75 b/s (ALL 3 car roles emit aero + tunnel rumble!)
                for (int i = 0; i < 15; i++) {
                    tick++;
                    float pressureNorm = i < 4 ? 0.75f : 0.15f;
                    writeTripleRoleRow(bw, tick, sic, 75.0f, 0.50f, 0.0f, true, true, pressureNorm, "tunnel",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                // Phase 7: Profile switch to vvvf_gto_tilting (0 -> 60 b/s)
                for (int i = 0; i <= 30; i++) {
                    tick++;
                    float v = i * 2.0f;
                    writeTripleRoleRow(bw, tick, gto, v, 0.80f, 0.0f, true, false, 0.0f, "profile_gto",
                            mState, tState, nonElecState, mOffX, mOffY, mOffZ, rotatedOffset);
                }
                bw.flush();
            }

            final int totalTicks = tick;
            source.sendSuccess(
                    () -> Component.literal("[Phase3A] 3A-T3 M/T/Non-Electrified VVVF cycle saved (" + (totalTicks * 3) + " rows) -> " + file.toAbsolutePath()),
                    true
            );
            return 1;
        } catch (IOException ex) {
            source.sendFailure(Component.literal("[Phase3A] Failed running 3A-T3 VVVF cycle: " + ex.getMessage()));
            return 0;
        }
    }

    private static void writeTripleRoleRow(
            BufferedWriter bw,
            int tick,
            VvvfSoundProfile profile,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean unitEnergized,
            boolean inTunnel,
            float tunnelPressureNorm,
            String phaseTag,
            VvvfSoundState mState,
            VvvfSoundState tState,
            VvvfSoundState nonElecState,
            float mOffX,
            float mOffY,
            float mOffZ,
            Vector3d rotatedOffset
    ) throws IOException {
        double baseX = tick * 2.5;
        double baseY = -58.0;
        double baseZ = -10.0;

        // 1. Electrified M-car (hasTractionMotor=true, motorLayersInstantiated=true, 3D offset tracking)
        VvvfSoundState.FrameOutput mOut = mState.tick(
                profile, speedBps, tractionRatio, regenRatio, true, unitEnergized, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "m_car_01", "M_CAR", "ELECTRIFIED_EMU", true, unitEnergized,
                profile.id(), speedBps, tractionRatio, regenRatio, inTunnel, phaseTag,
                true, mOffX, mOffY, mOffZ,
                baseX + rotatedOffset.x, baseY + rotatedOffset.y, baseZ + rotatedOffset.z, mOut);

        // 2. Electrified T-car (hasTractionMotor=false, motorLayersInstantiated=false -> inverter/gear/blower == 0.0 ALWAYS)
        VvvfSoundState.FrameOutput tOut = tState.tick(
                profile, speedBps, tractionRatio, regenRatio, false, unitEnergized, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "t_car_01", "T_CAR", "ELECTRIFIED_EMU", false, unitEnergized,
                profile.id(), speedBps, tractionRatio, regenRatio, inTunnel, phaseTag,
                false, 0.0f, 0.0f, 0.0f,
                baseX, baseY, baseZ, tOut);

        // 3. Non-electrified car (hasTractionMotor=false, unitEnergized=false, motorLayersInstantiated=false)
        VvvfSoundState.FrameOutput neOut = nonElecState.tick(
                profile, speedBps, 0.0f, 0.0f, false, false, inTunnel, tunnelPressureNorm
        );
        writeRoleRow(bw, tick, "ne_car01", "NON_ELECTRIFIED", "NON_ELECTRIFIED", false, false,
                profile.id(), speedBps, 0.0f, 0.0f, inTunnel, phaseTag,
                false, 0.0f, 0.0f, 0.0f,
                baseX, baseY, baseZ, neOut);
    }

    private static void writeRoleRow(
            BufferedWriter bw,
            int tick,
            String subId,
            String carRole,
            String propulsionMode,
            boolean hasTractionMotor,
            boolean unitEnergized,
            String profileId,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean inTunnel,
            String phaseTag,
            boolean motorLayersInstantiated,
            float mOffX,
            float mOffY,
            float mOffZ,
            double soundX,
            double soundY,
            double soundZ,
            VvvfSoundState.FrameOutput f
    ) throws IOException {
        bw.write(String.format(
                Locale.ROOT,
                "%d,%s,%s,%s,%s,%s,%s,%.4f,%.4f,%.4f,%s,%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.4f,0.0000",
                tick,
                subId,
                carRole,
                propulsionMode,
                hasTractionMotor,
                unitEnergized,
                profileId,
                speedBps,
                tractionRatio,
                regenRatio,
                inTunnel,
                phaseTag,
                motorLayersInstantiated,
                mOffX,
                mOffY,
                mOffZ,
                soundX,
                soundY,
                soundZ,
                f.inverterMode().wireName(),
                f.inverterTotalVol(),
                f.inverterPrimaryPitch(),
                f.gearTotalVol(),
                f.gearEffectivePitch(),
                f.blowerVol(),
                f.aeroVol(),
                f.tunnelVol(),
                f.disconnectTransient(),
                f.reEnergizeRamp()
        ));
        bw.newLine();
    }
}
