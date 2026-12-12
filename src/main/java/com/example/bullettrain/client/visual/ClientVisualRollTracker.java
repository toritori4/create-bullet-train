package com.example.bullettrain.client.visual;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;

/**
 * Client-side per-frame snapshot of the exact world-space visual roll applied to each {@code ClientSubLevel}
 * by {@code ClientSubLevelVisualRollMixin}.
 *
 * <p>Consumed by {@link BogeyPantographVisual} to apply the exact inverse counter-rotation so bogey-linked
 * roof pantographs remain strictly horizontal and centered over the catenary wire even under full cant + tilt.
 */
public final class ClientVisualRollTracker {

    public static final class AppliedRoll {
        public final Quaterniond baseOrientation = new Quaterniond();
        public final Quaterniond worldRoll = new Quaterniond();
        public float totalRollRad;
        public float cantRad;
        public float tiltRad;
        public float innerRailLift;
        public float worldFwdX = 1.0f;
        public float worldFwdZ = 0.0f;

        public void set(
                Quaterniondc baseOrient,
                Quaterniondc rollQuat,
                float totalRollRad,
                float cantRad,
                float tiltRad,
                float liftY,
                float fwdX,
                float fwdZ
        ) {
            this.baseOrientation.set(baseOrient);
            this.worldRoll.set(rollQuat);
            this.totalRollRad = totalRollRad;
            this.cantRad = cantRad;
            this.tiltRad = tiltRad;
            this.innerRailLift = liftY;
            this.worldFwdX = fwdX;
            this.worldFwdZ = fwdZ;
        }
    }

    private static final Map<UUID, AppliedRoll> ACTIVE = new ConcurrentHashMap<>();

    private ClientVisualRollTracker() {
    }

    public static void record(
            UUID subLevelId,
            Quaterniondc baseOrient,
            Quaterniondc rollQuat,
            float totalRollRad,
            float cantRad,
            float tiltRad,
            float liftY,
            float fwdX,
            float fwdZ
    ) {
        ACTIVE.computeIfAbsent(subLevelId, k -> new AppliedRoll())
                .set(baseOrient, rollQuat, totalRollRad, cantRad, tiltRad, liftY, fwdX, fwdZ);
    }

    @Nullable
    public static AppliedRoll get(UUID subLevelId) {
        return ACTIVE.get(subLevelId);
    }

    public static void clear() {
        ACTIVE.clear();
    }
}
