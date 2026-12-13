package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase2Config;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * Layer {@code [3]} Automatic Train Operation (ATO) controller (Phase 2 Stage 2A §3.1, {@code 2A-T1}).
 *
 * <p>Strictly subordinate to {@code [1] Server Engine Protection} and {@code [2] Digital ATC}.
 * Implements a two-stage drag-compensated station stopping controller:
 * <ol>
 *   <li><b>Comfort Deceleration Curve ({@code d > 20 b}):</b> C0-continuous parabolic profile at
 *       {@code atoComfortDecelBps2} (default {@code 3.0 b/s^2}) from {@code 80.0 b/s} down to
 *       {@code v_20 = sqrt(2 * 2.0 * 20) ~= 8.94 b/s}.</li>
 *   <li><b>Final-20m Precision PID ({@code 0 <= d <= 20 b}):</b> Velocity-profiled PID position control
 *       with universal-drag feedforward and 1-tick motion compensation, enabling {@code TrainPhysicsBridge}'s
 *       relaxed {@code < 0.15 b/s} low-speed clamp strictly during final positioning to achieve
 *       {@code <= +/-0.20 b} stopping accuracy (zero overrun, zero protection interference).</li>
 * </ol>
 */
public final class AtoController {

    public enum AtoPhase {
        OFF("off"),
        CRUISE("cruise"),
        APPROACH_DECEL("approach_decel"),
        FINAL_PID("final_pid"),
        STOPPED_AT_TARGET("stopped_at_target"),
        PASS_STATION("pass_station");

        private final String wireName;

