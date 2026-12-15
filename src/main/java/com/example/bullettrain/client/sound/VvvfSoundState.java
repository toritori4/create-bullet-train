package com.example.bullettrain.client.sound;

import net.minecraft.util.Mth;

/**
 * Pure deterministic 4-Layer VVVF Client Sound State Machine (Spec v1.2 §4.7; Phase 2 {@code 2B-T3};
 * Phase 3 Stage 3A §1.4 M-car-only spatial gating {@code 3A-T3}).
 *
 * <p>Strictly obeys OpenAL {@code SoundEngine#calculatePitch} bounds ({@code [0.55f, 1.95f]} inside
 * {@code [0.5f, 2.0f]}) via multi-band crossfading so no layer ever clips at pitch boundaries:
 * <ol>
 *   <li><b>Layer 1 — Inverter Magnetostrictive Tone (M-Car + Energized + Traction/Regen ONLY):</b> 3-band
 *       crossfade ({@code ASYNC -> SYNC_MULTI -> ONE_PULSE}). Strictly {@code 0.0f} on T-cars, non-electrified
 *       cars, coasting, CEE disconnect, dead-section, or unit tie-open isolation.</li>
 *   <li><b>Layer 2 — Traction Motor &amp; Gear Whine (M-Car ONLY, speed &gt;= 0.5 b/s including coasting):</b>
 *       2-band crossfade ({@code GEAR_LOW -> GEAR_HIGH}); strictly {@code 0.0f} on T-cars and non-electrified cars.</li>
 *   <li><b>Layer 3 — Line-Loss / Breaker Transient &amp; Re-Excitation Ramp (M-Car ONLY):</b> edge-triggered on
 *       {@code unitEnergized} falling/rising transitions.</li>
 *   <li><b>Layer 4 — Split Underfloor Blower (M-Car + Energized ONLY) vs High-Speed Aero Wind (&gt; 55 b/s)
 *       &amp; Tunnel Rumble (ALL carriages: M-cars, T-cars, and non-electrified cars).</b></li>
 * </ol>
 */
public final class VvvfSoundState {

    public enum InverterMode {
        OFF("OFF"),
        ASYNC("ASYNC"),
        SYNC_MULTI("SYNC_MULTI"),
        ONE_PULSE("ONE_PULSE");

        private final String wireName;

        InverterMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public record FrameOutput(
            String soundProfileId,
            InverterMode inverterMode,
            float inverterTotalVol,
            float inverterPrimaryPitch,
            float asyncVol,
            float asyncPitch,
            float syncVol,
            float syncPitch,
            float onePulseVol,
            float onePulsePitch,
            float gearTotalVol,
            float gearEffectivePitch,
            float gearLowVol,
            float gearLowPitch,
            float gearHighVol,
            float gearHighPitch,
            float blowerVol,
            float blowerPitch,
            float aeroVol,
            float aeroPitch,
            float blowerAeroVol,
            float blowerAeroPitch,
            float tunnelVol,
            float tunnelPitch,
            boolean disconnectTransient,
            float reEnergizeRamp
    ) {
    }

    private static final float MIN_PITCH = 0.55f;
    private static final float MAX_PITCH = 1.95f;
    private static final int RE_ENERGIZE_RAMP_TICKS = 6;
    private static final int DISCONNECT_TRANSIENT_TICKS = 4;

    private boolean prevEnergized;
    private boolean initialized;
    private int reEnergizeCountdown;
    private int disconnectCountdown;
    private float smoothedTunnelMix;

    /**
     * Backward-compatible Phase 2B tick entrypoint (assumes M-car).
     */
    public FrameOutput tick(
            VvvfSoundProfile profile,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean hvEnergized,
            boolean inTunnel,
            float tunnelPressureNorm
    ) {
        return tick(profile, speedBps, tractionRatio, regenRatio, true, hvEnergized, inTunnel, tunnelPressureNorm);
    }

