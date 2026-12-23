package com.example.bullettrain.catenary;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase3Config;
import com.george_vi.electroenergetics.CEEBlocks;
import com.george_vi.electroenergetics.CEEItems;
import com.george_vi.electroenergetics.config.CEEConfigs;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import com.simibubi.create.content.trains.track.ITrackBlock;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;

/**
 * Atomic static catenary deployment, survival inventory validation/consumption, moving-train corridor
 * safety guard, and non-duplicating Undo service (Phase 3 Stage 3B Probe Report §1 &amp; §3.5).
 *
 * <p>Undo strictly follows the verified CEE 1.1.4 zero-duplication sequence:
 * <ol>
 *   <li>{@link InfrastructureSavedData#removeCatenary(BlockPos, BlockPos)} for all newly created spans (0 item drops)</li>
 *   <li>{@link InfrastructureSavedData#removeNodes(BlockPos)} + previous state restore for newly placed holders still intact</li>
 *   <li>Restore support blocks still matching placed states (skipping externally modified blocks)</li>
 *   <li>{@code sd.setDirty()} + {@code wireSimulationState.reloadLazyConnections()} + immediate {@link CeeCircuitBridge#forceRefreshFeederTopology}</li>
 * </ol>
 */
public final class CatenaryDeploymentService {
    private static final double MOVING_TRAIN_SPEED_THRESHOLD_BPS = 0.05;
    private static final double CORRIDOR_SAFETY_INFLATE_BLOCKS = 16.0;

    private CatenaryDeploymentService() {
    }

    public record MaterialCost(
            int requiredHolders,
            int availableHolders,
            int requiredCopperWires,
            int availableCopperWires,
            int requiredMastBlocks,
            int availableMastBlocks,
            Item mastItem,
            int requiredArmBlocks,
            int availableArmBlocks,
            Item armItem
    ) {
        public boolean hasAllMaterials() {
            return availableHolders >= requiredHolders
                    && availableCopperWires >= requiredCopperWires
                    && availableMastBlocks >= requiredMastBlocks
                    && availableArmBlocks >= requiredArmBlocks;
        }

        public String missingSummary() {
            List<String> parts = new ArrayList<>();
            if (availableHolders < requiredHolders) {
                parts.add("catenary_holder " + availableHolders + "/" + requiredHolders);
            }
            if (availableCopperWires < requiredCopperWires) {
                parts.add("copper_wire " + availableCopperWires + "/" + requiredCopperWires);
            }
            if (availableMastBlocks < requiredMastBlocks) {
                parts.add(BuiltInRegistries.ITEM.getKey(mastItem).getPath() + " " + availableMastBlocks + "/" + requiredMastBlocks);
            }
            if (availableArmBlocks < requiredArmBlocks) {
                parts.add(BuiltInRegistries.ITEM.getKey(armItem).getPath() + " " + availableArmBlocks + "/" + requiredArmBlocks);
            }
            return String.join(", ", parts);
        }
    }

    public record PlacedBlockRecord(BlockPos pos, BlockState placedState, BlockState previousState, boolean isHolder, boolean isMast) {
    }

    public record UndoTransaction(
            ResourceKey<Level> dimension,
            AABB corridorBounds,
            List<TrackPathTracer.SpanPair> createdSpans,
            List<PlacedBlockRecord> placedHolders,
            List<PlacedBlockRecord> placedSupports,
            boolean survivalConsumed,
            int copperWiresPerSpan,
            Item mastItem,
            Item armItem
    ) {
    }

    public record DeployResult(
            boolean success,
            String reasonCode,
            String message,
            int holdersPlaced,
            int spansConnected,
            int supportBlocksPlaced,
            double execTimeMs,
            @Nullable UndoTransaction undoTransaction
    ) {
    }

    public record UndoResult(
            boolean success,
            String reasonCode,
            String message,
            int spansRemoved,
            int holdersRemoved,
            int supportsRemoved,
            int skippedModifiedBlocks,
            int refundedHolders,
            int refundedCopperWires,
            int refundedMastBlocks,
            int refundedArmBlocks
    ) {
    }

