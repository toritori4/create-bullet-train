package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Evaluates the Phase 0A safety stopping envelope on the main thread (Phase 0A §2.3):
 *
 * <pre>
 *   d_ready >= d_delay + v_brake^2 / (2 * b_min) + m
 * </pre>
 *
 * <ul>
 *   <li>Traction is suppressed strictly before/together with protective braking ({@code b_min}).</li>
 *   <li>Asymmetric hysteresis: immediate brake on {@code d_ready} shrinkage; re-acceleration requires
 *       20 consecutive ticks of positive margin AND valid forward permit.</li>
 *   <li>Post-stop restart lockout: once stopped under protective braking or generation mismatch/fail-safe,
 *       departure remains blocked until BOTH generation re-establishment AND forward permit re-acquisition
 *       are completed.</li>
 * </ul>
 */
public final class ProtectionEnvelopeController {

    public record EnvelopeDecision(
            double allowedTraction,
            double brakeAccel,
            double envSpeedBps,
            double requiredStopDistance,
            boolean brakingLatched,
            boolean stoppedLockout,
            int stableMarginTicks
    ) {
    }

    private static final class TrainEnvelopeState {
        boolean brakingLatched;
        boolean stoppedLockout;
        int stableMarginTicks;
    }

    private final Map<UUID, TrainEnvelopeState> states = new HashMap<>();

    /**
     * Latches fail-safe braking and post-stop lockout when the physics boundary detects
     * {@code MISS}, {@code EXPIRED}, or {@code GEN_MISMATCH}.
     */
    public void notifyFailSafeEvent(UUID trainId, boolean stopped) {
        TrainEnvelopeState state = states.computeIfAbsent(trainId, k -> new TrainEnvelopeState());
        state.brakingLatched = true;
        state.stableMarginTicks = 0;
        if (stopped) {
            state.stoppedLockout = true;
        }
    }

    /**
     * Explicitly forces post-stop lockout (e.g. on carriage generation bump).
     */
    public void latchGenerationLockout(UUID trainId) {
        TrainEnvelopeState state = states.computeIfAbsent(trainId, k -> new TrainEnvelopeState());
        state.brakingLatched = true;
        state.stoppedLockout = true;
        state.stableMarginTicks = 0;
    }

    public boolean isStoppedLockout(UUID trainId) {
        TrainEnvelopeState state = states.get(trainId);
        return state != null && state.stoppedLockout;
    }

    public boolean isBrakingLatched(UUID trainId) {
        TrainEnvelopeState state = states.get(trainId);
        return state != null && state.brakingLatched;
    }

    public void removeTrain(UUID trainId) {
        states.remove(trainId);
    }

    public void clearAll() {
        states.clear();
    }

