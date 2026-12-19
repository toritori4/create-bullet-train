package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.config.Phase0bConfig;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.george_vi.electroenergetics.simulation.infrastructure.CatenaryConnectionData;
import com.george_vi.electroenergetics.simulation.infrastructure.ConnectionEntry;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.lycoris.loconautics.trainphysics.SableTrain;
import com.lycoris.loconautics.trainphysics.rail.RailCarriage;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackGraph;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * 3D line-segment sweep catenary sensor immune to CEE Issue #278 (Phase 0B §3.2 &amp; probe report §5.3).
 *
 * <p>Avoids CEE's {@code CatenaryModule} bugs (6-face-only section search missing 20 diagonal/edge sections,
 * and negative-axis sign-inversion bug on WEST/DOWN/NORTH boundaries) by enumerating ALL integer
 * {@link SectionPos} overlapped by the inflated sweep AABB from {@code P_{t-1}} to {@code P_t}.
 *
 * <p>Strict current-position energization rule (Spec v1.2 §3.2): the 3D sweep is used ONLY for candidate
 * extraction; actual contact is evaluated strictly at current-tick position {@code P_t} so a wire crossed
 * mid-tick is never falsely latched into the next tick.
 */
public final class SweepPantographSensor {

    public record ContactSample(
            Vec3 pantoPos,
            boolean hasContact,
            @Nullable InWorldNodeConnection span,
            float spanParamT,
            String feederId,
            int sweepSectionCount,
            int sweepCandidateCount,
            Set<String> contactingFeederIds,
            double wireWorldY,
            double railRefY
    ) {
        public static ContactSample disconnected(Vec3 pos, int sections, int candidates) {
            return new ContactSample(
                    pos,
                    false,
                    null,
                    0.0f,
                    FeederTopologyIndex.FEEDER_NONE,
                    sections,
                    candidates,
                    Set.of(),
                    Double.NaN,
                    pos.y - Phase0bConfig.pantoHeightAboveRailM()
            );
        }
    }

    private final Map<UUID, Vec3> previousPantoPositions = new HashMap<>();

    /**
     * Computes the pantograph collector head world coordinate {@code P_t} from the horizontal bogey/carriage
     * reference frame (Spec v1.2 §4.3) and evaluates catenary contact strictly at {@code P_t}.
     */
    public ContactSample sense(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            InfrastructureSavedData sd,
            FeederTopologyIndex feederIndex,
            @Nullable String preferredFeederId,
            boolean isRailed
    ) {
        return sense(train, subLevel, null, sd, feederIndex, preferredFeederId, isRailed);
    }

