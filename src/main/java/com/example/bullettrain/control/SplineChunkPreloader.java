package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicketManager;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/**
 * Manages HSR chunk tickets, Sticky Permits, propagated effective loaded chunk budgets,
 * and continuous ready distance {@code d_ready} along straight {@link TrackGraph} corridors (Phase 0A §2.2).
 *
 * <ul>
 *   <li>Tier 1 ({@code ENTITY_TICKING}, region ticket distance = 2 -&gt; level 31): covers the full carriage
 *       bounding box plus safety margin. Retained even after full stop so Sable never unloads unmanned trains.</li>
 *   <li>Tier 2 ({@code BLOCK_TICKING}, region ticket distance = 1 -&gt; level 32): forward movement authority
 *       corridor satisfying {@link PhysicsChunkTicketManager#isChunkLoadedEnough(ServerLevel, int, int)}.</li>
 *   <li>Sticky Permit: previously issued Tier 2 permits are NEVER revoked due to global budget exhaustion;
 *       budget exhaustion only halts new forward extension.</li>
 *   <li>Propagated Effective Loaded Chunks: counts the union of all chunks kept loaded up to
 *       {@link ChunkLevel#MAX_LEVEL} (Chebyshev radius {@code distance + ChunkLevel.RADIUS_AROUND_FULL_CHUNK})
 *       maintained incrementally in O(1) read time per tick.</li>
 *   <li>Collider Readiness: requires {@code ChunkStatus.FULL} + {@code inBlockTickingRange} +
 *       experimental {@code +2 tick} delay (no direct Rapier collider query API exists in Sable 2.0.6).</li>
 * </ul>
 */
public final class SplineChunkPreloader {
    public static final int TIER_1_OCCUPANCY = 1;
    public static final int TIER_2_PERMIT = 2;

    // ServerChunkCache#addRegionTicket creates level = 33 - distance:
    //   distance = 2 -> center level 31 (ENTITY_TICKING)
    //   distance = 1 -> center level 32 (BLOCK_TICKING, required by Sable isChunkLoadedEnough)
    public static final int TIER_1_TICKET_DISTANCE = 2;
    public static final int TIER_2_TICKET_DISTANCE = 1;

    private static final double FORWARD_SAMPLE_STEP_BLOCKS = 4.0;
    private static final double READY_WALK_STEP_BLOCKS = 0.5;

    public record TrainTicketKey(UUID trainId, int tier) implements Comparable<TrainTicketKey> {
        @Override
        public int compareTo(TrainTicketKey other) {
            int cmp = this.trainId.compareTo(other.trainId);
            return cmp != 0 ? cmp : Integer.compare(this.tier, other.tier);
        }
    }

    public static final TicketType<TrainTicketKey> HSR_CHUNK_TICKET =
            TicketType.create("bullet_train_hsr", TrainTicketKey::compareTo);

    public record PreloadSnapshot(
            double dReady,
            double permitEndS,
            int effectiveLoadedChunks,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            int tier1ChunkCount,
            int tier2ChunkCount,
            boolean permitFrozen,
            boolean budgetCapped,
            boolean allCarsTier1Covered,
            int stickyPermitRevokedCount,
            double effectiveLookaheadBlocks,
            int pendingNewGenChunks,
            int newGenRequestsThisTick
    ) {
        public PreloadSnapshot(
                double dReady,
                double permitEndS,
                int effectiveLoadedChunks,
                int baselineLoadedChunks,
                int hsrAddedChunks,
                int tier1EffectiveChunks,
                int tier2EffectiveChunks,
                int tier1ChunkCount,
                int tier2ChunkCount,
                boolean permitFrozen,
                boolean budgetCapped,
                boolean allCarsTier1Covered,
                int stickyPermitRevokedCount,
                double effectiveLookaheadBlocks
        ) {
            this(
                    dReady,
                    permitEndS,
                    effectiveLoadedChunks,
                    baselineLoadedChunks,
                    hsrAddedChunks,
                    tier1EffectiveChunks,
                    tier2EffectiveChunks,
                    tier1ChunkCount,
                    tier2ChunkCount,
                    permitFrozen,
                    budgetCapped,
                    allCarsTier1Covered,
                    stickyPermitRevokedCount,
                    effectiveLookaheadBlocks,
                    0,
                    0
            );
        }

        public PreloadSnapshot(
                double dReady,
                double permitEndS,
                int effectiveLoadedChunks,
                int baselineLoadedChunks,
                int hsrAddedChunks,
                int tier1EffectiveChunks,
                int tier2EffectiveChunks,
                int tier1ChunkCount,
                int tier2ChunkCount,
                boolean permitFrozen,
                boolean budgetCapped
        ) {
            this(
                    dReady,
                    permitEndS,
                    effectiveLoadedChunks,
                    baselineLoadedChunks,
                    hsrAddedChunks,
                    tier1EffectiveChunks,
                    tier2EffectiveChunks,
                    tier1ChunkCount,
                    tier2ChunkCount,
                    permitFrozen,
                    budgetCapped,
                    true,
                    0,
                    Phase0aConfig.maxForwardLookaheadBlocks(),
                    0,
                    0
            );
        }
    }

    private static final class TrainPreloadState {
        final UUID trainId;
        ResourceKey<Level> dimension;
        final LongSet tier1Chunks = new LongOpenHashSet();
        // Map of chunkLong -> lastTickSeenRelevant (either ahead on corridor or overlapping carriage)
        final Long2LongOpenHashMap tier2StickyChunks = new Long2LongOpenHashMap();
        boolean permitFrozen;
        double frozenPermitEndS = Double.NaN;
        double lastPermitEndS = Double.NaN;
        double lastDReady = 0.0;
        boolean lastBudgetCapped;
        int stoppedContinuousTicks;
        int lastNewGenRequestsThisTick;
        int lastPendingNewGenChunks;
        final LongOpenHashSet prevPendingNewGenSet = new LongOpenHashSet();

