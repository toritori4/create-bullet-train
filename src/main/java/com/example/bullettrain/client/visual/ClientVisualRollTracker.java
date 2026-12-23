package com.example.bullettrain.client.visual;

import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.lycoris.loconautics.trainphysics.visual.BogeyWheelAnimator;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlockEntity;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Client-side per-frame snapshot of the exact world-space visual roll and rail-head pivot applied to each
 * {@code ClientSubLevel} by {@code ClientSubLevelVisualRollMixin}.
 *
 * <p>Also holds the O(1) reference-cached rail-head pivot lookup (strictly clipped to each sublevel's plot AABB)
 * so {@code ClientSubLevelVisualRollMixin} stays free of inner classes or Mixin-injected helper records.
 */
public final class ClientVisualRollTracker {

    /**
     * Vertical offset from Create/Loconautics bogey block bottom ({@code trackY + 1}) down to the
     * {@code CantTrackGeometry} canted rail-head centerline ({@code trackY + 0.1875}).
     */
    public static final double BOGEY_TO_RAIL_HEAD_Y = -0.8125;

    private record PivotCache(List<BlockEntity> beListRef, Vector3d pivotLocal) {
    }

    public static final class AppliedRoll {
        public final Quaterniond baseOrientation = new Quaterniond();
        public final Quaterniond worldRoll = new Quaterniond();
        public final Vector3d pivotLocal = new Vector3d();
        public boolean hasPivotLocal;
        public float totalRollRad;
        public float cantRad;
        public float tiltRad;
        public float innerRailLift;
        public float worldFwdX = 1.0f;
        public float worldFwdZ = 0.0f;

        public void set(
                Quaterniondc baseOrient,
                Quaterniondc rollQuat,
                @Nullable Vector3dc pivotLocal,
                float totalRollRad,
                float cantRad,
                float tiltRad,
                float liftY,
                float fwdX,
                float fwdZ
        ) {
            this.baseOrientation.set(baseOrient);
            this.worldRoll.set(rollQuat);
            if (pivotLocal != null) {
                this.pivotLocal.set(pivotLocal);
                this.hasPivotLocal = true;
            } else {
                this.hasPivotLocal = false;
            }
            this.totalRollRad = totalRollRad;
            this.cantRad = cantRad;
            this.tiltRad = tiltRad;
            this.innerRailLift = liftY;
            this.worldFwdX = fwdX;
            this.worldFwdZ = fwdZ;
        }
    }

    private static final Map<UUID, AppliedRoll> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<UUID, PivotCache> PIVOT_CACHE = new ConcurrentHashMap<>();

    private ClientVisualRollTracker() {
    }

    /**
     * Resolves the plot-local rail-head centerline beneath {@code self}'s bogeys in O(1) amortized time
     * (reference-cached against {@link SubLevelBlocks#blockEntities}, strictly clipped to the plot AABB).
     */
    public static Vector3d resolveRailHeadPivotLocal(ClientSubLevel self, Pose3dc renderPose) {
        UUID subId = self.getUniqueId();
        List<BlockEntity> allBes = SubLevelBlocks.blockEntities(self);
        PivotCache cached = PIVOT_CACHE.get(subId);
        if (cached != null && cached.beListRef == allBes) {
            return cached.pivotLocal;
        }

        BoundingBox3ic plotBb = self.getPlot().getBoundingBox();
        double sumX = 0.0;
        double minBogeyY = Double.POSITIVE_INFINITY;
        double sumZ = 0.0;
        int count = 0;

        // Primary: Loconautics' own cached bogey list for this ClientSubLevel
        List<AbstractBogeyBlockEntity> locBogeys = BogeyWheelAnimator.bogeysOf(self);
        if (locBogeys != null && !locBogeys.isEmpty()) {
            for (AbstractBogeyBlockEntity bogey : locBogeys) {
                if (bogey == null || bogey.isRemoved()) {
                    continue;
                }
                BlockPos bp = bogey.getBlockPos();
                if (bp.getX() < plotBb.minX() || bp.getX() > plotBb.maxX()
                        || bp.getY() < plotBb.minY() || bp.getY() > plotBb.maxY()
                        || bp.getZ() < plotBb.minZ() || bp.getZ() > plotBb.maxZ()) {
                    continue;
                }
                sumX += bp.getX() + 0.5;
                minBogeyY = Math.min(minBogeyY, bp.getY());
                sumZ += bp.getZ() + 0.5;
                count++;
            }
        }

        // Fallback (first frame before BogeyWheelAnimator populates): scan plot-clipped BE list once
        if (count == 0 && allBes != null) {
            for (BlockEntity be : allBes) {
                if (!(be instanceof AbstractBogeyBlockEntity) || be.isRemoved()) {
                    continue;
                }
                BlockPos bp = be.getBlockPos();
                if (bp.getX() < plotBb.minX() || bp.getX() > plotBb.maxX()
                        || bp.getY() < plotBb.minY() || bp.getY() > plotBb.maxY()
                        || bp.getZ() < plotBb.minZ() || bp.getZ() > plotBb.maxZ()) {
                    continue;
                }
                sumX += bp.getX() + 0.5;
                minBogeyY = Math.min(minBogeyY, bp.getY());
                sumZ += bp.getZ() + 0.5;
                count++;
            }
        }

        if (count > 0) {
            Vector3d resolved = new Vector3d(
                    sumX / count,
                    minBogeyY + BOGEY_TO_RAIL_HEAD_Y,
                    sumZ / count
            );
            PIVOT_CACHE.put(subId, new PivotCache(allBes, resolved));
            return resolved;
        }

        var rp = renderPose.rotationPoint();
        return new Vector3d(rp.x(), rp.y() - 1.5, rp.z());
    }

    public static void record(
            UUID subLevelId,
            Quaterniondc baseOrient,
            Quaterniondc rollQuat,
            @Nullable Vector3dc pivotLocal,
            float totalRollRad,
            float cantRad,
            float tiltRad,
            float liftY,
            float fwdX,
            float fwdZ
    ) {
        ACTIVE.computeIfAbsent(subLevelId, k -> new AppliedRoll())
                .set(baseOrient, rollQuat, pivotLocal, totalRollRad, cantRad, tiltRad, liftY, fwdX, fwdZ);
    }

    @Nullable
    public static AppliedRoll get(UUID subLevelId) {
        return ACTIVE.get(subLevelId);
    }

    public static void remove(UUID subLevelId) {
        if (subLevelId != null) {
            ACTIVE.remove(subLevelId);
            PIVOT_CACHE.remove(subLevelId);
        }
    }

    public static void clear() {
        ACTIVE.clear();
        PIVOT_CACHE.clear();
    }
}