    /**
     * Evaluates catenary contact at the real roof pantograph block position {@code pantoLocalPos}
     * (when present in the carriage {@link ServerSubLevel}) projected onto the unrolled horizontal
     * reference frame, falling back to the bogey midpoint for virtual/legacy consists.
     */
    public ContactSample sense(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            @Nullable BlockPos pantoLocalPos,
            InfrastructureSavedData sd,
            FeederTopologyIndex feederIndex,
            @Nullable String preferredFeederId,
            boolean isRailed
    ) {
        Vec3 currPos = computePantographWorldPos(train, subLevel, pantoLocalPos);
        double railRefY = computeRailReferenceY(train, subLevel, currPos);
        UUID trainId = train.id();
        Vec3 prevPos = previousPantoPositions.put(trainId, currPos);
        if (prevPos == null) {
            prevPos = currPos;
        }

        if (!isRailed || sd == null || sd.wireSimulationState == null) {
            return ContactSample.disconnected(currPos, 0, 0);
        }

        double halfWidth = Phase0bConfig.pantoShoeHalfWidthM();
        double verticalReach = Phase0bConfig.pantoVerticalReachM();

        // 1. Enumerate ALL SectionPos intersected by the inflated 3D sweep AABB (P_{t-1} -> P_t),
        //    covering all 26 diagonal/edge/face neighbors and any fast 75 b/s traversal (3.75 b/tick).
        double minX = Math.min(prevPos.x, currPos.x) - halfWidth;
        double maxX = Math.max(prevPos.x, currPos.x) + halfWidth;
        double minY = Math.min(prevPos.y, currPos.y) - verticalReach;
        double maxY = Math.max(prevPos.y, currPos.y) + verticalReach;
        double minZ = Math.min(prevPos.z, currPos.z) - halfWidth;
        double maxZ = Math.max(prevPos.z, currPos.z) + halfWidth;

        int minSx = Mth.floor(minX) >> 4;
        int maxSx = Mth.floor(maxX) >> 4;
        int minSy = Mth.floor(minY) >> 4;
        int maxSy = Mth.floor(maxY) >> 4;
        int minSz = Mth.floor(minZ) >> 4;
        int maxSz = Mth.floor(maxZ) >> 4;

        Map<InWorldNodeConnection, ConnectionEntry> candidates = new LinkedHashMap<>();
        int sectionCount = 0;

        for (int sx = minSx; sx <= maxSx; sx++) {
            for (int sy = minSy; sy <= maxSy; sy++) {
                for (int sz = minSz; sz <= maxSz; sz++) {
                    sectionCount++;
                    long secLong = SectionPos.asLong(sx, sy, sz);
                    sd.wireSimulationState.getConnectionsInSection(secLong, (conn, entry) -> {
                        if (isCatenaryEntry(entry)) {
                            candidates.putIfAbsent(conn, entry);
                        }
                    });
                }
            }
        }

        if (candidates.isEmpty()) {
            return ContactSample.disconnected(currPos, sectionCount, 0);
        }

        // 2. Strictly evaluate contact at CURRENT tick coordinate P_t ONLY (no sweep latching!).
        double halfWidthSqr = halfWidth * halfWidth;
        InWorldNodeConnection bestSpan = null;
        float bestT = 0.5f;
        String bestFeeder = FeederTopologyIndex.FEEDER_NONE;
        double bestWireY = Double.NaN;
        double bestScore = Double.POSITIVE_INFINITY;
        Set<String> contactingFeeders = new HashSet<>();

        for (Map.Entry<InWorldNodeConnection, ConnectionEntry> item : candidates.entrySet()) {
            InWorldNodeConnection conn = item.getKey();
            ConnectionEntry entry = item.getValue();
            if (conn == null || entry == null || entry.pos1 == null || entry.pos2 == null) {
                continue;
            }

            Vec3 a = entry.pos1;
            Vec3 b = entry.pos2;
            double abX = b.x - a.x;
            double abY = b.y - a.y;
            double abZ = b.z - a.z;
            double abLenSqr = abX * abX + abY * abY + abZ * abZ;
            double t;
            if (abLenSqr <= 1.0e-9) {
                t = 0.5;
            } else {
                double apX = currPos.x - a.x;
                double apY = currPos.y - a.y;
                double apZ = currPos.z - a.z;
                t = Mth.clamp((apX * abX + apY * abY + apZ * abZ) / abLenSqr, 0.0, 1.0);
            }

            double qx = a.x + abX * t;
            double qy = a.y + abY * t;
            double qz = a.z + abZ * t;

            double dx = currPos.x - qx;
            double dy = Math.abs(currPos.y - qy);
            double dz = currPos.z - qz;
            double horizSqr = dx * dx + dz * dz;

            if (horizSqr > halfWidthSqr || dy > verticalReach) {
                continue;
            }

            String feederId = feederIndex.resolveFeederId(sd, conn);
            contactingFeeders.add(feederId);

            // Prefer exact geometric proximity, with a small tie-break favoring the currently active feeder
            // (smooth same-feeder Make-Before-Break) and interior span points over pole endpoints.
            double distSqr = horizSqr + dy * dy;
            double endpointPenalty = (t < 0.01 || t > 0.99) ? 0.02 : 0.0;
            double feederTieBreak = (preferredFeederId != null && preferredFeederId.equals(feederId)) ? -0.05 : 0.0;
            double score = distSqr + endpointPenalty + feederTieBreak;

            if (score < bestScore) {
                bestScore = score;
                bestSpan = conn;
                bestT = (float) t;
                bestFeeder = feederId;
                bestWireY = qy;
            }
        }

        if (bestSpan == null) {
            return ContactSample.disconnected(currPos, sectionCount, candidates.size());
        }

        return new ContactSample(
                currPos,
                true,
                bestSpan,
                bestT,
                bestFeeder,
                sectionCount,
                candidates.size(),
                Collections.unmodifiableSet(contactingFeeders),
                bestWireY,
                railRefY
        );
    }