        TrainPreloadState(UUID trainId, ResourceKey<Level> dimension) {
            this.trainId = trainId;
            this.dimension = dimension;
            this.tier2StickyChunks.defaultReturnValue(Long.MIN_VALUE);
        }
    }

    private final Map<UUID, TrainPreloadState> trainStates = new HashMap<>();
    // Per-dimension union refcounts of chunks kept loaded by our region tickets (level <= ChunkLevel.MAX_LEVEL)
    private final Map<ResourceKey<Level>, Long2IntOpenHashMap> effectiveLoadedRefCounts = new HashMap<>();
    private final Map<ResourceKey<Level>, Long2IntOpenHashMap> tier1EffectiveRefCounts = new HashMap<>();
    private final Map<ResourceKey<Level>, Long2IntOpenHashMap> tier2EffectiveRefCounts = new HashMap<>();
    private final Map<ResourceKey<Level>, LongOpenHashSet> knownGeneratedChunksByDim = new HashMap<>();
    // Per-dimension chunk -> first tick when FULL + inBlockTickingRange became simultaneously true
    private final Map<ResourceKey<Level>, Long2LongOpenHashMap> chunkReadySinceTicks = new HashMap<>();

    private int globalBudgetCap = -1;
    private boolean manualBudgetOverride;

    public SplineChunkPreloader() {
        // Defer reading Phase0aConfig until config is loaded (syncDefaultBudgetIfUnset on first tick).
    }

    public void syncDefaultBudgetIfUnset() {
        if (this.globalBudgetCap <= 0) {
            this.globalBudgetCap = Phase0aConfig.defaultGlobalBudgetCap();
        }
    }

    /**
     * Automatically adjusts global budget cap for 3+ simultaneous consists (Stage 2B 2B-T4 budget)
     * unless an operator explicitly pinned a custom budget via {@link #setGlobalBudgetCap(int)}.
     */
    public void syncMultiConsistBudget(int activeConsistCount) {
        if (manualBudgetOverride) {
            return;
        }
        if (activeConsistCount >= 3) {
            this.globalBudgetCap = Math.max(Phase0aConfig.defaultGlobalBudgetCap(), Phase2Config.multiConsistBudgetCap());
        } else {
            this.globalBudgetCap = Phase0aConfig.defaultGlobalBudgetCap();
        }
    }

    public void setGlobalBudgetCap(int maxEffectiveChunks) {
        this.globalBudgetCap = Math.max(1, maxEffectiveChunks);
        this.manualBudgetOverride = true;
    }

    public int getGlobalBudgetCap() {
        syncDefaultBudgetIfUnset();
        return this.globalBudgetCap;
    }

    /**
     * Freezes or resumes forward permit extension for {@code trainId} (Phase 0A §2.2 test hook).
     * When frozen, already-issued Sticky Permits remain intact and {@code permit_end_s} is capped at its
     * latched value at freeze time.
     */
    public void freezePermitExtension(UUID trainId, boolean freeze) {
        TrainPreloadState state = trainStates.get(trainId);
        if (state == null) {
            return;
        }
        if (freeze) {
            if (!state.permitFrozen) {
                state.permitFrozen = true;
                state.frozenPermitEndS = state.lastPermitEndS; // NaN if never ticked yet; latched on next update
            }
        } else {
            state.permitFrozen = false;
            state.frozenPermitEndS = Double.NaN;
        }
    }

    public boolean isPermitFrozen(UUID trainId) {
        TrainPreloadState state = trainStates.get(trainId);
        return state != null && state.permitFrozen;
    }

    /**
     * Adjusts latched permit coordinates when {@link TrackCursor#resetOriginToZero()} shifts {@code tipS}.
     */
    public void shiftCoordinateOrigin(UUID trainId, double subtractedShift) {
        TrainPreloadState state = trainStates.get(trainId);
        if (state == null) {
            return;
        }
        if (Double.isFinite(state.frozenPermitEndS)) {
            state.frozenPermitEndS -= subtractedShift;
        }
        if (Double.isFinite(state.lastPermitEndS)) {
            state.lastPermitEndS -= subtractedShift;
        }
    }

    public int getEffectiveLoadedChunks() {
        int total = 0;
        for (Long2IntOpenHashMap map : effectiveLoadedRefCounts.values()) {
            total += map.size();
        }
        return total;
    }

    public int getTier1EffectiveLoadedChunks() {
        int total = 0;
        for (Long2IntOpenHashMap map : tier1EffectiveRefCounts.values()) {
            total += map.size();
        }
        return total;
    }

    public int getTier2EffectiveLoadedChunks() {
        int total = 0;
        for (Long2IntOpenHashMap map : tier2EffectiveRefCounts.values()) {
            total += map.size();
        }
        return total;
    }