    /**
     * Stage 3A per-carriage tick separating M-car motor/inverter/gear/blower layers from universal
     * aero-wind &amp; tunnel-rumble layers.
     */
    public FrameOutput tick(
            VvvfSoundProfile profile,
            float speedBps,
            float tractionRatio,
            float regenRatio,
            boolean hasTractionMotor,
            boolean unitEnergized,
            boolean inTunnel,
            float tunnelPressureNorm
    ) {
        float v = Math.max(0.0f, speedBps);
        float tract = Mth.clamp(tractionRatio, 0.0f, 1.0f);
        float regen = Mth.clamp(regenRatio, 0.0f, 1.0f);
        float powerRatio = Math.max(tract, regen);
        boolean effectiveEnergized = hasTractionMotor && unitEnergized;
        boolean inverterActive = effectiveEnergized && powerRatio > 0.01f;

        // Layer 3: Edge detection on M-car unit energization transitions
        if (!hasTractionMotor) {
            prevEnergized = false;
            initialized = false;
            reEnergizeCountdown = 0;
            disconnectCountdown = 0;
        } else if (!initialized) {
            prevEnergized = effectiveEnergized;
            initialized = true;
        } else {
            if (prevEnergized && !effectiveEnergized) {
                disconnectCountdown = DISCONNECT_TRANSIENT_TICKS;
                reEnergizeCountdown = 0;
            } else if (!prevEnergized && effectiveEnergized) {
                reEnergizeCountdown = RE_ENERGIZE_RAMP_TICKS;
                disconnectCountdown = 0;
            }
            prevEnergized = effectiveEnergized;
        }

        boolean disconnectTransient = hasTractionMotor && disconnectCountdown > 0;
        if (disconnectCountdown > 0) {
            disconnectCountdown--;
        }

        float reEnergizeRamp = 1.0f;
        if (hasTractionMotor && reEnergizeCountdown > 0) {
            reEnergizeRamp = Mth.clamp(
                    1.0f - ((float) reEnergizeCountdown / (float) RE_ENERGIZE_RAMP_TICKS),
                    0.15f,
                    1.0f
            );
            reEnergizeCountdown--;
        }

        // ---------------------------------------------------------------------
        // Layer 1: VVVF Inverter (M-car + energized + traction/regen ONLY!)
        // ---------------------------------------------------------------------
        InverterMode mode = InverterMode.OFF;
        float asyncVol = 0.0f;
        float syncVol = 0.0f;
        float onePulseVol = 0.0f;
        float asyncPitch = clampPitch(computeAsyncPitch(profile, v));
        float syncPitch = clampPitch(profile.syncBasePitch() + Math.max(0.0f, v - (profile.asyncMaxSpeedBps() - 4.0f)) * profile.syncSlope());
        float onePulsePitch = clampPitch(profile.onePulseBasePitch() + Math.max(0.0f, v - (profile.syncMaxSpeedBps() - 6.0f)) * profile.onePulseSlope());
        float invPrimaryPitch = 1.0f;

        if (inverterActive) {
            float baseGain = profile.inverterGain() * (0.28f + 0.72f * powerRatio) * reEnergizeRamp;
            float asyncEnd = profile.asyncMaxSpeedBps();
            float syncEnd = profile.syncMaxSpeedBps();
            float blendWidth = 4.0f;

            float wAsync = v < asyncEnd - blendWidth ? 1.0f
                    : (v < asyncEnd + blendWidth ? Mth.clamp((asyncEnd + blendWidth - v) / (2.0f * blendWidth), 0.0f, 1.0f) : 0.0f);
            float wOnePulse = v > syncEnd + blendWidth ? 1.0f
                    : (v > syncEnd - blendWidth ? Mth.clamp((v - (syncEnd - blendWidth)) / (2.0f * blendWidth), 0.0f, 1.0f) : 0.0f);
            float wSync = Mth.clamp(1.0f - wAsync - wOnePulse, 0.0f, 1.0f);

            asyncVol = baseGain * wAsync;
            syncVol = baseGain * wSync;
            onePulseVol = baseGain * wOnePulse;

            if (wOnePulse >= wSync && wOnePulse >= wAsync) {
                mode = InverterMode.ONE_PULSE;
                invPrimaryPitch = onePulsePitch;
            } else if (wSync >= wAsync) {
                mode = InverterMode.SYNC_MULTI;
                invPrimaryPitch = syncPitch;
            } else {
                mode = InverterMode.ASYNC;
                invPrimaryPitch = asyncPitch;
            }
        }
        float inverterTotalVol = inverterActive ? (asyncVol + syncVol + onePulseVol) : 0.0f;

        // ---------------------------------------------------------------------
        // Layer 2: Traction Motor & Gear Whine (M-car ONLY; strictly 0.0 on T-cars & non-electrified!)
        // ---------------------------------------------------------------------
        float gearLowVol = 0.0f;
        float gearHighVol = 0.0f;
        float gearLowPitch = clampPitch(0.55f + (v / 32.0f) * 1.35f);
        float gearHighPitch = clampPitch(0.60f + (Math.max(0.0f, v - 18.0f) / 72.0f) * 1.30f);
        float gearEffectivePitch = clampPitch(0.55f + Mth.clamp(v / 80.0f, 0.0f, 1.0f) * 1.35f);

        if (hasTractionMotor && v >= 0.5f) {
            float speedGain = profile.gearGain() * Mth.clamp(v / 18.0f, 0.12f, 1.0f);
            float hiWeight = Mth.clamp((v - 22.0f) / 10.0f, 0.0f, 1.0f);
            gearLowVol = speedGain * (1.0f - hiWeight);
            gearHighVol = speedGain * hiWeight;
        }
        float gearTotalVol = gearLowVol + gearHighVol;

        // ---------------------------------------------------------------------
        // Layer 4: Split Underfloor Blower (M-car + energized ONLY) vs Aero Wind & Tunnel (ALL cars)
        // ---------------------------------------------------------------------
        float blowerVol = effectiveEnergized ? 0.14f : 0.0f;
        float blowerPitch = clampPitch(0.85f + Mth.clamp(powerRatio, 0.0f, 1.0f) * 0.25f);

        float aeroThreshold = profile.aeroThresholdBps();
        float aeroVol = v > aeroThreshold
                ? Mth.clamp((v - aeroThreshold) / 30.0f, 0.0f, 1.0f) * 0.72f
                : 0.0f;
        float aeroPitch = clampPitch(0.75f + Mth.clamp(v / 85.0f, 0.0f, 1.0f) * 0.95f);

        float blowerAeroVol = Mth.clamp(blowerVol + aeroVol, 0.0f, 1.0f);
        float blowerAeroPitch = aeroPitch;

        float targetTunnelMix = inTunnel ? 1.0f : 0.0f;
        smoothedTunnelMix = 0.35f * targetTunnelMix + 0.65f * smoothedTunnelMix;
        if (!inTunnel && smoothedTunnelMix < 0.01f) {
            smoothedTunnelMix = 0.0f;
        }
        float tunnelSpeedGain = Mth.clamp(v / 60.0f, 0.0f, 1.0f);
        float boomBoost = Mth.clamp(tunnelPressureNorm, 0.0f, 1.0f) * 0.45f;
        float tunnelVol = Mth.clamp(smoothedTunnelMix * (0.25f + 0.55f * tunnelSpeedGain) + boomBoost, 0.0f, 1.0f);
        float tunnelPitch = clampPitch(0.65f + tunnelSpeedGain * 0.55f + boomBoost * 0.25f);

        return new FrameOutput(
                profile.id(),
                mode,
                inverterTotalVol,
                invPrimaryPitch,
                asyncVol,
                asyncPitch,
                syncVol,
                syncPitch,
                onePulseVol,
                onePulsePitch,
                gearTotalVol,
                gearEffectivePitch,
                gearLowVol,
                gearLowPitch,
                gearHighVol,
                gearHighPitch,
                blowerVol,
                blowerPitch,
                aeroVol,
                aeroPitch,
                blowerAeroVol,
                blowerAeroPitch,
                tunnelVol,
                tunnelPitch,
                disconnectTransient,
                reEnergizeRamp
        );
    }

    private static float computeAsyncPitch(VvvfSoundProfile profile, float speedBps) {
        if (profile.steppedScale()) {
            float norm = Mth.clamp(speedBps / Math.max(1.0f, profile.asyncMaxSpeedBps()), 0.0f, 1.0f);
            int step = Math.min(7, (int) Math.floor(norm * 8.0f));
            float[] mults = {1.0f, 1.06f, 1.122f, 1.189f, 1.335f, 1.498f, 1.682f, 1.888f};
            return profile.asyncBasePitch() * mults[step];
        }
        return profile.asyncBasePitch() + speedBps * profile.asyncSlope();
    }

    private static float clampPitch(float p) {
        return Mth.clamp(p, MIN_PITCH, MAX_PITCH);
    }

    public void reset() {
        prevEnergized = false;
        initialized = false;
        reEnergizeCountdown = 0;
        disconnectCountdown = 0;
        smoothedTunnelMix = 0.0f;
    }
}