    public void removeTrain(UUID trainId) {
        previousPantoPositions.remove(trainId);
    }

    public void clearAll() {
        previousPantoPositions.clear();
    }

    private static boolean isCatenaryEntry(@Nullable ConnectionEntry entry) {
        if (entry == null) {
            return false;
        }
        return entry.isCatenary || (entry.wireData instanceof CatenaryConnectionData);
    }

    /**
     * Computes horizontal-reference pantograph collector world position {@code P_t}.
     * When a physical roof {@code pantograph} / {@code bogey_pantograph} {@code pantoLocalPos} is present,
     * its exact horizontal (X, Z) roof position in {@code subLevel.logicalPose()} is used so freely placed
     * roof pantographs track curves/air-sections accurately while remaining immune to visual carbody roll.
     */
    private static Vec3 computePantographWorldPos(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            @Nullable BlockPos pantoLocalPos
    ) {
        double heightOffset = Phase0bConfig.pantoHeightAboveRailM();
        Vec3 bogeyRef = computeBogeyMidpointOnRail(train, subLevel);

        if (pantoLocalPos != null && subLevel != null && !subLevel.isRemoved()) {
            Vector3d worldPantoBase = subLevel.logicalPose().transformPosition(
                    new Vector3d(
                            pantoLocalPos.getX() + 0.5,
                            pantoLocalPos.getY(),
                            pantoLocalPos.getZ() + 0.5
                    )
            );
            if (Double.isFinite(worldPantoBase.x)
                    && Double.isFinite(worldPantoBase.y)
                    && Double.isFinite(worldPantoBase.z)) {
                double railY = bogeyRef != null ? bogeyRef.y : (worldPantoBase.y - 3.0);
                // Center vertical sensing on the 2-link IK stroke midpoint (base + 1.75 b), supporting both
                // low flat-deck test cars (railY + heightOffset) and tall/double-decker roofs under +8.03..+10.38 b wires.
                double headY = Math.max(railY + heightOffset, worldPantoBase.y + 1.75);
                return new Vec3(worldPantoBase.x, headY, worldPantoBase.z);
            }
        }

        if (bogeyRef != null) {
            return new Vec3(bogeyRef.x, bogeyRef.y + heightOffset, bogeyRef.z);
        }
        return Vec3.ZERO;
    }

    private static double computeRailReferenceY(
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            Vec3 fallbackCurrPos
    ) {
        Vec3 bogeyRef = computeBogeyMidpointOnRail(train, subLevel);
        return bogeyRef != null ? bogeyRef.y : (fallbackCurrPos.y - Phase0bConfig.pantoHeightAboveRailM());
    }

    @Nullable
    private static Vec3 computeBogeyMidpointOnRail(SableTrain train, @Nullable ServerSubLevel subLevel) {
        SableTrain.Car car = train.car();
        if (car != null && car.carriage() != null) {
            RailCarriage carriage = car.carriage();
            TrackGraph graph = carriage.graph();
            if (graph != null && carriage.edgesValid()) {
                TravellingPoint lead = carriage.leading();
                TravellingPoint trail = carriage.trailing();
                boolean leadOk = lead != null && lead.edge != null;
                boolean trailOk = trail != null && trail.edge != null;
                if (leadOk && trailOk) {
                    Vec3 pLead = lead.getPosition(graph);
                    Vec3 pTrail = trail.getPosition(graph);
                    return new Vec3(
                            0.5 * (pLead.x + pTrail.x),
                            0.5 * (pLead.y + pTrail.y),
                            0.5 * (pLead.z + pTrail.z)
                    );
                }
                if (leadOk) {
                    return lead.getPosition(graph);
                }
            }
            Vector3d center = carriage.center();
            if (center != null && Double.isFinite(center.x) && Double.isFinite(center.y) && Double.isFinite(center.z)) {
                return new Vec3(center.x, center.y, center.z);
            }
        }
        if (subLevel != null && !subLevel.isRemoved()) {
            Vector3d pos = subLevel.logicalPose().position();
            return new Vec3(pos.x, pos.y, pos.z);
        }
        return null;
    }
}