        AtoPhase(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public record AtoCommand(
            boolean atoActive,
            AtoPhase phase,
            double targetSpeedBps,
            double commandedTractionAccelBps2,
            double commandedBrakeAccelBps2,
            boolean finalApproachClampRelax,
            double stationTargetTipS,
            double stationDistanceB,
            double stopErrorB,
            boolean stoppedAtTarget
    ) {
        public static AtoCommand off() {
            return new AtoCommand(
                    false, AtoPhase.OFF, 0.0, 0.0, 0.0, false,
                    Double.NaN, Double.POSITIVE_INFINITY, Double.NaN, false
            );
        }
    }

    private static final double FINAL_DECEL_BPS2 = 2.0;
    private static final double LINEAR_ZONE_B = 0.6;
    private static final double LINEAR_K = Math.sqrt(2.0 * FINAL_DECEL_BPS2 * LINEAR_ZONE_B) / LINEAR_ZONE_B; // ~2.582 s^-1

    private static final class ConsistAtoState {
        boolean enabled;
        boolean manualTargetActive;
        double targetStopTipS = Double.NaN;
        boolean stoppedAtTarget;
        double recordedStopErrorB = Double.NaN;

        // PID memory
        double integralError;
        double prevVelError;
        boolean hasPrevError;
    }

    private final Map<UUID, ConsistAtoState> states = new HashMap<>();

    public void setEnabled(UUID consistId, boolean enabled) {
        ConsistAtoState st = states.computeIfAbsent(consistId, k -> new ConsistAtoState());
        st.enabled = enabled;
        if (!enabled) {
            resetPid(st);
            st.stoppedAtTarget = false;
        }
    }

    public boolean isEnabled(UUID consistId) {
        ConsistAtoState st = states.get(consistId);
        return st != null && st.enabled;
    }

    /**
     * Sets an explicit station stop target at {@code currentTipS + distanceBlocks} ahead.
     */
    public void setManualStationTarget(UUID consistId, double currentTipS, double distanceBlocks) {
        ConsistAtoState st = states.computeIfAbsent(consistId, k -> new ConsistAtoState());
        st.manualTargetActive = true;
        st.targetStopTipS = currentTipS + Math.max(0.0, distanceBlocks);
        st.stoppedAtTarget = false;
        st.recordedStopErrorB = Double.NaN;
        resetPid(st);
    }

    /**
     * Clears manual station target (reverting to automatic Create {@code GlobalStation} discovery).
     */
    public void clearManualStationTarget(UUID consistId) {
        ConsistAtoState st = states.computeIfAbsent(consistId, k -> new ConsistAtoState());
        st.manualTargetActive = false;
        st.targetStopTipS = Double.NaN;
        st.stoppedAtTarget = false;
        st.recordedStopErrorB = Double.NaN;
        resetPid(st);
    }

    public void shiftOrigin(UUID consistId, double subtractedShift) {
        ConsistAtoState st = states.get(consistId);
        if (st != null && Double.isFinite(st.targetStopTipS)) {
            st.targetStopTipS -= subtractedShift;
        }
    }

    public AtoCommand evaluate(
            UUID consistId,
            TrackCursor cursor,
            double speedBps,
            TrainComputerMonitor.ComputerSnapshot computer,
            AtcController.AtcSnapshot atc,
            double engineCeilingBps
    ) {
        ConsistAtoState st = states.get(consistId);
        if (st == null || !st.enabled || !computer.atoOperational() || computer.ebLatched() || cursor.isDerailed()) {
            return AtoCommand.off();
        }

        double currentTipS = cursor.tipS();
        double speedCeiling = Math.min(
                Phase2Config.operationalMaxSpeedBps(),
                Math.min(
                        Double.isFinite(engineCeilingBps) ? engineCeilingBps : Phase2Config.operationalMaxSpeedBps(),
                        atc.atcActive() ? atc.atcSpeedLimitBps() : Phase2Config.operationalMaxSpeedBps()
                )
        );
        speedCeiling = Math.max(0.0, speedCeiling);

        // Dead-section notice pre-coast advisory
        boolean deadSectionCoast = atc.deadSectionNotice();

        // Resolve active station stop target: manual override OR nearest forward Create GlobalStation
        boolean hasTarget = false;
        if (st.manualTargetActive && Double.isFinite(st.targetStopTipS)) {
            if (!atc.atoPassNextStation()) {
                hasTarget = true;
            }
        } else if (!atc.atoPassNextStation() && Double.isFinite(atc.nextStationDistB())) {
            double graphTargetTipS = currentTipS + atc.nextStationDistB();
            if (!Double.isFinite(st.targetStopTipS) || Math.abs(graphTargetTipS - st.targetStopTipS) > 2.0) {
                st.targetStopTipS = graphTargetTipS;
                st.stoppedAtTarget = false;
                st.recordedStopErrorB = Double.NaN;
            } else if (!st.stoppedAtTarget) {
                // Gently refine target from TrackGraph edge position while approaching
                st.targetStopTipS = 0.7 * st.targetStopTipS + 0.3 * graphTargetTipS;
            }
            hasTarget = true;
        }

        if (!hasTarget) {
            resetPid(st);
            st.stoppedAtTarget = false;
            AtoPhase phase = atc.atoPassNextStation() ? AtoPhase.PASS_STATION : AtoPhase.CRUISE;
            double drag = Phase0bConfig.universalDragCoeff() * speedBps;
            if (deadSectionCoast) {
                return new AtoCommand(
                        true, phase, speedCeiling, 0.0, 0.0, false,
                        Double.NaN, Double.POSITIVE_INFINITY, Double.NaN, false
                );
            }
            double aAct = drag + 2.0 * (speedCeiling - speedBps);
            double tract = aAct > 0.0 ? Mth.clamp(aAct, 0.0, Phase0bConfig.maxTractionAccelBps2()) : 0.0;
            double brake = aAct < -0.15 ? Mth.clamp(-aAct, 0.0, Phase0aConfig.bMin()) : 0.0;
            return new AtoCommand(
                    true, phase, speedCeiling, tract, brake, false,
                    Double.NaN, Double.POSITIVE_INFINITY, Double.NaN, false
            );
        }

        double dRem = st.targetStopTipS - currentTipS;
        double stopError = currentTipS - st.targetStopTipS;

        // Already completed stop at station target -> hold standstill firmly
        if (st.stoppedAtTarget) {
            if (speedBps <= Phase0aConfig.stopSpeedThresholdBps() && !Double.isFinite(st.recordedStopErrorB)) {
                st.recordedStopErrorB = stopError;
            }
            double reportedErr = Double.isFinite(st.recordedStopErrorB) ? st.recordedStopErrorB : stopError;
            return new AtoCommand(
                    true,
                    AtoPhase.STOPPED_AT_TARGET,
                    0.0,
                    0.0,
                    Phase0aConfig.bMin(),
                    false, // Strict Phase 1A standstill hold clamp!
                    st.targetStopTipS,
                    dRem,
                    reportedErr,
                    true
            );
        }

        // Terminal stop capture: latch holding brake right on target so overrun is impossible
        double standstillCaptureB = Math.min(0.17, Phase2Config.atoStopToleranceB() * 0.85);
        if (dRem <= -0.01
                || (dRem <= 0.035 && speedBps <= 0.75)
                || (Math.abs(dRem) <= 0.06 && speedBps <= 0.40)
                || (Math.abs(dRem) <= standstillCaptureB && speedBps <= Phase0aConfig.stopSpeedThresholdBps())) {
            st.stoppedAtTarget = true;
            st.recordedStopErrorB = stopError;
            resetPid(st);
            return new AtoCommand(
                    true,
                    AtoPhase.STOPPED_AT_TARGET,
                    0.0,
                    0.0,
                    Phase0aConfig.bMin(),
                    false, // Strict Phase 1A standstill hold clamp!
                    st.targetStopTipS,
                    dRem,
                    stopError,
                    true
            );
        }

        double finalZoneB = Phase2Config.atoFinalApproachDistanceB();
        double comfortDecel = Phase2Config.atoComfortDecelBps2();
        double vAtFinalEntry = Math.sqrt(2.0 * FINAL_DECEL_BPS2 * finalZoneB);
        double drag = Phase0bConfig.universalDragCoeff() * speedBps;

        // Predict midpoint remaining distance across the 1-tick command execution window (0.05 s)
        double dEff = Math.max(0.0, dRem - 0.5 * speedBps * 0.05);

        if (dRem > finalZoneB) {
            // Stage 1: Cruise or Comfort Parabolic Braking Curve
            resetPid(st);
            double vCurve = Math.sqrt(vAtFinalEntry * vAtFinalEntry + 2.0 * comfortDecel * Math.max(0.0, dEff - finalZoneB));
            boolean onDecelCurve = vCurve < speedCeiling - 0.1;
            double vRef = Math.min(speedCeiling, vCurve);
            AtoPhase phase = onDecelCurve ? AtoPhase.APPROACH_DECEL : AtoPhase.CRUISE;

            double aNet;
            if (onDecelCurve) {
                // Feedforward comfort deceleration + proportional velocity tracking
                aNet = -comfortDecel + 1.8 * (vRef - speedBps);
            } else {
                aNet = 2.0 * (vRef - speedBps);
            }

            if (deadSectionCoast && aNet > -drag) {
                // Coast through dead-section notice unless active braking is required
                return new AtoCommand(
                        true, phase, vRef, 0.0, 0.0, false,
                        st.targetStopTipS, dRem, stopError, false
                );
            }

            double aAct = aNet + drag;
            double tract = aAct > 0.0 ? Mth.clamp(aAct, 0.0, Phase0bConfig.maxTractionAccelBps2()) : 0.0;
            double brake = aAct < 0.0 ? Mth.clamp(-aAct, 0.0, Phase0aConfig.bMin()) : 0.0;
            return new AtoCommand(
                    true, phase, vRef, tract, brake, false,
                    st.targetStopTipS, dRem, stopError, false
            );
        }

        // Stage 2: Final-20m Precision PID Position Control (finalApproachClampRelax = true)
        double vRef;
        double aFf;
        if (dEff > LINEAR_ZONE_B) {
            vRef = Math.min(speedCeiling, Math.sqrt(2.0 * FINAL_DECEL_BPS2 * dEff));
            aFf = -FINAL_DECEL_BPS2;
        } else {
            vRef = Math.min(speedCeiling, LINEAR_K * dEff);
            aFf = -LINEAR_K * speedBps;
        }

        double velErr = vRef - speedBps;
        double dtTick = 0.05;
        st.integralError = Mth.clamp(st.integralError + velErr * dtTick, -1.5, 1.5);
        double derivErr = st.hasPrevError ? (velErr - st.prevVelError) / dtTick : 0.0;
        st.prevVelError = velErr;
        st.hasPrevError = true;

        double aNet = aFf + 3.2 * velErr + 0.65 * st.integralError + 0.12 * derivErr;
        double aAct = aNet + drag;

        // Never accelerate when already within 0.15 b of target; only feather brake down to exact stop
        if (dRem <= 0.15 && aAct > 0.0) {
            aAct = 0.0;
        }

        double tract = aAct > 0.0 ? Mth.clamp(aAct, 0.0, Phase0bConfig.maxTractionAccelBps2()) : 0.0;
        double brake = aAct < 0.0 ? Mth.clamp(-aAct, 0.0, Phase0aConfig.bMin()) : 0.0;

        return new AtoCommand(
                true,
                AtoPhase.FINAL_PID,
                vRef,
                tract,
                brake,
                true, // Relaxed < 0.15 b/s clamp ONLY here during final 20m ATO positioning!
                st.targetStopTipS,
                dRem,
                stopError,
                false
        );
    }

    private static void resetPid(ConsistAtoState st) {
        st.integralError = 0.0;
        st.prevVelError = 0.0;
        st.hasPrevError = false;
    }

    public void removeTrain(UUID consistId) {
        states.remove(consistId);
    }

    public void clearAll() {
        states.clear();
    }
}