    /**
     * Separates {@code level}'s total loaded chunks into non-HSR baseline chunks and net chunks
     * loaded exclusively due to HSR tickets (excluding overlap with spawn chunks and online players).
     *
     * <p>Guarantees {@code baseline + hsrAdded == totalLevelLoaded}.
     */
    private int computeHsrAddedChunks(ServerLevel level, ResourceKey<Level> dim) {
        Long2IntOpenHashMap hsrChunks = effectiveLoadedRefCounts.get(dim);
        int totalLoaded = level.getChunkSource().getLoadedChunksCount();
        if (hsrChunks == null || hsrChunks.isEmpty() || totalLoaded <= 0) {
            return 0;
        }

        BlockPos spawnPos = level.getSharedSpawnPos();
        int spawnCx = spawnPos.getX() >> 4;
        int spawnCz = spawnPos.getZ() >> 4;
        int spawnRule = level.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS);
        int spawnRadius = spawnRule > 0 ? (spawnRule + 1 + ChunkLevel.RADIUS_AROUND_FULL_CHUNK) : -1;

        List<ServerPlayer> players = level.players();
        int playerRadius = level.getServer().getPlayerList().getViewDistance() + 1 + ChunkLevel.RADIUS_AROUND_FULL_CHUNK;
        int[] playerCx = new int[players.size()];
        int[] playerCz = new int[players.size()];
        for (int i = 0; i < players.size(); i++) {
            ChunkPos cp = players.get(i).chunkPosition();
            playerCx[i] = cp.x;
            playerCz[i] = cp.z;
        }

