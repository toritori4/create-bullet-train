package com.example.bullettrain.control;

import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import com.example.bullettrain.rollingstock.TractionMotorBlockEntity;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.TrainConsist;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import com.lycoris.loconautics.trainphysics.station.ConsistNose;
import com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Vector3d;

/**
 * Immutable per-tick snapshot of a coupled Loconautics consist discovered strictly via verified public APIs:
 * {@link TrainConsist#orderedChainThisTick(ServerLevel, UUID)}, {@link ConsistNose#of(SableTrain)},
 * {@link SableTrainRegistry#bySubLevel(UUID)}, {@link GhostWheelBodies#wheelBodiesOf(UUID)}, and
 * {@link SubLevelBlocks#blockEntities(dev.ryanhcode.sable.sublevel.SubLevel)} (Phase 1 Probe Report §1.2,
 * Phase 3 Stage 3A Probe Report §1.2).
 *
 * <p>Performs O(1) reference-cached auto-detection of physical {@code bullet_train:traction_motor}
 * ({@link TractionMotorBlockEntity}) and {@code bullet_train:pantograph} / {@code bullet_train:bogey_pantograph}
 * ({@link PantographBlockEntity}) blocks with zero chunk scans during motion, automatically selecting
 * {@link PropulsionMode#ELECTRIFIED_EMU} ({@code totalTractionMotors >= 1}) vs
 * {@link PropulsionMode#NON_ELECTRIFIED} ({@code totalTractionMotors == 0}).
 */