    /**
     * Resolves the mast block for {@code SINGLE_MAST} / {@code AUTO_TUNNEL} (offhand block prioritized,
     * falling back to {@link Phase3Config#stringerDefaultMastBlock()}).
     */
    public static Block resolveMastBlock(@Nullable ServerPlayer player) {
        if (player != null) {
            ItemStack offhand = player.getOffhandItem();
            if (!offhand.isEmpty() && offhand.getItem() instanceof BlockItem blockItem) {
                Block b = blockItem.getBlock();
                if (isValidMastBlock(b)) {
                    return b;
                }
            }
        }
        return resolveBlockById(Phase3Config.stringerDefaultMastBlock(), Blocks.DEEPSLATE_BRICK_WALL);
    }

    public static Block resolveArmBlock() {
        return resolveBlockById(Phase3Config.stringerDefaultArmBlock(), Blocks.IRON_BARS);
    }

    public static boolean isValidMastBlock(Block block) {
        if (block == null || block == Blocks.AIR) {
            return false;
        }
        if (block instanceof ITrackBlock || block instanceof CatenaryHolderBlock || block instanceof EntityBlock) {
            return false;
        }
        BlockState def = block.defaultBlockState();
        if (!def.getFluidState().isEmpty()) {
            return false;
        }
        return true;
    }