        int added = 0;
        LongIterator it = hsrChunks.keySet().iterator();
        while (it.hasNext()) {
            long posLong = it.nextLong();
            int cx = ChunkPos.getX(posLong);
            int cz = ChunkPos.getZ(posLong);
            if (spawnRadius >= 0 && Math.max(Math.abs(cx - spawnCx), Math.abs(cz - spawnCz)) <= spawnRadius) {
                continue;
            }
            boolean coveredByPlayer = false;
            for (int i = 0; i < playerCx.length; i++) {
                if (Math.max(Math.abs(cx - playerCx[i]), Math.abs(cz - playerCz[i])) <= playerRadius) {
                    coveredByPlayer = true;
                    break;
                }
            }
            if (!coveredByPlayer) {
                added++;
            }
        }
        return Math.min(added, totalLoaded);
    }

    public int getTier1ChunkCount(UUID trainId) {
        TrainPreloadState state = trainStates.get(trainId);
        return state == null ? 0 : state.tier1Chunks.size();
    }

    public int getTier2ChunkCount(UUID trainId) {
        TrainPreloadState state = trainStates.get(trainId);
        return state == null ? 0 : state.tier2StickyChunks.size();
    }

    /**
     * Main-thread per-tick update (single-car compatibility wrapper; called exclusively from {@code LevelTickEvent.Post}).
     */
    public PreloadSnapshot update(
            ServerLevel level,
            UUID trainId,
            TrackCursor cursor,
            long currentTick,
            boolean isStopped
    ) {
        BoundingBox3dc singleBox = cursor.lastOccupiedWorldBox();
        List<BoundingBox3dc> boxes = singleBox != null ? List.of(singleBox) : List.of();
        return update(level, trainId, cursor, boxes, currentTick, isStopped, 0.0, 0.0);
    }

    /**
     * Main-thread per-tick update supporting full multi-car consist Tier 1 occupancy and Stage 1A 3-point chunk
     * budget compression (Tier 1 {@code margin=0}, speed-scaled dynamic lookahead, and shortened trailing release
     * while strictly upholding Sticky Permit and post-stop full-consist Tier 1 retention).
     */
    public PreloadSnapshot update(
            ServerLevel level,
            UUID trainId,
            TrackCursor cursor,
            List<BoundingBox3dc> occupiedCarWorldBoxes,
            long currentTick,
            boolean isStopped,
            double speedBps,
            double launchSpeedHintBps
    ) {
        ResourceKey<Level> dim = level.dimension();
        TrainPreloadState state = trainStates.computeIfAbsent(trainId, id -> new TrainPreloadState(id, dim));

        // Handle dimension switch cleanly
        if (!Objects.equals(state.dimension, dim)) {
            ServerLevel oldLevel = level.getServer().getLevel(state.dimension);
            if (oldLevel != null) {
                releaseAllForTrain(oldLevel, state);
            } else {
                dropStateTrackingOnly(state);
            }
            state.dimension = dim;
        }

        ServerChunkCache chunkSource = level.getChunkSource();
        boolean optimizeChunks = Phase1Config.chunkOptimizationEnabled();

        // 1. Update Tier 1 (FULL Consist Occupancy across all carriages + bogeys).
        //    NEVER released after full stop; NEVER blocked by globalBudgetCap.
        List<BoundingBox3dc> effectiveBoxes = !occupiedCarWorldBoxes.isEmpty()
                ? occupiedCarWorldBoxes
                : (cursor.lastOccupiedWorldBox() != null ? List.of(cursor.lastOccupiedWorldBox()) : List.of());
        int tier1Margin = optimizeChunks
                ? Phase1Config.optimizedTier1MarginChunks()
                : Phase0aConfig.tier1SafetyMarginChunks();
        LongSet desiredTier1 = computeTier1Chunks(effectiveBoxes, tier1Margin);
        if (!desiredTier1.isEmpty()) {
            // Add missing Tier 1 chunks first so coverage never dips
            LongIterator addIt = desiredTier1.iterator();
            while (addIt.hasNext()) {
                long chunkLong = addIt.nextLong();
                if (state.tier1Chunks.add(chunkLong)) {
                    addRegionTicketAndAccount(chunkSource, dim, trainId, TIER_1_OCCUPANCY, TIER_1_TICKET_DISTANCE, chunkLong);
                }
            }
            // Release Tier 1 chunks that the moving consist has completely vacated (kept 100% intact when stopped)
            if (!isStopped) {
                LongIterator oldIt = state.tier1Chunks.iterator();
                while (oldIt.hasNext()) {
                    long chunkLong = oldIt.nextLong();
                    if (!desiredTier1.contains(chunkLong)) {
                        oldIt.remove();
                        removeRegionTicketAndAccount(chunkSource, dim, trainId, TIER_1_OCCUPANCY, TIER_1_TICKET_DISTANCE, chunkLong);
                    }
                }
            }
        }
        boolean allCarsTier1Covered = verifyExactCarOccupancyCovered(effectiveBoxes, state.tier1Chunks);

        // 2. Collect ordered forward chunks along the TrackGraph corridor using speed-scaled dynamic lookahead.
        //    Stage 2B standstill compression: once completely stopped for >= standstillCompressDelayTicks (and no
        //    launch hint is armed), compress forward Tier 2 lookahead to standstillLookaheadBlocks (48 b) so parked
        //    consists do not consume moving-corridor chunk budget while keeping 100% Tier 1 car coverage intact.
        if (isStopped && launchSpeedHintBps <= 0.1) {
            state.stoppedContinuousTicks++;
        } else {
            state.stoppedContinuousTicks = 0;
        }
        boolean standstillCompressed = optimizeChunks
                && isStopped
                && !state.permitFrozen
                && launchSpeedHintBps <= 0.1
                && state.stoppedContinuousTicks >= Phase2Config.standstillCompressDelayTicks();
        double maxLookahead = standstillCompressed
                ? Phase2Config.standstillLookaheadBlocks()
                : computeEffectiveLookaheadBlocks(optimizeChunks, speedBps, launchSpeedHintBps);
        List<Long> orderedForwardChunks = collectForwardCorridorChunks(cursor, maxLookahead);
        LongSet forwardSet = new LongOpenHashSet(orderedForwardChunks);

        // 3. Sticky Permit preservation & trailing/standstill-excess release:
        //    - While moving: ONLY release chunks strictly cleared behind consist tail after grace period.
        //    - While stopped & standstill-compressed (zero kinetic energy, !permitFrozen): release excess
        //      Tier 2 chunks beyond standstillLookaheadBlocks; NEVER touch Tier 1 (100% car coverage) and
        //      NEVER revoke permits while moving or permitFrozen (stickyPermitRevokedCount == 0).
        int trailingDelay = optimizeChunks
                ? Phase1Config.trailingReleaseMinTicks()
                : Phase0aConfig.permitTrailingReleaseDelayTicks();
        double trailingMinDist = optimizeChunks
                ? Phase1Config.trailingReleaseMinDistanceBlocks()
                : 0.0;
        List<Long> toRelease = new ArrayList<>();
        for (var entry : state.tier2StickyChunks.long2LongEntrySet()) {
            long chunkLong = entry.getLongKey();
            if (forwardSet.contains(chunkLong) || state.tier1Chunks.contains(chunkLong)) {
                entry.setValue(currentTick);
            } else if (!state.permitFrozen) {
                if (!isStopped) {
                    long lastRelevant = entry.getLongValue();
                    if (currentTick - lastRelevant >= trailingDelay) {
                        if (trailingMinDist <= 0.0 || isChunkClearBehindConsist(chunkLong, effectiveBoxes, trailingMinDist)) {
                            toRelease.add(chunkLong);
                        }
                    }
                } else if (standstillCompressed) {
                    toRelease.add(chunkLong);
                }
            }
        }
        for (long chunkLong : toRelease) {
            state.tier2StickyChunks.remove(chunkLong);
            removeRegionTicketAndAccount(chunkSource, dim, trainId, TIER_2_PERMIT, TIER_2_TICKET_DISTANCE, chunkLong);
        }

        // 4. Extend NEW forward Tier 2 permits ONLY when not frozen and not derailed, respecting globalBudgetCap
        //    and Stage 2B per-consist ungenerated chunk request throttle (at most 1 forward corridor chunk/tick
        //    = 320 b/s extension rate, 4x faster than 80 b/s cruise, and back-pressure pause if >= 8 in-flight
        //    worldgen chunks exist on this consist so new-gen rate stays <= 2/tick and concurrent <= 10/consist).
        boolean budgetCapped = false;
        int maxNewGenPerTick = Math.max(1, Phase2Config.maxNewGenRequestsPerTick());
        int maxCorridorAddsThisTick = Math.max(1, maxNewGenPerTick / 2); // 1 corridor chunk -> <=2 lateral FULL chunks
        int corridorAddsThisTick = 0;
        LongOpenHashSet knownGen = knownGeneratedChunksByDim.computeIfAbsent(dim, k -> new LongOpenHashSet());
        if (!state.permitFrozen && !cursor.isDerailed() && state.lastPendingNewGenChunks < 8) {
            for (long chunkLong : orderedForwardChunks) {
                if (state.tier1Chunks.contains(chunkLong) || state.tier2StickyChunks.containsKey(chunkLong)) {
                    continue;
                }
                if (corridorAddsThisTick >= maxCorridorAddsThisTick) {
                    break;
                }
                int cx = ChunkPos.getX(chunkLong);
                int cz = ChunkPos.getZ(chunkLong);
                int additional = countAdditionalEffectiveChunks(dim, cx, cz, TIER_2_TICKET_DISTANCE);
                if (getEffectiveLoadedChunks() + additional <= this.globalBudgetCap) {
                    state.tier2StickyChunks.put(chunkLong, currentTick);
                    addRegionTicketAndAccount(chunkSource, dim, trainId, TIER_2_PERMIT, TIER_2_TICKET_DISTANCE, chunkLong);
                    corridorAddsThisTick++;
                } else {
                    // Sticky Permit invariant: stop extending ONLY; NEVER revoke existing permits!
                    budgetCapped = true;
                    break;
                }
            }
        }
        state.lastBudgetCapped = budgetCapped;

        // 5. Refresh FULL + inBlockTickingRange readiness timers for all permitted chunks & count truly
        //    newly generating FULL-target chunks (dz in {-2, 0, +2}, ticketLevel <= 33; non-blocking O(1)
        //    ChunkHolder status + generationRefCount check; 0 on pre-generated corridors).
        LongSet allPermitted = new LongOpenHashSet(state.tier1Chunks.size() + state.tier2StickyChunks.size());
        allPermitted.addAll(state.tier1Chunks);
        allPermitted.addAll(state.tier2StickyChunks.keySet());
        LongOpenHashSet pendingNewGenSet = new LongOpenHashSet();
        LongIterator permIt = allPermitted.iterator();
        while (permIt.hasNext()) {
            long cl = permIt.nextLong();
            int cx = ChunkPos.getX(cl);
            int cz = ChunkPos.getZ(cl);
            if (chunkSource.getChunkNow(cx, cz) != null) {
                knownGen.add(cl);
            }
            for (int dz : new int[]{-2, 0, 2}) {
                long probeCl = ChunkPos.asLong(cx, cz + dz);
                ChunkHolder holder = chunkSource.chunkMap.getVisibleChunkIfPresent(probeCl);
                if (holder != null) {
                    ChunkStatus persisted = holder.getPersistedStatus();
                    ChunkStatus latest = holder.getLatestStatus();
                    if ((persisted != null && persisted.isOrAfter(ChunkStatus.FULL))
                            || (latest != null && latest.isOrAfter(ChunkStatus.FULL))) {
                        knownGen.add(probeCl);
                    } else if (!knownGen.contains(probeCl)
                            && (holder.getGenerationRefCount() > 0 || latest != null)) {
                        pendingNewGenSet.add(probeCl);
                    }
                }
            }
            updateChunkReadinessTimer(level, dim, cl, currentTick);
        }
        int newGenRequestsThisTick = 0;
        LongIterator ngIt = pendingNewGenSet.iterator();
        while (ngIt.hasNext()) {
            if (!state.prevPendingNewGenSet.contains(ngIt.nextLong())) {
                newGenRequestsThisTick++;
            }
        }
        state.prevPendingNewGenSet.clear();
        state.prevPendingNewGenSet.addAll(pendingNewGenSet);
        int pendingNewGenChunks = pendingNewGenSet.size();
        state.lastPendingNewGenChunks = pendingNewGenChunks;
        state.lastNewGenRequestsThisTick = newGenRequestsThisTick;

        // 6. Measure continuous ready permitted distance d_ready from physical nose
        double measureLimit = Math.max(maxLookahead, Phase0aConfig.maxForwardLookaheadBlocks());
        double rawDReady = computeContinuousReadyDistance(level, dim, cursor, state, currentTick, measureLimit);
        double tipS = cursor.tipS();
        double rawPermitEndS = tipS + rawDReady;

        if (state.permitFrozen) {
            if (Double.isNaN(state.frozenPermitEndS)) {
                state.frozenPermitEndS = rawPermitEndS;
            }
            // Frozen permit end can never advance past frozenPermitEndS
            double cappedPermitEndS = Math.min(state.frozenPermitEndS, rawPermitEndS);
            state.lastPermitEndS = cappedPermitEndS;
            state.lastDReady = Math.max(0.0, cappedPermitEndS - tipS);
        } else {
            state.lastPermitEndS = rawPermitEndS;
            state.lastDReady = rawDReady;
        }

        int totalLevelLoaded = level.getChunkSource().getLoadedChunksCount();
        int hsrAddedChunks = computeHsrAddedChunks(level, dim);
        int baselineLoadedChunks = Math.max(0, totalLevelLoaded - hsrAddedChunks);

        return new PreloadSnapshot(
                state.lastDReady,
                state.lastPermitEndS,
                getEffectiveLoadedChunks(),
                baselineLoadedChunks,
                hsrAddedChunks,
                getTier1EffectiveLoadedChunks(),
                getTier2EffectiveLoadedChunks(),
                state.tier1Chunks.size(),
                state.tier2StickyChunks.size(),
                state.permitFrozen,
                state.lastBudgetCapped,
                allCarsTier1Covered,
                0, // Sticky Permits are structurally never revoked due to budget cap or freeze
                maxLookahead,
                pendingNewGenChunks,
                newGenRequestsThisTick
        );
    }

    /**
     * Releases all tickets owned by {@code trainId} when the train is permanently removed from the world.
     */
    public void removeTrain(ServerLevel level, UUID trainId) {
        TrainPreloadState state = trainStates.remove(trainId);
        if (state == null) {
            return;
        }
        ServerLevel owningLevel = level.getServer().getLevel(state.dimension);
        if (owningLevel != null) {
            releaseAllForTrain(owningLevel, state);
        } else {
            dropStateTrackingOnly(state);
        }
    }

    /**
     * Releases all tickets across all dimensions (called on server stop).
     */
    public void clearAll(net.minecraft.server.MinecraftServer server) {
        Iterator<TrainPreloadState> it = trainStates.values().iterator();
        while (it.hasNext()) {
            TrainPreloadState state = it.next();
            ServerLevel level = server.getLevel(state.dimension);
            if (level != null) {
                releaseAllForTrain(level, state);
            }
            it.remove();
        }
        effectiveLoadedRefCounts.clear();
        tier1EffectiveRefCounts.clear();
        tier2EffectiveRefCounts.clear();
        knownGeneratedChunksByDim.clear();
        chunkReadySinceTicks.clear();
    }

    private static double computeEffectiveLookaheadBlocks(
            boolean optimizeChunks,
            double speedBps,
            double launchSpeedHintBps
    ) {
        if (!optimizeChunks) {
            return Phase0aConfig.maxForwardLookaheadBlocks();
        }
        double vRef = Math.max(Math.max(0.0, speedBps), Math.max(0.0, launchSpeedHintBps));
        double bMin = Phase0aConfig.bMin();
        double tau = Phase0aConfig.tau();
        double aDelay = Phase0aConfig.residualAccelDuringDelay();
        double marginM = Phase0aConfig.marginM();

        double vBrake = vRef + aDelay * tau;
        double dDelay = vRef * tau + 0.5 * aDelay * tau * tau;
        double dStop = dDelay + (vBrake * vBrake) / (2.0 * bMin) + marginM;

        double target = dStop + Phase1Config.dynamicLookaheadBufferBlocks();
        double minBlocks = Phase1Config.dynamicLookaheadMinBlocks();
        double maxBlocks = Math.min(Phase1Config.dynamicLookaheadMaxBlocks(), Phase0aConfig.maxForwardLookaheadBlocks());
        if (maxBlocks < minBlocks) {
            maxBlocks = minBlocks;
        }
        return Mth.clamp(target, minBlocks, maxBlocks);
    }

    private static LongSet computeTier1Chunks(List<BoundingBox3dc> boxes, int margin) {
        LongSet chunks = new LongOpenHashSet();
        for (BoundingBox3dc bb : boxes) {
            if (bb == null) {
                continue;
            }
            int minCx = (Mth.floor(bb.minX()) >> 4) - margin;
            int maxCx = (Mth.floor(bb.maxX()) >> 4) + margin;
            int minCz = (Mth.floor(bb.minZ()) >> 4) - margin;
            int maxCz = (Mth.floor(bb.maxZ()) >> 4) + margin;
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    chunks.add(ChunkPos.asLong(cx, cz));
                }
            }
        }
        return chunks;
    }

    private static boolean verifyExactCarOccupancyCovered(List<BoundingBox3dc> boxes, LongSet activeTier1) {
        if (boxes.isEmpty()) {
            return true;
        }
        for (BoundingBox3dc bb : boxes) {
            if (bb == null) {
                continue;
            }
            int minCx = Mth.floor(bb.minX()) >> 4;
            int maxCx = Mth.floor(bb.maxX()) >> 4;
            int minCz = Mth.floor(bb.minZ()) >> 4;
            int maxCz = Mth.floor(bb.maxZ()) >> 4;
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    if (!activeTier1.contains(ChunkPos.asLong(cx, cz))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean isChunkClearBehindConsist(
            long chunkLong,
            List<BoundingBox3dc> carBoxes,
            double minClearanceBlocks
    ) {
        if (carBoxes.isEmpty()) {
            return true;
        }
        double chunkCenterX = (ChunkPos.getX(chunkLong) << 4) + 8.0;
        double chunkCenterZ = (ChunkPos.getZ(chunkLong) << 4) + 8.0;
        double minClearSqr = minClearanceBlocks * minClearanceBlocks;
        for (BoundingBox3dc bb : carBoxes) {
            if (bb == null) {
                continue;
            }
            double dx = 0.0;
            if (chunkCenterX < bb.minX()) {
                dx = bb.minX() - chunkCenterX;
            } else if (chunkCenterX > bb.maxX()) {
                dx = chunkCenterX - bb.maxX();
            }
            double dz = 0.0;
            if (chunkCenterZ < bb.minZ()) {
                dz = bb.minZ() - chunkCenterZ;
            } else if (chunkCenterZ > bb.maxZ()) {
                dz = chunkCenterZ - bb.maxZ();
            }
            if ((dx * dx + dz * dz) < minClearSqr) {
                return false;
            }
        }
        return true;
    }

    private List<Long> collectForwardCorridorChunks(TrackCursor cursor, double maxDistance) {
        TrackGraph graph = cursor.graph();
        DirectedTrackEdge edge = cursor.noseEdge();
        if (graph == null || edge == null || cursor.isDerailed()) {
            return List.of();
        }

        // Preserve exact forward distance order while deduplicating chunks (turnout-aware via leadCarriage, B-19)
        Map<Long, Boolean> ordered = new LinkedHashMap<>();
        RailCarriage leadCarriage = cursor.leadCarriage();
        Set<TrackEdge> visitedEdges = new HashSet<>();
        double s = Math.max(0.0, Math.min(edge.length(), cursor.noseS()));
        double walked = 0.0;
        int edgeGuard = 0;

        while (walked <= maxDistance && edgeGuard++ < 512) {
            double len = edge.length();
            double local = s;
            while (local <= len && walked + (local - s) <= maxDistance) {
                Vec3 pos = edge.positionAtDistance(graph, local);
                long chunkLong = ChunkPos.asLong(Mth.floor(pos.x) >> 4, Mth.floor(pos.z) >> 4);
                ordered.putIfAbsent(chunkLong, Boolean.TRUE);
                if (local >= len) {
                    break;
                }
                local = Math.min(len, local + FORWARD_SAMPLE_STEP_BLOCKS);
            }
            walked += Math.max(0.0, len - s);
            if (walked >= maxDistance) {
                break;
            }
            if (!visitedEdges.add(edge.edge())) {
                break;
            }
            DirectedTrackEdge next = TrackCursor.findNextEdgeForConsist(graph, edge, leadCarriage);
            if (next == null) {
                break;
            }
            edge = next;
            s = 0.0;
        }
        return new ArrayList<>(ordered.keySet());
    }

    private double computeContinuousReadyDistance(
            ServerLevel level,
            ResourceKey<Level> dim,
            TrackCursor cursor,
            TrainPreloadState state,
            long currentTick,
            double maxDistance
    ) {
        if (cursor.isDerailed()) {
            return 0.0;
        }
        TrackGraph graph = cursor.graph();
        DirectedTrackEdge edge = cursor.noseEdge();
        if (graph == null || edge == null) {
            return 0.0;
        }

        int requiredDelayTicks = Phase0aConfig.colliderReadyDelayTicks();
        RailCarriage leadCarriage = cursor.leadCarriage();
        Set<TrackEdge> visitedEdges = new HashSet<>();
        double s = Math.max(0.0, Math.min(edge.length(), cursor.noseS()));
        double readyDist = 0.0;
        long lastCheckedChunk = Long.MIN_VALUE;
        boolean lastChunkReady = false;
        int edgeGuard = 0;

        while (readyDist < maxDistance && edgeGuard++ < 512) {
            double len = edge.length();
            double local = s;
            while (local <= len) {
                double candidateDist = readyDist + (local - s);
                if (candidateDist > maxDistance) {
                    return maxDistance;
                }
                Vec3 pos = edge.positionAtDistance(graph, local);
                long chunkLong = ChunkPos.asLong(Mth.floor(pos.x) >> 4, Mth.floor(pos.z) >> 4);
                if (chunkLong != lastCheckedChunk) {
                    lastCheckedChunk = chunkLong;
                    boolean permitted = state.tier1Chunks.contains(chunkLong)
                            || state.tier2StickyChunks.containsKey(chunkLong);
                    lastChunkReady = permitted && isChunkColliderReady(level, dim, chunkLong, currentTick, requiredDelayTicks);
                }
                if (!lastChunkReady) {
                    // Conservative boundary: return last verified distance strictly before unready chunk
                    return Math.max(0.0, candidateDist - READY_WALK_STEP_BLOCKS);
                }
                if (local >= len) {
                    break;
                }
                local = Math.min(len, local + READY_WALK_STEP_BLOCKS);
            }
            readyDist += Math.max(0.0, len - s);
            if (!visitedEdges.add(edge.edge())) {
                break;
            }
            DirectedTrackEdge next = TrackCursor.findNextEdgeForConsist(graph, edge, leadCarriage);
            if (next == null) {
                break;
            }
            edge = next;
            s = 0.0;
        }
        return Math.min(readyDist, maxDistance);
    }

    private void updateChunkReadinessTimer(ServerLevel level, ResourceKey<Level> dim, long chunkLong, long currentTick) {
        int cx = ChunkPos.getX(chunkLong);
        int cz = ChunkPos.getZ(chunkLong);
        boolean isFull = level.getChunkSource().getChunkNow(cx, cz) != null;
        boolean isTickingEnough = isFull && PhysicsChunkTicketManager.isChunkLoadedEnough(level, cx, cz);

        Long2LongOpenHashMap timers = chunkReadySinceTicks.computeIfAbsent(dim, k -> {
            Long2LongOpenHashMap m = new Long2LongOpenHashMap();
            m.defaultReturnValue(Long.MIN_VALUE);
            return m;
        });

        if (isTickingEnough) {
            if (timers.get(chunkLong) == Long.MIN_VALUE) {
                timers.put(chunkLong, currentTick);
            }
        } else {
            timers.remove(chunkLong);
        }
    }

    private boolean isChunkColliderReady(
            ServerLevel level,
            ResourceKey<Level> dim,
            long chunkLong,
            long currentTick,
            int requiredDelayTicks
    ) {
        int cx = ChunkPos.getX(chunkLong);
        int cz = ChunkPos.getZ(chunkLong);
        if (level.getChunkSource().getChunkNow(cx, cz) == null) {
            return false;
        }
        if (!PhysicsChunkTicketManager.isChunkLoadedEnough(level, cx, cz)) {
            return false;
        }
        Long2LongOpenHashMap timers = chunkReadySinceTicks.get(dim);
        if (timers == null) {
            return false;
        }
        long since = timers.get(chunkLong);
        if (since == Long.MIN_VALUE) {
            return false;
        }
        return (currentTick - since) >= requiredDelayTicks;
    }

    /**
     * Exact Chebyshev propagation radius of {@link ServerChunkCache#addRegionTicket} up to
     * {@link ChunkLevel#MAX_LEVEL}.
     *
     * <p>Ticket center level is {@code 33 - distance}; chunks remain loaded in {@code ChunkMap} while
     * {@code (33 - distance) + max(|dx|, |dz|) <= 33 + ChunkLevel.RADIUS_AROUND_FULL_CHUNK},
     * i.e. {@code max(|dx|, |dz|) <= distance + ChunkLevel.RADIUS_AROUND_FULL_CHUNK}.
     */
    public static int effectiveLoadedRadius(int ticketDistance) {
        return ticketDistance + ChunkLevel.RADIUS_AROUND_FULL_CHUNK;
    }

    private int countAdditionalEffectiveChunks(ResourceKey<Level> dim, int cx, int cz, int ticketDistance) {
        Long2IntOpenHashMap refCounts = effectiveLoadedRefCounts.get(dim);
        int radius = effectiveLoadedRadius(ticketDistance);
        if (refCounts == null || refCounts.isEmpty()) {
            int side = 2 * radius + 1;
            return side * side;
        }
        int added = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                long posLong = ChunkPos.asLong(cx + dx, cz + dz);
                if (refCounts.get(posLong) == 0) {
                    added++;
                }
            }
        }
        return added;
    }

    private void addRegionTicketAndAccount(
            ServerChunkCache chunkSource,
            ResourceKey<Level> dim,
            UUID trainId,
            int tier,
            int distance,
            long chunkLong
    ) {
        int cx = ChunkPos.getX(chunkLong);
        int cz = ChunkPos.getZ(chunkLong);
        chunkSource.addRegionTicket(HSR_CHUNK_TICKET, new ChunkPos(cx, cz), distance, new TrainTicketKey(trainId, tier));

        Long2IntOpenHashMap refCounts = effectiveLoadedRefCounts.computeIfAbsent(dim, k -> new Long2IntOpenHashMap());
        Long2IntOpenHashMap tierRefCounts = (tier == TIER_1_OCCUPANCY ? tier1EffectiveRefCounts : tier2EffectiveRefCounts)
                .computeIfAbsent(dim, k -> new Long2IntOpenHashMap());
        int radius = effectiveLoadedRadius(distance);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                long posLong = ChunkPos.asLong(cx + dx, cz + dz);
                refCounts.addTo(posLong, 1);
                tierRefCounts.addTo(posLong, 1);
            }
        }
    }

    private void removeRegionTicketAndAccount(
            ServerChunkCache chunkSource,
            ResourceKey<Level> dim,
            UUID trainId,
            int tier,
            int distance,
            long chunkLong
    ) {
        int cx = ChunkPos.getX(chunkLong);
        int cz = ChunkPos.getZ(chunkLong);
        chunkSource.removeRegionTicket(HSR_CHUNK_TICKET, new ChunkPos(cx, cz), distance, new TrainTicketKey(trainId, tier));
        decrementEffectiveCoverage(dim, tier, cx, cz, distance);
    }

    private void decrementEffectiveCoverage(ResourceKey<Level> dim, int tier, int cx, int cz, int distance) {
        Long2IntOpenHashMap effMap = effectiveLoadedRefCounts.get(dim);
        Long2LongOpenHashMap timers = chunkReadySinceTicks.get(dim);
        decrementCoverageMap(effMap, timers, cx, cz, distance);
        Map<ResourceKey<Level>, Long2IntOpenHashMap> tierMapHolder =
                (tier == TIER_1_OCCUPANCY ? tier1EffectiveRefCounts : tier2EffectiveRefCounts);
        Long2IntOpenHashMap tierMap = tierMapHolder.get(dim);
        decrementCoverageMap(tierMap, null, cx, cz, distance);

        // B-28: Reclaim empty per-dimension tracking maps once all tickets in this dimension are released
        if (effMap != null && effMap.isEmpty()) {
            effectiveLoadedRefCounts.remove(dim);
            if (timers != null && timers.isEmpty()) {
                chunkReadySinceTicks.remove(dim);
            }
            LongOpenHashSet knownGen = knownGeneratedChunksByDim.get(dim);
            if (knownGen != null && knownGen.size() > 4096) {
                knownGeneratedChunksByDim.remove(dim);
            }
        }
        if (tierMap != null && tierMap.isEmpty()) {
            tierMapHolder.remove(dim);
        }
    }

    private static void decrementCoverageMap(
            Long2IntOpenHashMap refCounts,
            @javax.annotation.Nullable Long2LongOpenHashMap readinessTimers,
            int cx,
            int cz,
            int distance
    ) {
        if (refCounts == null) {
            return;
        }
        int radius = effectiveLoadedRadius(distance);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                long posLong = ChunkPos.asLong(cx + dx, cz + dz);
                int prev = refCounts.get(posLong);
                if (prev <= 1) {
                    refCounts.remove(posLong);
                    if (readinessTimers != null) {
                        readinessTimers.remove(posLong);
                    }
                } else {
                    refCounts.put(posLong, prev - 1);
                }
            }
        }
    }

    private void releaseAllForTrain(ServerLevel level, TrainPreloadState state) {
        ServerChunkCache chunkSource = level.getChunkSource();
        ResourceKey<Level> dim = state.dimension;
        LongIterator t1 = state.tier1Chunks.iterator();
        while (t1.hasNext()) {
            long c = t1.nextLong();
            removeRegionTicketAndAccount(chunkSource, dim, state.trainId, TIER_1_OCCUPANCY, TIER_1_TICKET_DISTANCE, c);
        }
        state.tier1Chunks.clear();

        LongIterator t2 = state.tier2StickyChunks.keySet().iterator();
        while (t2.hasNext()) {
            long c = t2.nextLong();
            removeRegionTicketAndAccount(chunkSource, dim, state.trainId, TIER_2_PERMIT, TIER_2_TICKET_DISTANCE, c);
        }
        state.tier2StickyChunks.clear();
    }

    private void dropStateTrackingOnly(TrainPreloadState state) {
        ResourceKey<Level> dim = state.dimension;
        LongIterator t1 = state.tier1Chunks.iterator();
        while (t1.hasNext()) {
            long c = t1.nextLong();
            decrementEffectiveCoverage(dim, TIER_1_OCCUPANCY, ChunkPos.getX(c), ChunkPos.getZ(c), TIER_1_TICKET_DISTANCE);
        }
        state.tier1Chunks.clear();

        LongIterator t2 = state.tier2StickyChunks.keySet().iterator();
        while (t2.hasNext()) {
            long c = t2.nextLong();
            decrementEffectiveCoverage(dim, TIER_2_PERMIT, ChunkPos.getX(c), ChunkPos.getZ(c), TIER_2_TICKET_DISTANCE);
        }
        state.tier2StickyChunks.clear();
    }
}