    /**
     * Evaluates whether permitting traction on the current tick remains inside the stopping envelope.
     */
    public EnvelopeDecision evaluate(
            UUID trainId,
            double speedBps,
            double dReady,
            boolean permitFrozen,
            boolean derailed,
            boolean generationPendingReestablishment
    ) {
        TrainEnvelopeState state = states.computeIfAbsent(trainId, k -> new TrainEnvelopeState());

        double bMin = Phase0aConfig.bMin();
        double tau = Phase0aConfig.tau();
        double aDelay = Phase0aConfig.residualAccelDuringDelay();
        double marginM = Phase0aConfig.marginM();
        int hysteresisTicks = Phase0aConfig.reaccelHysteresisTicks();
        double stopThreshold = Phase0aConfig.stopSpeedThresholdBps();

        double v = Math.max(0.0, speedBps);
        boolean isStopped = v <= stopThreshold;

        // Worst-case stopping distance if traction is permitted during the current tick + delay tau:
        //   v_brake = v + a_delay * tau
        //   d_delay = v * tau + 0.5 * a_delay * tau^2
        //   d_stop  = d_delay + v_brake^2 / (2 * b_min) + m
        double vBrakeWithTraction = v + aDelay * tau;
        double dDelayWithTraction = v * tau + 0.5 * aDelay * tau * tau;
        double dStopWithTraction = dDelayWithTraction + (vBrakeWithTraction * vBrakeWithTraction) / (2.0 * bMin) + marginM;

        // Envelope speed limit: max speed v satisfying d_ready >= v*tau + v^2 / (2*b_min) + m
        double dAvail = Math.max(0.0, dReady - marginM);
        double envV = Math.max(0.0, -bMin * tau + Math.sqrt((bMin * tau) * (bMin * tau) + 2.0 * bMin * dAvail));

        boolean forwardPermitValid = !permitFrozen && !derailed && dReady >= dStopWithTraction && dReady > marginM + 1.0;

        // Condition 1: Derailed or un-reestablished generation -> mandatory traction=0 + protective/holding brake
        if (derailed || generationPendingReestablishment) {
            state.brakingLatched = true;
            state.stoppedLockout = true;
            state.stableMarginTicks = 0;
            return new EnvelopeDecision(0.0, bMin, envV, dStopWithTraction, true, true, 0);
        }

        // Condition 2: Stopping envelope violated -> immediate traction suppression + protective braking
        if (dReady < dStopWithTraction) {
            state.brakingLatched = true;
            state.stableMarginTicks = 0;
            if (isStopped) {
                state.stoppedLockout = true;
            }
            return new EnvelopeDecision(0.0, bMin, envV, dStopWithTraction, true, state.stoppedLockout, 0);
        }

        // Condition 3: Post-stop restart lockout (requires valid forward permit + generation established + 20 ticks)
        if (state.stoppedLockout) {
            if (isStopped && forwardPermitValid) {
                state.stableMarginTicks++;
                if (state.stableMarginTicks >= hysteresisTicks) {
                    state.stoppedLockout = false;
                    state.brakingLatched = false;
                    return new EnvelopeDecision(1.0, 0.0, envV, dStopWithTraction, false, false, state.stableMarginTicks);
                }
            } else {
                state.stableMarginTicks = 0;
            }
            // Remain locked with holding/protective brake until full hysteresis completes
            return new EnvelopeDecision(0.0, bMin, envV, dStopWithTraction, true, true, state.stableMarginTicks);
        }

        // Condition 4: Braking was latched, now margin is positive -> asymmetric 20-tick re-acceleration hysteresis
        if (state.brakingLatched) {
            if (isStopped) {
                // Train came to a complete stop under protective braking -> engage post-stop lockout
                state.stoppedLockout = true;
                state.stableMarginTicks = 0;
                return new EnvelopeDecision(0.0, bMin, envV, dStopWithTraction, true, true, 0);
            }
            if (permitFrozen) {
                // Phase 0B carry-over fix (docs/phase-b-instructions.md §1.3):
                // While permitFrozen is active after braking has latched, NEVER coast before standstill;
                // maintain guaranteed protective braking b_min all the way down to isStopped -> stoppedLockout.
                state.stableMarginTicks = 0;
                return new EnvelopeDecision(0.0, bMin, envV, dStopWithTraction, true, false, 0);
            }
            if (forwardPermitValid) {
                state.stableMarginTicks++;
                if (state.stableMarginTicks >= hysteresisTicks) {
                    state.brakingLatched = false;
                    return new EnvelopeDecision(1.0, 0.0, envV, dStopWithTraction, false, false, state.stableMarginTicks);
                }
            } else {
                state.stableMarginTicks = 0;
            }
            // Suppress traction throughout hysteresis window (no re-accel yet)
            return new EnvelopeDecision(0.0, 0.0, envV, dStopWithTraction, true, false, state.stableMarginTicks);
        }

        // Condition 5: Inside safe envelope -> traction allowed, no HSR brake
        return new EnvelopeDecision(1.0, 0.0, envV, dStopWithTraction, false, false, state.stableMarginTicks);
    }
}
