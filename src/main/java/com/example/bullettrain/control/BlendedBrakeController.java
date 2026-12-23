package com.example.bullettrain.control;

import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * 3-Stage Blended Service Braking + Invariant Layer {@code [4]} Emergency/Protection Guarantee
 * (Spec v1.2 §4.3; Phase 2 Stage 2B §4.1, {@code 2B-T1}).
 *
 * <p><b>Strict Braking Priority Hierarchy:</b>
 * <ol>
 *   <li><b>Regenerative Brake (Primary, mid–high speed {@code >= 4 b/s}):</b> feeds braking power into CEE
 *       overhead catenary via Norton current source with linear overvoltage fade ({@code 18,000 V -> 19,500 V})
 *       and 1-tick fail-over on disconnect, stale/old-gen, TTL expiration, or non-acceptance.</li>
 *   <li><b>Eddy-Current Brake (High-speed contactless, {@code >= 30 b/s}):</b> picks up service residual above
 *       {@code 30 b/s}; heats during continuous use and locks out on thermal trip ({@code 450 C}) until cooled
 *       below {@code 280 C}.</li>
 *   <li><b>Service Air-Friction Brake (All speeds):</b> covers remaining service demand; heavy high-speed use
 *       heats discs ({@code > 350 C}) applying fade/slide penalty (down to {@code 0.65x}) on service braking.</li>
 *   <li><b>Emergency / Server Engine Protection ({@code >= b_min} invariant):</b> unconditionally delivers at
 *       least {@code b_min} ({@code 6.0 b/s^2}) regardless of regen loss, eddy overheat, or air-brake overheat.</li>
 * </ol>
 */
public final class BlendedBrakeController {

    public record BlendedBrakeSnapshot(
            double brakeDemandBps2,
            double regenBrakeBps2,
            double eddyBrakeBps2,
            double airBrakeBps2,
            double emergencyBrakeBps2,
            double totalAppliedBrakeBps2,
            double regenRequestedPowerW,
            double regenFadeFactor,
            boolean regenFadedOrFailed,
            boolean lowerBrakeHandoffActive,
            int handoffLatencyTicks,
            double eddyTempC,
            boolean eddyOverheated,
            double airTempC,
            double airEfficiency,
            float regenAudioRatio
    ) {
        public static BlendedBrakeSnapshot idle(double eddyTempC, boolean eddyOverheated, double airTempC, double airEff) {
            return new BlendedBrakeSnapshot(
                    0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                    0.0, 1.0, false, false, 0,
                    eddyTempC, eddyOverheated, airTempC, airEff, 0.0f
            );
        }
    }

    private static final double AMBIENT_TEMP_C = 25.0;
    private static final double DT_TICK = 0.05;
    private static final long REGEN_NON_ACCEPT_BACKOFF_TICKS = 10L;

    private static final class ThermalState {
        double eddyTempC = AMBIENT_TEMP_C;
        boolean eddyOverheated;
        double airTempC = AMBIENT_TEMP_C;
        double lastRegenRequestedW;
        long lastRegenFailureTick = Long.MIN_VALUE;
        boolean prevRegenActive;
        double smoothedAcceptanceFactor = 1.0;
        long regenBackoffUntilTick = Long.MIN_VALUE;
    }

    private final Map<UUID, ThermalState> states = new HashMap<>();

    public BlendedBrakeSnapshot evaluate(
            UUID consistId,
            double serviceBrakeDemandBps2,
            boolean emergencyOrProtectionActive,
            double speedBps,
            double totalMass,
            double powerScale,
            boolean ceeEnabled,
            @Nullable CeeCircuitBridge.ConsistStep15Observation step15,
            @Nullable CeeCircuitBridge.Phase4aEvaluation p4a,
            long obsTick
    ) {
        return evaluate(
                consistId,
                serviceBrakeDemandBps2,
                emergencyOrProtectionActive,
                speedBps,
                totalMass,
                powerScale,
                ceeEnabled,
                true,
                -1,
                step15,
                p4a,
                obsTick
        );
    }

