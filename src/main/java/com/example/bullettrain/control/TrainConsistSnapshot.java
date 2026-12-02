package com.example.bullettrain.control;

import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase1Config;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.TrainConsist;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import com.lycoris.loconautics.trainphysics.state.SableTrainRegistry;
import com.lycoris.loconautics.trainphysics.station.ConsistNose;
import com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;

/**
 * Immutable per-tick snapshot of a coupled Loconautics consist discovered strictly via verified public APIs:
 * {@link TrainConsist#orderedChainThisTick(ServerLevel, UUID)}, {@link ConsistNose#of(SableTrain)},
 * {@link SableTrainRegistry#bySubLevel(UUID)}, and {@link GhostWheelBodies#wheelBodiesOf(UUID)}
 * (Phase 1 Probe Report §1.2).
 *
 * <p>Provides TWO consistent views:
 * <ul>
 *   <li>{@link #cars()}: strictly ordered Front (lead car, index {@code 0}) -&gt; Rear (tail car, index {@code N-1})
 *       along the active travel direction.</li>
 *   <li>{@link #canonicalCars()}: direction-invariant physical chain order ({@code first.trainId <= last.trainId})
 *       used for stable topology fingerprinting, pantograph car assignment (Car 2 / Car 5), and {@code HvBusCoupler}
 *       indexing without spurious generation bumps on standstill direction reversal.</li>
 * </ul>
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
        String topologyFingerprint
) {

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
            List<UUID> wheelSubLevelIds
    ) {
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

    public List<UUID> allTrainIds() {
        List<UUID> ids = new ArrayList<>(canonicalCars.size());
        for (CarSnapshot car : canonicalCars) {
            ids.add(car.trainId());
        }
        return ids;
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
        List<SableTrain> candidates = new ArrayList<>();
        for (SableTrain t : SableTrainRegistry.all()) {
            if (t.level() == level && !t.isGhost() && t.car() != null && t.car().subLevelId() != null) {
                candidates.add(t);
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        // Deterministic iteration order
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

            // Also absorb any coupled cars missed if branching occurred in orderedChain (defensive)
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

            TrainConsistSnapshot snapshot = buildConsistSnapshot(level, container, memberSubIds, preferredTravelDirs);
            if (snapshot != null) {
                consists.add(snapshot);
            }
        }

        consists.sort(Comparator.comparing(TrainConsistSnapshot::consistId));
        return consists;
    }

    @Nullable
    private static TrainConsistSnapshot buildConsistSnapshot(
            ServerLevel level,
            @Nullable ServerSubLevelContainer container,
            List<UUID> chainSubIds,
            Map<UUID, Vector3d> preferredTravelDirs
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

        // 1. Canonical consistId: smallest trainId in the consist (equals train.id() for single-car trains -> 100% Phase 0A/0B compatible)
        UUID consistId = chainTrains.get(0).id();
        for (SableTrain t : chainTrains) {
            if (t.id().compareTo(consistId) < 0) {
                consistId = t.id();
            }
        }

        // 2. Canonical direction-invariant physical order: orient chain so first.id() <= last.id()
        List<SableTrain> canonicalOrder = new ArrayList<>(chainTrains);
        if (canonicalOrder.size() > 1
                && canonicalOrder.get(0).id().compareTo(canonicalOrder.get(canonicalOrder.size() - 1).id()) > 0) {
            Collections.reverse(canonicalOrder);
        }

        // 3. Travel order (Front -> Rear) using ConsistNose.of + preferredTravelDir tie-breaker
        List<SableTrain> travelOrder = orientFrontToRear(container, canonicalOrder, consistId, preferredTravelDirs);

        int carCount = canonicalOrder.size();
        List<Integer> pantoCanonicalIndices = Phase1Config.resolvePantographCarIndices(carCount);
        Set<Integer> pantoSet = new HashSet<>(pantoCanonicalIndices);
        int busTieIndex = Phase1Config.resolveBusTieCouplerIndex(carCount);

        // Build canonical CarSnapshots first so both lists share identical per-car metadata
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
            ServerSubLevel sub = container != null ? TrainPhysicsBridge.resolveSubLevel(container, carTrain) : null;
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

            if (cIdx > 0) {
                fpBuilder.append("->");
            }
            fpBuilder.append(carTrain.id()).append(':').append(subId).append(':').append(runtimeId);

            // Temporary travelOrderIndex; populated right below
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
                    pantoSet.contains(cIdx),
                    worldBox,
                    wheelIds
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
                    base.wheelSubLevelIds()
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
                true, // Physically coupled chain has intact control/safety communication link
                Collections.unmodifiableList(allBoxes),
                Collections.unmodifiableList(pantoCanonicalIndices),
                busTieIndex,
                fpBuilder.toString()
        );
    }

    private static List<SableTrain> orientFrontToRear(
            @Nullable ServerSubLevelContainer container,
            List<SableTrain> canonicalOrder,
            UUID consistId,
            Map<UUID, Vector3d> preferredTravelDirs
    ) {
        int n = canonicalOrder.size();
        if (n <= 1) {
            return canonicalOrder;
        }
        SableTrain endA = canonicalOrder.get(0);
        SableTrain endB = canonicalOrder.get(n - 1);

        // 1. Prefer explicit preferredTravelDir (e.g. set by active cursor velocity or /btdebug flip_direction)
        Vector3d prefDir = preferredTravelDirs.get(consistId);
        if (prefDir != null && prefDir.lengthSquared() > 1.0e-6 && container != null) {
            ServerSubLevel subA = TrainPhysicsBridge.resolveSubLevel(container, endA);
            ServerSubLevel subB = TrainPhysicsBridge.resolveSubLevel(container, endB);
            if (subA != null && subB != null) {
                Vector3d posA = subA.logicalPose().position();
                Vector3d posB = subB.logicalPose().position();
                double dot = (posA.x - posB.x) * prefDir.x
                        + (posA.y - posB.y) * prefDir.y
                        + (posA.z - posB.z) * prefDir.z;
                if (Math.abs(dot) > 0.5) {
                    if (dot > 0.0) {
                        return canonicalOrder;
                    }
                    List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                    Collections.reverse(rev);
                    return rev;
                }
            }
        }

        // 2. Otherwise consult Loconautics ConsistNose.of(seed)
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
        } catch (Throwable ignored) {
            // Defensive fallback if ConsistNose cannot resolve on partially initialized cars
        }

        // 3. Final tie-break: align with endA's rail tangent (+1 direction)
        if (container != null && endA.car() != null) {
            Vector3d tan = SableTrainDriver.railTangent(endA.car());
            ServerSubLevel subA = TrainPhysicsBridge.resolveSubLevel(container, endA);
            ServerSubLevel subB = TrainPhysicsBridge.resolveSubLevel(container, endB);
            if (tan != null && tan.lengthSquared() > 1.0e-6 && subA != null && subB != null) {
                Vector3d posA = subA.logicalPose().position();
                Vector3d posB = subB.logicalPose().position();
                double dot = (posA.x - posB.x) * tan.x + (posA.z - posB.z) * tan.z;
                if (dot < 0.0) {
                    List<SableTrain> rev = new ArrayList<>(canonicalOrder);
                    Collections.reverse(rev);
                    return rev;
                }
            }
        }
        return canonicalOrder;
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
}
