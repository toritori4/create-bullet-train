package com.example.bullettrain.network;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * Side-safe client-side interpolation cache for per-carriage visual roll (cant + tilt), inner-rail lift,
 * pantograph state, and future VVVF audio linkage fields received via {@link SyncCarriageVisualPayload}.
 *
 * <p>Read by the client-only {@code ClientSubLevelVisualRollMixin} and {@code BogeyPantographVisual}
 * without ever mutating {@code BlockState} or Sable {@code logicalPose()}.
 */
public final class ClientCarriageVisualCache {

    public static final class CarriageVisualState {
        public float prevCantRad;
        public float cantRad;
        public float prevTiltRad;
        public float tiltRad;
        public float prevInnerRailLift;
        public float innerRailLift;
        public float worldFwdX = 1.0f;
        public float worldFwdZ = 0.0f;
        public float speedBps;
        public boolean pantoRaised;
        public boolean hvEnergized;
        public boolean huntingActive;
        public float huntingPhaseRad;
        public float huntingAmplitudeRad;
        public float vvvfNotch;
        public float tractionRatio;
        public float regenRatio;
        public boolean inTunnel;
        public float tunnelPressureNorm;
        public String soundProfile = "vvvf_sic_hsr";
        public int vvvfRecordRunNo;
        public boolean hasTractionMotor;
        public boolean unitEnergized;
        public float motorOffsetX;
        public float motorOffsetY;
        public float motorOffsetZ;
        public boolean physicalRollApplied;
        public float prevPantoExtension = 1.0f;
        public float pantoExtension = 1.0f;
        public float prevPantoWireWorldY = Float.NaN;
        public float pantoWireWorldY = Float.NaN;
        public long lastUpdateTick;
        public long lastAppliedClientTick = -1L;
        public int missingSubLevelTicks;
        public boolean initialized;

        public float interpolatedCantRad(float partialTick) {
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevCantRad, cantRad);
        }

        public float interpolatedTiltRad(float partialTick) {
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevTiltRad, tiltRad);
        }

        public float interpolatedTotalRollRad(float partialTick) {
            float base = interpolatedCantRad(partialTick) + interpolatedTiltRad(partialTick);
            if (huntingActive && huntingAmplitudeRad > 1.0e-5f) {
                base += huntingAmplitudeRad * Mth.sin(huntingPhaseRad + partialTick * 1.4f);
            }
            return base;
        }

        public float interpolatedInnerRailLift(float partialTick) {
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevInnerRailLift, innerRailLift);
        }

        public float interpolatedPantoExtension(float partialTick) {
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevPantoExtension, pantoExtension);
        }

        public float interpolatedPantoWireWorldY(float partialTick) {
            if (!Float.isFinite(pantoWireWorldY)) {
                return Float.NaN;
            }
            if (!Float.isFinite(prevPantoWireWorldY)) {
                return pantoWireWorldY;
            }
            return Mth.lerp(Mth.clamp(partialTick, 0.0f, 1.0f), prevPantoWireWorldY, pantoWireWorldY);
        }
    }

    private static final Map<UUID, CarriageVisualState> BY_SUBLEVEL = new ConcurrentHashMap<>();
    private static long clientTickCounter = 0L;

    private ClientCarriageVisualCache() {
    }

    public static void apply(SyncCarriageVisualPayload payload) {
        CarriageVisualState state = BY_SUBLEVEL.computeIfAbsent(payload.subLevelId(), k -> new CarriageVisualState());
        if (!state.initialized) {
            state.prevCantRad = payload.cantRad();
            state.prevTiltRad = payload.tiltRad();
            state.prevInnerRailLift = payload.innerRailLift();
            state.prevPantoExtension = payload.pantoExtension();
            state.prevPantoWireWorldY = payload.pantoWireWorldY();
            state.initialized = true;
        } else {
            state.prevCantRad = state.cantRad;
            state.prevTiltRad = state.tiltRad;
            state.prevInnerRailLift = state.innerRailLift;
            state.prevPantoExtension = state.pantoExtension;
            state.prevPantoWireWorldY = state.pantoWireWorldY;
        }
        state.cantRad = payload.cantRad();
        state.tiltRad = payload.tiltRad();
        state.innerRailLift = payload.innerRailLift();
        float fx = payload.worldFwdX();
        float fz = payload.worldFwdZ();
        float lenSq = fx * fx + fz * fz;
        if (lenSq > 1.0e-6f) {
            float inv = (float) (1.0 / Math.sqrt(lenSq));
            state.worldFwdX = fx * inv;
            state.worldFwdZ = fz * inv;
        }
        state.speedBps = payload.speedBps();
        state.pantoRaised = payload.pantoRaised();
        state.hvEnergized = payload.hvEnergized();
        state.huntingActive = payload.huntingActive();
        state.huntingAmplitudeRad = payload.huntingActive() ? Math.min(0.035f, Math.max(0.008f, (payload.speedBps() - 55.0f) * 0.004f)) : 0.0f;
        state.vvvfNotch = payload.vvvfNotch();
        state.tractionRatio = payload.tractionRatio();
        state.regenRatio = payload.regenRatio();
        state.inTunnel = payload.inTunnel();
        state.tunnelPressureNorm = payload.tunnelPressureNorm();
        state.soundProfile = payload.soundProfile() != null ? payload.soundProfile() : "vvvf_sic_hsr";
        state.vvvfRecordRunNo = payload.vvvfRecordRunNo();
        state.hasTractionMotor = payload.hasTractionMotor();
        state.unitEnergized = payload.unitEnergized();
        state.motorOffsetX = payload.motorOffsetX();
        state.motorOffsetY = payload.motorOffsetY();
        state.motorOffsetZ = payload.motorOffsetZ();
        state.physicalRollApplied = payload.physicalRollApplied();
        state.pantoExtension = Mth.clamp(payload.pantoExtension(), 0.0f, 1.0f);
        state.pantoWireWorldY = payload.pantoWireWorldY();
        state.lastUpdateTick = payload.serverTick();
        state.lastAppliedClientTick = clientTickCounter;
        state.missingSubLevelTicks = 0;
    }

    /**
     * Advances client-tick interpolation baselines ({@code prev = curr} on silent ticks) and 20 Hz
     * hunting phase so sparse differential packets never produce 20 Hz sawtooth jitter (B-17).
     */
    public static void tickClient() {
        clientTickCounter++;
        for (CarriageVisualState state : BY_SUBLEVEL.values()) {
            if (!state.initialized) {
                continue;
            }
            if (state.lastAppliedClientTick < clientTickCounter - 1L) {
                state.prevCantRad = state.cantRad;
                state.prevTiltRad = state.tiltRad;
                state.prevInnerRailLift = state.innerRailLift;
                state.prevPantoExtension = state.pantoExtension;
                state.prevPantoWireWorldY = state.pantoWireWorldY;
            }
            if (state.huntingActive) {
                state.huntingPhaseRad = (state.huntingPhaseRad + 1.4f) % (Mth.TWO_PI * 16.0f);
            }
        }
    }

    public static Map<UUID, CarriageVisualState> allEntries() {
        return BY_SUBLEVEL;
    }

    @Nullable
    public static CarriageVisualState get(UUID subLevelId) {
        return BY_SUBLEVEL.get(subLevelId);
    }

    public static void remove(UUID subLevelId) {
        BY_SUBLEVEL.remove(subLevelId);
    }

    public static void clear() {
        BY_SUBLEVEL.clear();
        clientTickCounter = 0L;
    }
}