public record TrainConsistSnapshot(
        UUID consistId,
        ResourceKey<Level> dimension,
        List<CarSnapshot> cars,
        List<CarSnapshot> canonicalCars,
        double totalMass,
        double consistLengthBlocks,
        boolean anyDerailed,
        boolean allRailed,
        boolean controlLinkIntact,
        List<BoundingBox3dc> allCarWorldBoxes,
        List<Integer> pantographCanonicalIndices,
        int busTieCouplerIndex,
        String topologyFingerprint,
        PropulsionMode propulsionMode,
        int totalTractionMotors,
        int totalPantographs,
        int motorCarCount,
        int trailerCarCount,
        boolean virtualEquipmentActive
) {

    public enum PropulsionMode {
        NON_ELECTRIFIED,
        ELECTRIFIED_EMU;

        public String wireName() {
            return name();
        }
    }

    /**
     * Optional debug-only virtual equipment override for regression testing on unequipped legacy consists.
     * Physical block auto-detection is strictly authoritative whenever no override is registered.
     */
    public record VirtualEquipmentOverride(
            List<Integer> motorCanonicalIndices,
            List<Integer> pantoCanonicalIndices
    ) {
    }

    private record CachedCarEquipment(
            List<BlockEntity> beListRef,
            int motorCount,
            int pantographCount,
            List<PantographBlockEntity> pantographBes,
            float motorOffsetX,
            float motorOffsetY,
            float motorOffsetZ
    ) {
        static final CachedCarEquipment EMPTY = new CachedCarEquipment(List.of(), 0, 0, List.of(), 0.0f, 0.0f, 0.0f);
    }

    private static final Map<UUID, CachedCarEquipment> CAR_EQUIPMENT_CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, VirtualEquipmentOverride> VIRTUAL_OVERRIDES = new ConcurrentHashMap<>();
    private static final AtomicLong EQUIPMENT_SCAN_COUNT = new AtomicLong(0L);

    public TrainConsistSnapshot(
            UUID consistId,
            ResourceKey<Level> dimension,
            List<CarSnapshot> cars,
            List<CarSnapshot> canonicalCars,
            double totalMass,
            double consistLengthBlocks,
            boolean anyDerailed,
            boolean allRailed,
            boolean controlLinkIntact,
            List<BoundingBox3dc> allCarWorldBoxes,
            List<Integer> pantographCanonicalIndices,
            int busTieCouplerIndex,
            String topologyFingerprint
    ) {
        this(
                consistId,
                dimension,
                cars,
                canonicalCars,
                totalMass,
                consistLengthBlocks,
                anyDerailed,
                allRailed,
                controlLinkIntact,
                allCarWorldBoxes,
                pantographCanonicalIndices,
                busTieCouplerIndex,
                topologyFingerprint,
                PropulsionMode.ELECTRIFIED_EMU,
                Math.max(1, canonicalCars.size()),
                pantographCanonicalIndices.size(),
                canonicalCars.size(),
                0,
                true
        );
    }

    public record CarSnapshot(
            int travelOrderIndex,
            int canonicalIndex,
            UUID trainId,
            UUID subLevelId,
            int runtimeId,
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            double totalCarMass,
            boolean railed,
            boolean hasPantograph,
            @Nullable BoundingBox3dc worldBox,
            List<UUID> wheelSubLevelIds,
            int motorCount,
            int pantographCount,
            int manualRaisedPantographCount,
            @Nullable BlockPos primaryPantoPos,
            float motorOffsetX,
            float motorOffsetY,
            float motorOffsetZ
    ) {
        public CarSnapshot(
                int travelOrderIndex,
                int canonicalIndex,
                UUID trainId,
                UUID subLevelId,
                int runtimeId,
                SableTrain train,
                @Nullable ServerSubLevel subLevel,
                double totalCarMass,
                boolean railed,
                boolean hasPantograph,
                @Nullable BoundingBox3dc worldBox,
                List<UUID> wheelSubLevelIds
        ) {
            this(
                    travelOrderIndex,
                    canonicalIndex,
                    trainId,
                    subLevelId,
                    runtimeId,
                    train,
                    subLevel,
                    totalCarMass,
                    railed,
                    hasPantograph,
                    worldBox,
                    wheelSubLevelIds,
                    1,
                    hasPantograph ? 1 : 0,
                    hasPantograph ? 1 : 0,
                    null,
                    0.0f,
                    0.0f,
                    0.0f
            );
        }

        public boolean hasTractionMotor() {
            return motorCount > 0;
        }

        public boolean hasManualRaisedPantograph() {
            return manualRaisedPantographCount > 0;
        }
    }

    public static void setVirtualEquipmentOverride(UUID consistId, @Nullable VirtualEquipmentOverride override) {
        if (override == null) {
            VIRTUAL_OVERRIDES.remove(consistId);
        } else {
            VIRTUAL_OVERRIDES.put(consistId, override);
        }
    }

    @Nullable
    public static VirtualEquipmentOverride getVirtualEquipmentOverride(UUID consistId) {
        return VIRTUAL_OVERRIDES.get(consistId);
    }

    public static void clearEquipmentCaches() {
        CAR_EQUIPMENT_CACHE.clear();
        VIRTUAL_OVERRIDES.clear();
    }

    public static void invalidateCarEquipmentCache(UUID subLevelId) {
        if (subLevelId != null) {
            CAR_EQUIPMENT_CACHE.remove(subLevelId);
        }
    }

    public static long getEquipmentScanCount() {
        return EQUIPMENT_SCAN_COUNT.get();
    }

    public static void resetEquipmentScanCount() {
        EQUIPMENT_SCAN_COUNT.set(0L);
    }

    public CarSnapshot leadCar() {
        return cars.get(0);
    }

    public CarSnapshot tailCar() {
        return cars.get(cars.size() - 1);
    }

    public int carCount() {
        return cars.size();
    }

    public boolean isMultiCar() {
        return cars.size() > 1;
    }

    public boolean isElectrifiedEmu() {
        return propulsionMode == PropulsionMode.ELECTRIFIED_EMU;
    }

    public boolean isNonElectrified() {
        return propulsionMode == PropulsionMode.NON_ELECTRIFIED;
    }

    public List<UUID> allTrainIds() {
        List<UUID> ids = new ArrayList<>(canonicalCars.size());
        for (CarSnapshot car : canonicalCars) {
            ids.add(car.trainId());
        }
        return ids;
    }

    public List<UUID> travelOrderTrainIds() {
        List<UUID> ids = new ArrayList<>(cars.size());
        for (CarSnapshot car : cars) {
            ids.add(car.trainId());
        }
        return ids;
    }

    @Nullable
    public CarSnapshot findCarBySubLevelId(UUID subLevelId) {
        for (CarSnapshot car : canonicalCars) {
            if (car.subLevelId().equals(subLevelId)) {
                return car;
            }
        }
        return null;
    }

    /**
     * Discovers all non-ghost coupled consists in {@code level} for the current tick without duplicating
     * individual carriages.
     */
    public static List<TrainConsistSnapshot> discoverConsists(
            ServerLevel level,
            @Nullable ServerSubLevelContainer container,
            Map<UUID, Vector3d> preferredTravelDirs
    ) {
        return discoverConsists(level, container, preferredTravelDirs, Map.of());
    }

    public static List<TrainConsistSnapshot> discoverConsists(
            ServerLevel level,
            @Nullable ServerSubLevelContainer container,
            Map<UUID, Vector3d> preferredTravelDirs,
            Map<UUID, UUID> previousLeadTrainIds
    ) {
        List<SableTrain> candidates = new ArrayList<>();
        for (SableTrain t : SableTrainRegistry.all()) {
            if (t.level() == level && !t.isGhost() && t.car() != null && t.car().subLevelId() != null) {
                candidates.add(t);
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        candidates.sort(Comparator.comparing(SableTrain::id));

        Set<UUID> visitedSubLevels = new HashSet<>();
        List<TrainConsistSnapshot> consists = new ArrayList<>();

        for (SableTrain seed : candidates) {
            UUID seedSubId = seed.car().subLevelId();
            if (visitedSubLevels.contains(seedSubId)) {
                continue;
            }

            List<UUID> rawChain = TrainConsist.orderedChainThisTick(level, seedSubId);
            List<UUID> memberSubIds = new ArrayList<>();
            if (rawChain != null && !rawChain.isEmpty()) {
                for (UUID subId : rawChain) {
                    if (subId != null && !memberSubIds.contains(subId)) {
                        SableTrain member = SableTrainRegistry.bySubLevel(subId);
                        if (member != null && member.level() == level && !member.isGhost()) {
                            memberSubIds.add(subId);
                        }
                    }
                }
            }
            if (!memberSubIds.contains(seedSubId)) {
                memberSubIds.add(0, seedSubId);
            }

            Set<UUID> connected = TrainConsist.connectedThisTick(level, seedSubId);
            if (connected != null && connected.size() > memberSubIds.size()) {
                List<UUID> extras = new ArrayList<>();
                for (UUID subId : connected) {
                    if (subId != null && !memberSubIds.contains(subId)) {
                        SableTrain member = SableTrainRegistry.bySubLevel(subId);
                        if (member != null && member.level() == level && !member.isGhost()) {
                            extras.add(subId);
                        }
                    }
                }
                extras.sort(Comparator.naturalOrder());
                memberSubIds.addAll(extras);
            }

            visitedSubLevels.addAll(memberSubIds);

            TrainConsistSnapshot snapshot = buildConsistSnapshot(
                    level, container, memberSubIds, preferredTravelDirs, previousLeadTrainIds
            );
            if (snapshot != null) {
                consists.add(snapshot);
            }
        }

        consists.sort(Comparator.comparing(TrainConsistSnapshot::consistId));
        return consists;
    }

    /**
     * O(1) reference-cached per-car scan of {@link TractionMotorBlockEntity} and {@link PantographBlockEntity}
     * via Loconautics {@link SubLevelBlocks#blockEntities(dev.ryanhcode.sable.sublevel.SubLevel)}.
     * Because Loconautics returns the exact same unmodifiable {@link List} instance until a BlockEntity is added
     * or removed, moving consists perform strictly 1 pointer comparison and 0 full scans.
     */
    private static CachedCarEquipment resolveCarEquipment(@Nullable ServerSubLevel sub) {
        if (sub == null || sub.isRemoved()) {
            return CachedCarEquipment.EMPTY;
        }
        UUID subId = sub.getUniqueId();
        List<BlockEntity> allBes = SubLevelBlocks.blockEntities(sub);
        CachedCarEquipment cached = CAR_EQUIPMENT_CACHE.get(subId);
        if (cached != null && cached.beListRef == allBes) {
            return cached;
        }
        EQUIPMENT_SCAN_COUNT.incrementAndGet();

        int motors = 0;
        int pantos = 0;
        List<PantographBlockEntity> pantoBes = new ArrayList<>(2);
        double sumMx = 0.0;
        double sumMy = 0.0;
        double sumMz = 0.0;
        BoundingBox3ic plotBb = sub.getPlot().getBoundingBox();
        BlockPos center = sub.getPlot().getCenterBlock();
        net.minecraft.world.level.Level subLevelWorld = sub.getLevel();

        for (BlockEntity be : allBes) {
            if (be == null || be.isRemoved()) {
                continue;
            }
            BlockPos bp = be.getBlockPos();
            // Strictly clip to this SubLevel's plot bounding box (neighboring Sable plots can share a chunk)
            if (bp.getX() < plotBb.minX() || bp.getX() > plotBb.maxX()
                    || bp.getY() < plotBb.minY() || bp.getY() > plotBb.maxY()
                    || bp.getZ() < plotBb.minZ() || bp.getZ() > plotBb.maxZ()) {
                continue;
            }
            if (be instanceof TractionMotorBlockEntity) {
                // Stage 3D-2 Pre-Polish §1.1 (Option A): Only traction motors directly adjacent along a bogey's
                // longitudinal axis (matching Loconautics BearingAxleValidity) are active for M-car propulsion.
                if (!TractionMotorAdjacency.isAdjacentMotorValid(subLevelWorld, bp)) {
                    continue;
                }
                motors++;
                sumMx += (bp.getX() + 0.5) - center.getX();
                sumMy += (bp.getY() + 0.5) - center.getY();
                sumMz += (bp.getZ() + 0.5) - center.getZ();
            } else if (be instanceof PantographBlockEntity pbe) {
                pantos++;
                pantoBes.add(pbe);
            }
        }

        float offX = motors > 0 ? (float) (sumMx / motors) : 0.0f;
        float offY = motors > 0 ? (float) (sumMy / motors) : 0.0f;
        float offZ = motors > 0 ? (float) (sumMz / motors) : 0.0f;

        CachedCarEquipment fresh = new CachedCarEquipment(
                allBes, motors, pantos, List.copyOf(pantoBes), offX, offY, offZ
        );
        CAR_EQUIPMENT_CACHE.put(subId, fresh);
        return fresh;
    }

    @Nullable
    private static TrainConsistSnapshot buildConsistSnapshot(
            ServerLevel level,
            @Nullable ServerSubLevelContainer container,
            List<UUID> chainSubIds,
            Map<UUID, Vector3d> preferredTravelDirs,
            Map<UUID, UUID> previousLeadTrainIds
    ) {
        List<SableTrain> chainTrains = new ArrayList<>(chainSubIds.size());
        for (UUID subId : chainSubIds) {
            SableTrain t = SableTrainRegistry.bySubLevel(subId);
            if (t != null && !t.isGhost()) {
                chainTrains.add(t);
            }
        }
        if (chainTrains.isEmpty()) {
            return null;
        }

        UUID consistId = chainTrains.get(0).id();
        for (SableTrain t : chainTrains) {
            if (t.id().compareTo(consistId) < 0) {
                consistId = t.id();
            }
        }

        List<SableTrain> canonicalOrder = new ArrayList<>(chainTrains);
        if (canonicalOrder.size() > 1
                && canonicalOrder.get(0).id().compareTo(canonicalOrder.get(canonicalOrder.size() - 1).id()) > 0) {
            Collections.reverse(canonicalOrder);
        }

        List<SableTrain> travelOrder = orientFrontToRear(
                container, canonicalOrder, consistId, preferredTravelDirs, previousLeadTrainIds
        );

        int carCount = canonicalOrder.size();
        int busTieIndex = Phase1Config.resolveBusTieCouplerIndex(carCount);

        ServerSubLevel[] canonicalSubs = new ServerSubLevel[carCount];
        CachedCarEquipment[] physEquip = new CachedCarEquipment[carCount];
        int physTotalMotors = 0;
        int physTotalPantos = 0;
        for (int cIdx = 0; cIdx < carCount; cIdx++) {
            SableTrain carTrain = canonicalOrder.get(cIdx);
            ServerSubLevel sub = container != null ? TrainPhysicsBridge.resolveSubLevel(container, carTrain) : null;
            canonicalSubs[cIdx] = sub;
            CachedCarEquipment eq = resolveCarEquipment(sub);
            physEquip[cIdx] = eq;
            physTotalMotors += eq.motorCount();
            physTotalPantos += eq.pantographCount();
        }

        // Resolve authoritative motor & pantograph counts per canonical car
        int[] carMotorCounts = new int[carCount];
        int[] carPantoCounts = new int[carCount];
        boolean virtualEquipmentActive = false;

        VirtualEquipmentOverride virt = VIRTUAL_OVERRIDES.get(consistId);
        if (virt != null) {
            virtualEquipmentActive = true;
            for (int mIdx : virt.motorCanonicalIndices()) {
                if (mIdx >= 0 && mIdx < carCount) {
                    carMotorCounts[mIdx]++;
                }
            }
            for (int pIdx : virt.pantoCanonicalIndices()) {
                if (pIdx >= 0 && pIdx < carCount) {
                    carPantoCounts[pIdx]++;
                }
            }
        } else if (!Phase3Config.enabled()
                || (Phase3Config.allowVirtualLegacyEmuFallback() && physTotalMotors == 0 && physTotalPantos == 0)) {
            virtualEquipmentActive = true;
            List<Integer> legacyPantos = Phase1Config.resolvePantographCarIndices(carCount);
            for (int pIdx : legacyPantos) {
                if (pIdx >= 0 && pIdx < carCount) {
                    carPantoCounts[pIdx] = 1;
                }
            }
            if (carCount >= 6) {
                // Default legacy 4M2T on Cars 2, 3, 4, 5 (0-based 1, 2, 3, 4)
                carMotorCounts[1] = 1;
                carMotorCounts[2] = 1;
                carMotorCounts[3] = 1;
                carMotorCounts[4] = 1;
            } else {
                for (int cIdx = 0; cIdx < carCount; cIdx++) {
                    carMotorCounts[cIdx] = 1;
                }
            }
        } else {
            // Stage 3A default: strictly physical block auto-detection
            for (int cIdx = 0; cIdx < carCount; cIdx++) {
                carMotorCounts[cIdx] = physEquip[cIdx].motorCount();
                carPantoCounts[cIdx] = physEquip[cIdx].pantographCount();
            }
        }

        List<Integer> pantoCanonicalIndices = new ArrayList<>();
        int totalTractionMotors = 0;
        int totalPantographs = 0;
        int motorCarCount = 0;
        for (int cIdx = 0; cIdx < carCount; cIdx++) {
            totalTractionMotors += carMotorCounts[cIdx];
            totalPantographs += carPantoCounts[cIdx];
            if (carMotorCounts[cIdx] > 0) {
                motorCarCount++;
            }
            if (carPantoCounts[cIdx] > 0) {
                pantoCanonicalIndices.add(cIdx);
            }
        }
        int trailerCarCount = carCount - motorCarCount;
        PropulsionMode propulsionMode = totalTractionMotors > 0
                ? PropulsionMode.ELECTRIFIED_EMU
                : PropulsionMode.NON_ELECTRIFIED;

        CarSnapshot[] byCanonicalIdx = new CarSnapshot[carCount];
        double totalMass = 0.0;
        boolean anyDerailed = false;
        boolean allRailed = true;
        List<BoundingBox3dc> allBoxes = new ArrayList<>(carCount);
        StringBuilder fpBuilder = new StringBuilder();
        fpBuilder.append(level.dimension().location()).append('|');

        for (int cIdx = 0; cIdx < carCount; cIdx++) {
            SableTrain carTrain = canonicalOrder.get(cIdx);
            UUID subId = carTrain.car().subLevelId();
            ServerSubLevel sub = canonicalSubs[cIdx];
            int runtimeId = sub != null ? sub.getRuntimeId() : -1;
            double carMass = TrainPhysicsBridge.resolveTotalTrainMass(container, sub);
            boolean railed = !carTrain.isDerailed() && !carTrain.isTrackless();
            BoundingBox3dc worldBox = (sub != null && !sub.isRemoved()) ? sub.boundingBox() : null;
            List<UUID> wheelIds = GhostWheelBodies.wheelBodiesOf(subId);
            if (wheelIds == null) {
                wheelIds = List.of();
            } else {
                wheelIds = List.copyOf(wheelIds);
            }

            totalMass += carMass;
            if (!railed) {
                anyDerailed = true;
                allRailed = false;
            }
            if (worldBox != null) {
                allBoxes.add(worldBox);
            }

            int mCnt = carMotorCounts[cIdx];
            int pCnt = carPantoCounts[cIdx];
            if (cIdx > 0) {
                fpBuilder.append("->");
            }
            fpBuilder.append(carTrain.id())
                    .append(':').append(subId)
                    .append(':').append(runtimeId)
                    .append(":m").append(mCnt)
                    .append(":p").append(pCnt);

            CachedCarEquipment eq = physEquip[cIdx];
            int manualRaisedCnt;
            BlockPos primaryPantoPos = null;
            if (virtualEquipmentActive) {
                manualRaisedCnt = pCnt;
            } else {
                manualRaisedCnt = 0;
                for (PantographBlockEntity pbe : eq.pantographBes()) {
                    if (pbe != null && !pbe.isRemoved()) {
                        if (primaryPantoPos == null) {
                            primaryPantoPos = pbe.getBlockPos();
                        }
                        if (pbe.isManualRaised()) {
                            if (manualRaisedCnt == 0) {
                                primaryPantoPos = pbe.getBlockPos();
                            }
                            manualRaisedCnt++;
                        }
                    }
                }
            }
            byCanonicalIdx[cIdx] = new CarSnapshot(
                    cIdx,
                    cIdx,
                    carTrain.id(),
                    subId,
                    runtimeId,
                    carTrain,
                    sub,
                    carMass,
                    railed,
                    pCnt > 0,
                    worldBox,
                    wheelIds,
                    mCnt,
                    pCnt,
                    manualRaisedCnt,
                    primaryPantoPos,
                    eq.motorOffsetX(),
                    eq.motorOffsetY(),
                    eq.motorOffsetZ()
            );
        }

        boolean reversedRelativeToCanonical = carCount > 1 && !travelOrder.get(0).id().equals(canonicalOrder.get(0).id());
        List<CarSnapshot> canonicalSnapshots = new ArrayList<>(carCount);
        List<CarSnapshot> travelSnapshots = new ArrayList<>(carCount);

        for (int cIdx = 0; cIdx < carCount; cIdx++) {
            int tIdx = reversedRelativeToCanonical ? (carCount - 1 - cIdx) : cIdx;
            CarSnapshot base = byCanonicalIdx[cIdx];
            CarSnapshot updated = new CarSnapshot(
                    tIdx,
                    base.canonicalIndex(),
                    base.trainId(),
                    base.subLevelId(),
                    base.runtimeId(),
                    base.train(),
                    base.subLevel(),
                    base.totalCarMass(),
                    base.railed(),
                    base.hasPantograph(),
                    base.worldBox(),
                    base.wheelSubLevelIds(),
                    base.motorCount(),
                    base.pantographCount(),
                    base.manualRaisedPantographCount(),
                    base.primaryPantoPos(),
                    base.motorOffsetX(),
                    base.motorOffsetY(),
                    base.motorOffsetZ()
            );
            byCanonicalIdx[cIdx] = updated;
            canonicalSnapshots.add(updated);
        }

        if (reversedRelativeToCanonical) {
            for (int cIdx = carCount - 1; cIdx >= 0; cIdx--) {
                travelSnapshots.add(byCanonicalIdx[cIdx]);
            }
        } else {
            travelSnapshots.addAll(canonicalSnapshots);
        }

        double consistLength = estimateConsistLength(travelSnapshots);

        return new TrainConsistSnapshot(
                consistId,
                level.dimension(),
                Collections.unmodifiableList(travelSnapshots),
                Collections.unmodifiableList(canonicalSnapshots),
                Math.max(1.0, totalMass),
                consistLength,
                anyDerailed,
                allRailed,
                true,
                Collections.unmodifiableList(allBoxes),
                Collections.unmodifiableList(pantoCanonicalIndices),
                busTieIndex,
                fpBuilder.toString(),
                propulsionMode,
                totalTractionMotors,
                totalPantographs,
                motorCarCount,
                trailerCarCount,
                virtualEquipmentActive
        );
    }

    private static List<SableTrain> orientFrontToRear(
            @Nullable ServerSubLevelContainer container,
            List<SableTrain> canonicalOrder,
            UUID consistId,
            Map<UUID, Vector3d> preferredTravelDirs,
            Map<UUID, UUID> previousLeadTrainIds
    ) {
        int n = canonicalOrder.size();
        if (n <= 1) {
            return canonicalOrder;
        }
        SableTrain endA = canonicalOrder.get(0);
        SableTrain adjA = canonicalOrder.get(1);
        SableTrain endB = canonicalOrder.get(n - 1);
        SableTrain adjB = canonicalOrder.get(n - 2);

        if (container != null) {
            ServerSubLevel subA = TrainPhysicsBridge.resolveSubLevel(container, endA);
            ServerSubLevel subAdjA = TrainPhysicsBridge.resolveSubLevel(container, adjA);
            ServerSubLevel subB = TrainPhysicsBridge.resolveSubLevel(container, endB);
            ServerSubLevel subAdjB = TrainPhysicsBridge.resolveSubLevel(container, adjB);
            if (subA != null && subAdjA != null && subB != null && subAdjB != null) {
                Vector3d outA = new Vector3d(subA.logicalPose().position()).sub(subAdjA.logicalPose().position());
                Vector3d outB = new Vector3d(subB.logicalPose().position()).sub(subAdjB.logicalPose().position());
                double lenSqA = outA.lengthSquared();
                double lenSqB = outB.lengthSquared();
                if (lenSqA > 1.0e-6 && lenSqB > 1.0e-6) {
                    outA.div(Math.sqrt(lenSqA));
                    outB.div(Math.sqrt(lenSqB));

                    // 1) Live end-car velocity projected onto outward local chain vectors (immune to 90-180 deg U-turns).
                    //    Leading car moves OUTWARD (+v along out), trailing car moves INWARD (-v along out).
                    double velOutA = computeEndOutwardSpeedBps(endA, subA, outA);
                    double velOutB = computeEndOutwardSpeedBps(endB, subB, outB);
                    double velDiff = velOutA - velOutB;
                    if (Math.abs(velDiff) > 0.15) {
                        if (velDiff > 0.0) {
                            return canonicalOrder;
                        }
                        List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                        Collections.reverse(rev);
                        return rev;
                    }

                    // 2) Standstill / very-low-speed: compare local end vectors against preferredTravelDir.
                    //    On symmetric 180 deg U-turns where outA ~ outB (|dotA - dotB| <= 0.35), fall through to prevLeadId.
                    Vector3d prefDir = preferredTravelDirs.get(consistId);
                    if (prefDir != null && prefDir.lengthSquared() > 1.0e-6) {
                        Vector3d prefNorm = new Vector3d(prefDir).normalize();
                        double dotA = outA.dot(prefNorm);
                        double dotB = outB.dot(prefNorm);
                        if (Math.abs(dotA - dotB) > 0.35) {
                            if (dotA > dotB) {
                                return canonicalOrder;
                            }
                            List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                            Collections.reverse(rev);
                            return rev;
                        }
                    }
                }
            }
        }

        // 3) Preserve previous lead car across standstill on symmetric U-turns
        UUID prevLeadId = previousLeadTrainIds != null ? previousLeadTrainIds.get(consistId) : null;
        if (prevLeadId != null) {
            if (prevLeadId.equals(endA.id())) {
                return canonicalOrder;
            }
            if (prevLeadId.equals(endB.id())) {
                List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                Collections.reverse(rev);
                return rev;
            }
        }

        try {
            ConsistNose.Nose nose = ConsistNose.of(endA);
            if (nose != null && nose.car() != null) {
                UUID noseId = nose.car().id();
                if (noseId.equals(endB.id())) {
                    List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                    Collections.reverse(rev);
                    return rev;
                }
                if (noseId.equals(endA.id())) {
                    return canonicalOrder;
                }
            }
        } catch (Exception | LinkageError ignored) {
        }

        if (container != null && TrainPhysicsBridge.hasLiveCarriage(endA)) {
            Vector3d tan = SableTrainDriver.railTangent(endA.car());
            ServerSubLevel subA = TrainPhysicsBridge.resolveSubLevel(container, endA);
            ServerSubLevel subAdjA = TrainPhysicsBridge.resolveSubLevel(container, adjA);
            if (tan != null && tan.lengthSquared() > 1.0e-6 && subA != null && subAdjA != null) {
                Vector3d posA = subA.logicalPose().position();
                Vector3d posAdjA = subAdjA.logicalPose().position();
                double dot = (posA.x - posAdjA.x) * tan.x + (posA.z - posAdjA.z) * tan.z;
                if (dot < 0.0) {
                    List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                    Collections.reverse(rev);
                    return rev;
                }
            }
        }
        return canonicalOrder;
    }

    private static double computeEndOutwardSpeedBps(SableTrain train, ServerSubLevel sub, Vector3d outwardUnit) {
        dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle handle =
                dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle.of(sub);
        if (handle == null) {
            return 0.0;
        }
        Vector3d bodyVel = handle.getLinearVelocity(new Vector3d());
        Vector3d railVel = TrainPhysicsBridge.hasLiveCarriage(train)
                ? SableTrainDriver.railVelocityUnder(sub, train.car())
                : new Vector3d();
        return bodyVel.sub(railVel).dot(outwardUnit);
    }

    private static double estimateConsistLength(List<CarSnapshot> travelSnapshots) {
        if (travelSnapshots.isEmpty()) {
            return 0.0;
        }
        CarSnapshot first = travelSnapshots.get(0);
        CarSnapshot last = travelSnapshots.get(travelSnapshots.size() - 1);
        if (travelSnapshots.size() == 1) {
            BoundingBox3dc bb = first.worldBox();
            if (bb == null) {
                return 0.0;
            }
            return Math.max(bb.maxX() - bb.minX(), bb.maxZ() - bb.minZ());
        }
        if (first.subLevel() != null && last.subLevel() != null) {
            Vector3d pFirst = first.subLevel().logicalPose().position();
            Vector3d pLast = last.subLevel().logicalPose().position();
            double centerDist = pFirst.distance(pLast);
            double endPad = 0.0;
            if (first.worldBox() != null) {
                endPad += 0.5 * Math.max(first.worldBox().maxX() - first.worldBox().minX(), first.worldBox().maxZ() - first.worldBox().minZ());
            }
            if (last.worldBox() != null) {
                endPad += 0.5 * Math.max(last.worldBox().maxX() - last.worldBox().minX(), last.worldBox().maxZ() - last.worldBox().minZ());
            }
            return centerDist + endPad;
        }
        return 0.0;
    }

    /**
     * Compact M/T formation label (e.g. {@code "4M2T"}, {@code "2M4T"}, {@code "0M6T"}).
     */
    public String mtFormationLabel() {
        return String.format(Locale.ROOT, "%dM%dT", motorCarCount, trailerCarCount);
    }
}