    private static Block resolveBlockById(String id, Block fallback) {
        try {
            ResourceLocation rl = ResourceLocation.parse(id);
            Block b = BuiltInRegistries.BLOCK.get(rl);
            if (b != null && b != Blocks.AIR) {
                return b;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * Computes exact survival material requirements and current player inventory availability.
     */
    public static MaterialCost computeMaterialCost(
            TrackPathTracer.DeploymentPlan plan,
            @Nullable ServerPlayer player,
            InfrastructureSavedData sd
    ) {
        int reqHolders = plan.newHolderCount();
        int reqSpans = countNewSpans(plan, sd);
        int wiresPerSpan = Phase3Config.stringerCopperWirePerSpan();
        int reqCopperWires = reqSpans * wiresPerSpan;
        int reqMasts = plan.mastBlockCount();
        int reqArms = plan.armBlockCount();

        Item holderItem = CEEBlocks.CATENARY_HOLDER.asItem();
        Item mastItem = plan.mastBlock().asItem();
        Item armItem = plan.armBlock().asItem();

        if (player == null || player.isCreative()) {
            return new MaterialCost(
                    reqHolders, reqHolders,
                    reqCopperWires, reqCopperWires,
                    reqMasts, reqMasts, mastItem,
                    reqArms, reqArms, armItem
            );
        }

        Inventory inv = player.getInventory();
        int availHolders = countItem(inv, holderItem);
        int availWires = countCopperWireEquivalent(inv);
        int availMasts = reqMasts > 0 ? countItem(inv, mastItem) : 0;
        int availArms = reqArms > 0 ? countItem(inv, armItem) : 0;

        return new MaterialCost(
                reqHolders, availHolders,
                reqCopperWires, availWires,
                reqMasts, availMasts, mastItem,
                reqArms, availArms, armItem
        );
    }

    /**
     * Executes a planned static catenary deployment with full safety guards and survival validation.
     */
    public static DeployResult deploy(
            ServerLevel level,
            @Nullable ServerPlayer player,
            TrackPathTracer.DeploymentPlan plan,
            @Nullable CeeCircuitBridge ceeBridge,
            boolean forceCreativeMode
    ) {
        long t0 = System.nanoTime();
        if (player != null && (player.isSpectator() || !player.mayBuild())) {
            return new DeployResult(false, "NO_PERMISSION",
                    "You do not have permission to modify blocks here.", 0, 0, 0, 0.0, null);
        }
        if (plan == null || !plan.isValid()) {
            return new DeployResult(false, "INVALID_PLAN",
                    plan == null ? "No deployment plan." : plan.message(), 0, 0, 0, 0.0, null);
        }
        if (plan.dimension() != null && !level.dimension().equals(plan.dimension())) {
            return new DeployResult(false, "WRONG_DIMENSION",
                    "Switch to the planned dimension before deploying catenary.", 0, 0, 0, 0.0, null);
        }

        // Guardrail #1: NEVER mutate blocks on a corridor occupied by an active moving train
        if (isMovingTrainOccupyingCorridor(level, plan.corridorBounds())) {
            return new DeployResult(false, "MOVING_TRAIN_BLOCKED",
                    "Cannot deploy catenary while a train is moving through the target corridor.", 0, 0, 0,
                    elapsedMs(t0), null);
        }

        InfrastructureSavedData sd = InfrastructureSavedData.load(level);
        boolean survivalMode = !forceCreativeMode && player != null && !player.isCreative();

        MaterialCost cost = computeMaterialCost(plan, survivalMode ? player : null, sd);
        if (survivalMode && !cost.hasAllMaterials()) {
            return new DeployResult(false, "INSUFFICIENT_MATERIALS",
                    "Missing materials: " + cost.missingSummary(), 0, 0, 0, elapsedMs(t0), null);
        }

        // Load chunks along corridor before placing blocks
        ensureChunksLoaded(level, plan.corridorBounds());

        // B-18: Atomically verify every non-reused holder position is air/replaceable before mutating any block
        for (TrackPathTracer.PlannedHolder h : plan.holders()) {
            BlockPos pos = h.pos();
            BlockState prev = level.getBlockState(pos);
            if (!(prev.getBlock() instanceof CatenaryHolderBlock) && !(prev.isAir() || prev.canBeReplaced())) {
                return new DeployResult(false, "OBSTRUCTED",
                        "Holder position " + pos.toShortString() + " is obstructed by a non-replaceable block.",
                        0, 0, 0, elapsedMs(t0), null);
            }
        }

        CatenaryHolderBlock holderBlock = CEEBlocks.CATENARY_HOLDER.get();
        List<PlacedBlockRecord> placedHolders = new ArrayList<>();
        List<PlacedBlockRecord> placedSupports = new ArrayList<>();
        List<TrackPathTracer.SpanPair> createdSpans = new ArrayList<>();

        // 1. Place new holders + synchronously register InWorldNode(0, pos)
        for (TrackPathTracer.PlannedHolder h : plan.holders()) {
            BlockPos pos = h.pos();
            BlockState prev = level.getBlockState(pos);
            if (prev.getBlock() instanceof CatenaryHolderBlock) {
                // Reuse existing holder; ensure node 0 exists
                sd.registerOrUpdateNodes(pos, List.of(0));
                continue;
            }
            if (!(prev.isAir() || prev.canBeReplaced())) {
                continue;
            }
            BlockState targetState = holderBlock.defaultBlockState().setValue(CatenaryHolderBlock.STYLE, h.style());
            level.setBlock(pos, targetState, Block.UPDATE_ALL);
            sd.registerOrUpdateNodes(pos, List.of(0));
            placedHolders.add(new PlacedBlockRecord(pos.immutable(), targetState, prev, true, false));
        }

        // 2. Place support structures (masts + arms)
        for (TrackPathTracer.SupportPlacement sp : plan.supportPlacements()) {
            BlockPos pos = sp.pos();
            BlockState prev = level.getBlockState(pos);
            if (!(prev.isAir() || prev.canBeReplaced())) {
                continue;
            }
            level.setBlock(pos, sp.state(), Block.UPDATE_ALL);
            placedSupports.add(new PlacedBlockRecord(pos.immutable(), sp.state(), prev, false, sp.isMast()));
        }

        // 3. Connect catenary spans (deduplicating against existing connections, strictly skipping airSectionGap)
        Set<CatenaryConnection> existingConns = sd.getAllCatenaryConnections();
        for (TrackPathTracer.SpanPair sp : plan.spans()) {
            if (sp.a().equals(sp.b())) {
                continue;
            }
            CatenaryConnection c = new CatenaryConnection(sp.a(), sp.b());
            if (existingConns.contains(c)) {
                continue;
            }
            sd.connectCatenary(sp.a(), sp.b());
            createdSpans.add(sp);
        }

        // 4. Consume survival materials matching actual placed counts (guaranteed available by pre-check)
        int wiresPerSpan = Phase3Config.stringerCopperWirePerSpan();
        if (survivalMode && player != null) {
            Inventory inv = player.getInventory();
            consumeItem(inv, CEEBlocks.CATENARY_HOLDER.asItem(), placedHolders.size());
            consumeCopperWireEquivalent(inv, createdSpans.size() * wiresPerSpan);
            int actualMasts = 0;
            int actualArms = 0;
            for (PlacedBlockRecord rec : placedSupports) {
                if (rec.isMast()) {
                    actualMasts++;
                } else {
                    actualArms++;
                }
            }
            if (actualMasts > 0) {
                consumeItem(inv, plan.mastBlock().asItem(), actualMasts);
            }
            if (actualArms > 0) {
                consumeItem(inv, plan.armBlock().asItem(), actualArms);
            }
        }

        // 5. Flush CEE SavedData, reload lazy wire index, and immediately refresh Bullet Train FeederTopologyIndex
        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        if (ceeBridge != null) {
            ceeBridge.forceRefreshFeederTopology(level);
        }

        UndoTransaction tx = new UndoTransaction(
                level.dimension(),
                plan.corridorBounds(),
                Collections.unmodifiableList(createdSpans),
                Collections.unmodifiableList(placedHolders),
                Collections.unmodifiableList(placedSupports),
                survivalMode,
                wiresPerSpan,
                plan.mastBlock().asItem(),
                plan.armBlock().asItem()
        );

        double elapsed = elapsedMs(t0);
        CreateBulletTrain.LOGGER.info(
                "[Phase3B] Deployed catenary: len={}b holders={} spans={} supports={} airGap={} survival={} time={}ms",
                String.format("%.1f", plan.totalLengthBlocks()),
                placedHolders.size(),
                createdSpans.size(),
                placedSupports.size(),
                plan.airSectionGap() != null,
                survivalMode,
                String.format("%.2f", elapsed)
        );

        return new DeployResult(
                true,
                "OK",
                String.format("Deployed %d holders, %d spans, %d support blocks (%.1f b).",
                        placedHolders.size(), createdSpans.size(), placedSupports.size(), plan.totalLengthBlocks()),
                placedHolders.size(),
                createdSpans.size(),
                placedSupports.size(),
                elapsed,
                tx
        );
    }

    /**
     * Safely undoes a previous deployment transaction in strict zero-duplication order.
     */
    public static UndoResult undo(
            ServerLevel level,
            @Nullable ServerPlayer player,
            UndoTransaction tx,
            @Nullable CeeCircuitBridge ceeBridge
    ) {
        if (player != null && (player.isSpectator() || !player.mayBuild())) {
            return new UndoResult(false, "NO_PERMISSION", "You do not have permission to modify blocks here.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (tx == null) {
            return new UndoResult(false, "NO_TRANSACTION", "No recent catenary deployment to undo.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (!level.dimension().equals(tx.dimension())) {
            return new UndoResult(false, "WRONG_DIMENSION", "Switch to the dimension of your last deployment to undo.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (isMovingTrainOccupyingCorridor(level, tx.corridorBounds())) {
            return new UndoResult(false, "MOVING_TRAIN_BLOCKED",
                    "Cannot undo catenary while a train is moving through the target corridor.",
                    0, 0, 0, 0, 0, 0, 0, 0);
        }

        ensureChunksLoaded(level, tx.corridorBounds());
        InfrastructureSavedData sd = InfrastructureSavedData.load(level);

        // STEP 1: Remove ALL newly created catenary spans FIRST via sd.removeCatenary (zero world item drops!)
        int spansRemoved = 0;
        Set<CatenaryConnection> currentConns = sd.getAllCatenaryConnections();
        for (TrackPathTracer.SpanPair sp : tx.createdSpans()) {
            CatenaryConnection cc = new CatenaryConnection(sp.a(), sp.b());
            if (currentConns.contains(cc)) {
                sd.removeCatenary(sp.a(), sp.b());
                spansRemoved++;
            }
        }

        // STEP 2: Remove ONLY newly placed holders that are still intact AND have no external wires added afterwards
        int holdersRemoved = 0;
        int skippedModified = 0;
        Set<CatenaryConnection> remainingConns = sd.getAllCatenaryConnections();
        for (PlacedBlockRecord rec : tx.placedHolders()) {
            BlockPos pos = rec.pos();
            BlockState cur = level.getBlockState(pos);
            if (!(cur.getBlock() instanceof CatenaryHolderBlock)) {
                skippedModified++;
                continue;
            }
            if (hasAnyRemainingConnection(sd, remainingConns, pos)) {
                // Another player connected external wires to this holder after deployment -> protect it!
                skippedModified++;
                continue;
            }
            sd.removeNodes(pos); // Safe: 0 remaining catenary connections -> 0 copper_wire world drops
            level.setBlock(pos, rec.previousState(), Block.UPDATE_ALL);
            holdersRemoved++;
        }

        // STEP 3: Restore ONLY support blocks that still match the placed block (protect external edits!)
        int supportsRemoved = 0;
        int removedMasts = 0;
        int removedArms = 0;
        for (PlacedBlockRecord rec : tx.placedSupports()) {
            BlockPos pos = rec.pos();
            BlockState cur = level.getBlockState(pos);
            if (!cur.is(rec.placedState().getBlock())) {
                skippedModified++;
                continue;
            }
            level.setBlock(pos, rec.previousState(), Block.UPDATE_ALL);
            supportsRemoved++;
            if (rec.isMast()) {
                removedMasts++;
            } else {
                removedArms++;
            }
        }

        // STEP 4: Flush CEE SavedData + reload lazy connections + immediate FeederTopologyIndex refresh
        sd.setDirty();
        sd.wireSimulationState.reloadLazyConnections();
        if (ceeBridge != null) {
            ceeBridge.forceRefreshFeederTopology(level);
        }

        // STEP 5: Refund survival materials matching actually removed items
        int refundedHolders = 0;
        int refundedWires = 0;
        int refundedMasts = 0;
        int refundedArms = 0;
        if (tx.survivalConsumed() && player != null && !player.isCreative()) {
            refundedHolders = holdersRemoved;
            refundedWires = spansRemoved * tx.copperWiresPerSpan();
            refundedMasts = removedMasts;
            refundedArms = removedArms;

            giveItems(player, CEEBlocks.CATENARY_HOLDER.asItem(), refundedHolders);
            giveItems(player, CEEItems.COPPER_WIRE.asItem(), refundedWires);
            giveItems(player, tx.mastItem(), refundedMasts);
            giveItems(player, tx.armItem(), refundedArms);
        }

        CreateBulletTrain.LOGGER.info(
                "[Phase3B] Undid catenary: spans={} holders={} supports={} skipped={} refunded(h={},w={},m={},a={})",
                spansRemoved, holdersRemoved, supportsRemoved, skippedModified,
                refundedHolders, refundedWires, refundedMasts, refundedArms
        );

        return new UndoResult(
                true,
                "OK",
                String.format("Undid %d spans, %d holders, %d supports (skipped %d modified).",
                        spansRemoved, holdersRemoved, supportsRemoved, skippedModified),
                spansRemoved,
                holdersRemoved,
                supportsRemoved,
                skippedModified,
                refundedHolders,
                refundedWires,
                refundedMasts,
                refundedArms
        );
    }

    /**
     * Checks whether any active moving train in {@code level} occupies or approaches {@code corridorBounds}.
     */
    public static boolean isMovingTrainOccupyingCorridor(ServerLevel level, AABB corridorBounds) {
        AABB inflated = corridorBounds.inflate(CORRIDOR_SAFETY_INFLATE_BLOCKS, 8.0, CORRIDOR_SAFETY_INFLATE_BLOCKS);
        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        for (SableTrain train : SableTrainRegistry.all()) {
            if (train == null || train.level() != level) {
                continue;
            }
            double speedBps = Math.abs(train.speed() * 20.0);
            if (speedBps <= MOVING_TRAIN_SPEED_THRESHOLD_BPS) {
                continue;
            }
            ServerSubLevel sub = container != null ? TrainPhysicsBridge.resolveSubLevel(container, train) : null;
            if (sub != null && !sub.isRemoved()) {
                BoundingBox3dc bb = sub.boundingBox();
                if (bb != null && inflated.intersects(bb.minX(), bb.minY(), bb.minZ(), bb.maxX(), bb.maxY(), bb.maxZ())) {
                    return true;
                }
            }
            if (train.car() != null && train.car().carriage() != null && train.car().carriage().center() != null) {
                var c = train.car().carriage().center();
                if (inflated.contains(c.x, c.y, c.z)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasAnyRemainingConnection(
            InfrastructureSavedData sd,
            Set<CatenaryConnection> remainingCatenary,
            BlockPos pos
    ) {
        for (CatenaryConnection cc : remainingCatenary) {
            if (cc.isAny(pos)) {
                return true;
            }
        }
        var nonCat = sd.getConnections(new InWorldNode(0, pos));
        return nonCat != null && !nonCat.isEmpty();
    }

    private static int countNewSpans(TrackPathTracer.DeploymentPlan plan, InfrastructureSavedData sd) {
        Set<CatenaryConnection> existing = sd.getAllCatenaryConnections();
        int count = 0;
        for (TrackPathTracer.SpanPair sp : plan.spans()) {
            if (!sp.a().equals(sp.b()) && !existing.contains(new CatenaryConnection(sp.a(), sp.b()))) {
                count++;
            }
        }
        return count;
    }

    private static void ensureChunksLoaded(ServerLevel level, AABB bounds) {
        int minCx = ((int) Math.floor(bounds.minX)) >> 4;
        int maxCx = ((int) Math.floor(bounds.maxX)) >> 4;
        int minCz = ((int) Math.floor(bounds.minZ)) >> 4;
        int maxCz = ((int) Math.floor(bounds.maxZ)) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                level.getChunk(cx, cz, ChunkStatus.FULL, true);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Survival Inventory Helpers (Copper Wire + Copper Wire Spool Equivalence)
    // -------------------------------------------------------------------------

    private static int wiresPerSpool() {
        try {
            if (CEEConfigs.server() != null && CEEConfigs.server().wiresPerSpool != null) {
                return Math.max(1, CEEConfigs.server().wiresPerSpool.get());
            }
        } catch (Throwable ignored) {
        }
        return 4;
    }

    private static int countItem(Inventory inv, Item target) {
        if (target == null) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(target)) {
                total += st.getCount();
            }
        }
        return total;
    }

    private static int countCopperWireEquivalent(Inventory inv) {
        int rawWires = countItem(inv, CEEItems.COPPER_WIRE.asItem());
        int spools = countItem(inv, CEEItems.COPPER_WIRE_SPOOL.asItem());
        return rawWires + spools * wiresPerSpool();
    }

    private static void consumeItem(Inventory inv, Item target, int amount) {
        int remaining = amount;
        for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(target)) {
                int take = Math.min(remaining, st.getCount());
                st.shrink(take);
                remaining -= take;
            }
        }
    }

    private static void consumeCopperWireEquivalent(Inventory inv, int requiredWires) {
        int remaining = requiredWires;
        // 1. Consume loose copper_wire first
        Item wireItem = CEEItems.COPPER_WIRE.asItem();
        for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(wireItem)) {
                int take = Math.min(remaining, st.getCount());
                st.shrink(take);
                remaining -= take;
            }
        }
        if (remaining <= 0) {
            return;
        }
        // 2. Consume copper_wire_spool as wiresPerSpool equivalent, returning empty_spool + any wire remainder
        int perSpool = wiresPerSpool();
        Item spoolItem = CEEItems.COPPER_WIRE_SPOOL.asItem();
        int spoolsUsed = 0;
        while (remaining > 0) {
            boolean took = false;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty() && st.is(spoolItem)) {
                    st.shrink(1);
                    spoolsUsed++;
                    remaining -= perSpool;
                    took = true;
                    break;
                }
            }
            if (!took) {
                break;
            }
        }
        if (spoolsUsed > 0) {
            boolean alt = false;
            try {
                alt = CEEConfigs.server() != null
                        && CEEConfigs.server().alternateWirePlacement != null
                        && CEEConfigs.server().alternateWirePlacement.get();
            } catch (Throwable ignored) {
            }
            if (!alt) {
                giveItems(inv.player, CEEItems.EMPTY_SPOOL.asItem(), spoolsUsed);
            }
        }
        if (remaining < 0) {
            // Change from breaking a partial spool
            giveItems(inv.player, wireItem, -remaining);
        }
    }

    private static void giveItems(net.minecraft.world.entity.player.Player player, Item item, int count) {
        if (item == null || count <= 0) {
            return;
        }
        int remaining = count;
        int maxStack = Math.max(1, item.getDefaultMaxStackSize());
        while (remaining > 0) {
            int batch = Math.min(remaining, maxStack);
            ItemStack stack = new ItemStack(item, batch);
            if (!player.getInventory().add(stack)) {
                player.drop(stack, false);
            }
            remaining -= batch;
        }
    }

    private static double elapsedMs(long startNs) {
        return (System.nanoTime() - startNs) / 1_000_000.0;
    }
}