    public BlendedBrakeSnapshot evaluate(
            UUID consistId,
            double serviceBrakeDemandBps2,
            boolean emergencyOrProtectionActive,
            double speedBps,
            double totalMass,
            double powerScale,
            boolean ceeEnabled,
            boolean electrifiedEmu,
            int activeEnergizedMotors,
            @Nullable CeeCircuitBridge.ConsistStep15Observation step15,
            @Nullable CeeCircuitBridge.Phase4aEvaluation p4a,
            long obsTick
    ) {
        return evaluate(
                consistId,
                serviceBrakeDemandBps2,
                emergencyOrProtectionActive,
                speedBps,
                totalMass,
                powerScale,
                ceeEnabled,
                electrifiedEmu,
                activeEnergizedMotors,
                -1.0,
                -1.0,
                step15,
                p4a,
                obsTick
        );
    }

    public BlendedBrakeSnapshot evaluate(
            UUID consistId,
            double serviceBrakeDemandBps2,
            boolean emergencyOrProtectionActive,
            double speedBps,
            double totalMass,
            double powerScale,
            boolean ceeEnabled,
            boolean electrifiedEmu,
            int activeEnergizedMotors,
            double profileMotorRegenPowerW,
            double profileMaxConsistPowerW,
            @Nullable CeeCircuitBridge.ConsistStep15Observation step15,
            @Nullable CeeCircuitBridge.Phase4aEvaluation p4a,
            long obsTick
    ) {
        ThermalState st = states.computeIfAbsent(consistId, k -> new ThermalState());

        // B-20: Sanitize all numeric inputs & thermal state so NaN/Inf can never permanently poison temperatures
        serviceBrakeDemandBps2 = Double.isFinite(serviceBrakeDemandBps2) ? serviceBrakeDemandBps2 : 0.0;
        speedBps = Double.isFinite(speedBps) ? Math.max(0.0, speedBps) : 0.0;
        totalMass = (Double.isFinite(totalMass) && totalMass > 1.0e-3) ? totalMass : 1.0;
        powerScale = (Double.isFinite(powerScale) && powerScale > 1.0e-3) ? powerScale : 1.0;
        if (!Double.isFinite(profileMotorRegenPowerW)) {
            profileMotorRegenPowerW = -1.0;
        }
        if (!Double.isFinite(profileMaxConsistPowerW)) {
            profileMaxConsistPowerW = -1.0;
        }
        if (!Double.isFinite(st.eddyTempC)) {
            st.eddyTempC = AMBIENT_TEMP_C;
            st.eddyOverheated = false;
        }
        if (!Double.isFinite(st.airTempC)) {
            st.airTempC = AMBIENT_TEMP_C;
        }
        if (!Double.isFinite(st.smoothedAcceptanceFactor)) {
            st.smoothedAcceptanceFactor = 1.0;
        }

        // Passive convective cooling every tick (stronger airflow at higher speed)
        double airflowBoost = 1.0 + 0.015 * Math.max(0.0, speedBps);
        st.eddyTempC = AMBIENT_TEMP_C + (st.eddyTempC - AMBIENT_TEMP_C)
                * Math.exp(-Phase2Config.eddyCoolRatePerSec() * airflowBoost * DT_TICK);
        st.airTempC = AMBIENT_TEMP_C + (st.airTempC - AMBIENT_TEMP_C)
                * Math.exp(-Phase2Config.airCoolRatePerSec() * airflowBoost * DT_TICK);

        if (st.eddyOverheated && st.eddyTempC <= Phase2Config.eddyOverheatRecoverC()) {
            st.eddyOverheated = false;
        }

        double airEff = computeAirEfficiency(st.airTempC);

        // Layer [4]: Emergency / Server Engine Protection -> invariant >= b_min guarantee!
        if (emergencyOrProtectionActive) {
            double bMin = Phase0aConfig.bMin();
            double emgBrake = Math.max(bMin, Math.max(0.0, serviceBrakeDemandBps2));
            boolean hadRegen = st.prevRegenActive;
            st.prevRegenActive = false;
            st.lastRegenRequestedW = 0.0;
            if (obsTick >= st.regenBackoffUntilTick) {
                st.smoothedAcceptanceFactor = Math.min(1.0, st.smoothedAcceptanceFactor + 0.05);
            }
            return new BlendedBrakeSnapshot(
                    emgBrake,
                    0.0,
                    0.0,
                    0.0,
                    emgBrake,
                    emgBrake,
                    0.0,
                    0.0,
                    hadRegen,
                    hadRegen,
                    hadRegen ? 0 : 0,
                    st.eddyTempC,
                    st.eddyOverheated,
                    st.airTempC,
                    airEff,
                    0.0f
            );
        }

        double demand = Math.max(0.0, serviceBrakeDemandBps2);
        if (demand <= 1.0e-5) {
            st.prevRegenActive = false;
            st.lastRegenRequestedW = 0.0;
            if (obsTick >= st.regenBackoffUntilTick) {
                st.smoothedAcceptanceFactor = Math.min(1.0, st.smoothedAcceptanceFactor + 0.05);
            }
            return BlendedBrakeSnapshot.idle(st.eddyTempC, st.eddyOverheated, st.airTempC, airEff);
        }

        // ---------------------------------------------------------------------
        // Stage 1: Regenerative Brake (Primary, mid-high speed, CEE overvoltage fade)
        // ---------------------------------------------------------------------
        double minRegenSpeed = Phase2Config.regenMinSpeedBps();
        double speedBlend = speedBps <= minRegenSpeed * 0.5
                ? 0.0
                : Mth.clamp((speedBps - minRegenSpeed * 0.5) / Math.max(0.5, minRegenSpeed * 0.5), 0.0, 1.0);

        boolean motorsAllowRegen = !Phase3Config.enabled()
                || (electrifiedEmu && (activeEnergizedMotors < 0 || activeEnergizedMotors > 0));
        boolean ceeLinkHealthy = ceeEnabled
                && electrifiedEmu
                && motorsAllowRegen
                && step15 != null
                && p4a != null
                && step15.anyPantoConnected()
                && step15.breakerMode() != HvBusCoupler.BreakerMode.OPEN
                && !step15.forceDisconnectActive()
                && !step15.delayFaultActive()
                && !step15.bridgingDetected()
                && p4a.resultValid()
                && !p4a.ttlExpired()
                && !p4a.genMismatch()
                && !p4a.bridgingDetected()
                && p4a.wireVoltageV() >= Phase0bConfig.minOperatingVoltageV();

        double ovFadeFactor = 1.0;
        double regenDecel = 0.0;
        double regenRequestedW = 0.0;
        boolean regenFadedOrFailed = false;

        if (ceeLinkHealthy && speedBlend > 0.0) {
            double vWire = Double.isFinite(p4a.wireVoltageV()) ? p4a.wireVoltageV() : 0.0;
            double vFadeStart = Phase2Config.regenFadeStartVoltageV();
            double vFadeCutoff = Math.max(vFadeStart + 100.0, Phase2Config.regenFadeCutoffVoltageV());
            if (vWire <= vFadeStart) {
                ovFadeFactor = 1.0;
            } else if (vWire >= vFadeCutoff) {
                ovFadeFactor = 0.0;
            } else {
                ovFadeFactor = Mth.clamp((vFadeCutoff - vWire) / (vFadeCutoff - vFadeStart), 0.0, 1.0);
            }

            // B-20: Smooth realized CEE acceptance ratio with instant downward fail-over and short backoff
            // cooldown so non-acceptance on unloaded feeders never produces 2-tick sawtooth oscillation.
            double acceptanceFactor;
            if (obsTick < st.regenBackoffUntilTick) {
                acceptanceFactor = 0.0;
            } else if (st.lastRegenRequestedW > 15_000.0
                    && Double.isFinite(p4a.regenInjectedW()) && p4a.regenInjectedW() > 10_000.0) {
                double acceptedW = Double.isFinite(p4a.regenAcceptedW()) ? p4a.regenAcceptedW() : 0.0;
                double rawRatio = Mth.clamp(acceptedW / Math.max(1.0, p4a.regenInjectedW()), 0.0, 1.0);
                if (rawRatio < st.smoothedAcceptanceFactor) {
                    st.smoothedAcceptanceFactor = rawRatio;
                } else {
                    st.smoothedAcceptanceFactor += (rawRatio - st.smoothedAcceptanceFactor) * 0.25;
                }
                if (rawRatio < 0.05) {
                    st.smoothedAcceptanceFactor = 0.0;
                    st.regenBackoffUntilTick = obsTick + REGEN_NON_ACCEPT_BACKOFF_TICKS;
                }
                acceptanceFactor = st.smoothedAcceptanceFactor;
            } else {
                // Gentle re-probe after backoff expires (avoids instant full-power spike into unloaded line)
                if (st.smoothedAcceptanceFactor < 1.0) {
                    st.smoothedAcceptanceFactor = Math.min(1.0, Math.max(0.25, st.smoothedAcceptanceFactor + 0.15));
                }
                acceptanceFactor = st.smoothedAcceptanceFactor;
            }

            double effRegenFactor = ovFadeFactor * acceptanceFactor;
            if (effRegenFactor < 0.99) {
                regenFadedOrFailed = true;
            }

            int units = Math.max(1, step15.connectedUnitCount());
            double maxPowerCapW;
            if (Phase3Config.enabled() && activeEnergizedMotors >= 0) {
                double perMotorRegen = profileMotorRegenPowerW >= 0.0
                        ? profileMotorRegenPowerW
                        : Phase3Config.motorRatedRegenPowerW();
                double consistCap = profileMaxConsistPowerW > 0.0
                        ? profileMaxConsistPowerW
                        : Phase3Config.maxConsistTractionPowerW();
                maxPowerCapW = Math.min(consistCap, activeEnergizedMotors * perMotorRegen);
            } else {
                maxPowerCapW = Math.min(Phase1Config.maxTractionPowerW(), units * Phase1Config.maxUnitPowerW());
            }
            int connectedPantos = 0;
            for (CeeCircuitBridge.PantoSnapshot ps : step15.pantographs()) {
                if (ps.connected()) {
                    connectedPantos++;
                }
            }
            double currentCapW = Math.max(1, connectedPantos) * Phase1Config.busOvercurrentTripA() * Math.max(vWire, 1000.0);
            double availableRegenW = Math.min(maxPowerCapW, currentCapW) * effRegenFactor;

            double vEff = Math.max(speedBps, Phase0bConfig.basePowerSpeedBps());
            double motorEff = Math.max(0.1, Phase0bConfig.motorEfficiency());
            double powerLimitedDecel = availableRegenW / Math.max(1.0e-6, totalMass * vEff * powerScale * motorEff);
            double maxRegenDecel = Math.min(Phase2Config.regenMaxDecelBps2(), powerLimitedDecel) * speedBlend;

            regenDecel = Math.min(demand, Math.max(0.0, maxRegenDecel));
            if (regenDecel > 1.0e-4) {
                regenRequestedW = totalMass * regenDecel * vEff * powerScale * motorEff;
            }
        } else if (electrifiedEmu && speedBlend > 0.0) {
            // Regen unavailable (disconnect / TTL expired / gen mismatch / breaker OPEN / no energized motors) -> immediate fail-over!
            ovFadeFactor = 0.0;
            regenFadedOrFailed = true;
        } else if (!electrifiedEmu) {
            ovFadeFactor = 0.0;
            regenFadedOrFailed = false;
        }

        if (regenFadedOrFailed && (st.prevRegenActive || speedBps >= minRegenSpeed)) {
            st.lastRegenFailureTick = obsTick;
        }
        st.prevRegenActive = regenDecel > 0.05;
        st.lastRegenRequestedW = regenRequestedW;

        // ---------------------------------------------------------------------
        // Stage 2: Eddy-Current Brake (High-speed contactless >= 30 b/s, thermal model)
        // ---------------------------------------------------------------------
        double remAfterRegen = Math.max(0.0, demand - regenDecel);
        double eddyDecel = 0.0;
        if (remAfterRegen > 1.0e-5 && speedBps >= Phase2Config.eddyMinSpeedBps() && !st.eddyOverheated) {
            eddyDecel = Math.min(remAfterRegen, Phase2Config.eddyMaxDecelBps2());
            // Heat proportional to dissipated power (a_eddy * speed * dt)
            st.eddyTempC += Phase2Config.eddyHeatRatePerBps3() * eddyDecel * speedBps * DT_TICK;
            if (st.eddyTempC >= Phase2Config.eddyOverheatTripC()) {
                st.eddyOverheated = true;
            }
        }

        // ---------------------------------------------------------------------
        // Stage 3: Service Air-Friction Brake (All speeds, overheat fade/slide penalty)
        // ---------------------------------------------------------------------
        double remAfterEddy = Math.max(0.0, remAfterRegen - eddyDecel);
        double airCommanded = remAfterEddy;
        double airDecel = airCommanded * airEff;
        if (airDecel > 1.0e-5 && speedBps > 0.5) {
            // Heavy high-speed mechanical friction heats discs more rapidly above 25 b/s
            double highSpeedWeight = speedBps > 25.0 ? (1.0 + 0.03 * (speedBps - 25.0)) : 0.4;
            st.airTempC += Phase2Config.airHeatRatePerBps3() * airDecel * speedBps * highSpeedWeight * DT_TICK;
            st.airTempC = Math.min(st.airTempC, Phase2Config.airMaxTempC() + 100.0);
        }

        double totalApplied = regenDecel + eddyDecel + airDecel;
        boolean lowerHandoff = (regenFadedOrFailed || st.eddyOverheated) && (eddyDecel + airDecel > 0.05);
        int handoffLatency = lowerHandoff ? 0 : 0; // Same-tick (0-tick / <= 1-tick applied on next substep) handoff!

        float regenAudioRatio = (float) Mth.clamp(
                regenDecel / Math.max(0.5, Phase2Config.regenMaxDecelBps2()),
                0.0,
                1.0
        );

        return new BlendedBrakeSnapshot(
                demand,
                regenDecel,
                eddyDecel,
                airDecel,
                0.0,
                totalApplied,
                regenRequestedW,
                ovFadeFactor,
                regenFadedOrFailed,
                lowerHandoff,
                handoffLatency,
                st.eddyTempC,
                st.eddyOverheated,
                st.airTempC,
                airEff,
                regenAudioRatio
        );
    }

    private static double computeAirEfficiency(double airTempC) {
        double startC = Phase2Config.airOverheatStartC();
        double maxC = Math.max(startC + 50.0, Phase2Config.airMaxTempC());
        if (airTempC <= startC) {
            return 1.0;
        }
        double frac = Mth.clamp((airTempC - startC) / (maxC - startC), 0.0, 1.0);
        return Mth.lerp(frac, 1.0, Phase2Config.airMinEfficiency());
    }

    public void setEddyTemperature(UUID consistId, double tempC) {
        ThermalState st = states.computeIfAbsent(consistId, k -> new ThermalState());
        st.eddyTempC = Math.max(AMBIENT_TEMP_C, tempC);
        st.eddyOverheated = st.eddyTempC >= Phase2Config.eddyOverheatTripC();
    }

    public void setAirTemperature(UUID consistId, double tempC) {
        ThermalState st = states.computeIfAbsent(consistId, k -> new ThermalState());
        st.airTempC = Math.max(AMBIENT_TEMP_C, tempC);
    }

    public void removeTrain(UUID consistId) {
        states.remove(consistId);
    }

    public void clearAll() {
        states.clear();
    }
}
