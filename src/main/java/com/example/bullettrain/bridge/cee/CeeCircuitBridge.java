package com.example.bullettrain.bridge.cee;

import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.lycoris.loconautics.trainphysics.SableTrain;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;

/**
 * Non-blocking bridge between the Bullet Train main-thread control loop ({@code LevelTickEvent.Post})
 * and CEE 1.1.4's off-thread circuit simulator ({@code AddToElectricGraphEvent} / {@code FinishElectricSimulationEvent}).
 *
 * <p>NEVER calls {@code Future#get()} or blocks the server main thread. Strictly enforces:
 * <ul>
 *   <li>Step 1.5 immediate {@code circuitGeneration} invalidation on disconnect / derailment / feeder change</li>
 *   <li>2-stage Break-Before-Make ({@code SWITCHING_BREAK} unenergized tick + post-solve deletion verification)</li>
 *   <li>Phase 4A non-blocking snapshot consumption with {@code circuitGen} and TTL ({@code maxResultAgeTicks}) validation</li>
 *   <li>Phase 4B non-blocking enqueue separating topology updates from same-edge resistance updates</li>
 * </ul>
 */
public interface CeeCircuitBridge {

    enum PantoState {
        DISCONNECTED,
        SWITCHING_BREAK,
        CONNECTING,
        ENERGIZED
    }

    /**
     * Result of Step 1.5 (pantograph sweep sensing, immediate invalidation, and 2-stage BBM transition).
     */
    record Step15Observation(
            long circuitGen,
            PantoState pantoState,
            boolean pantoConnected,
            String feederId,
            @Nullable InWorldNodeConnection activeSpan,
            float activeSpanT,
            boolean bridgingDetected,
            boolean forceDisconnectActive,
            boolean delayFaultActive,
            boolean invalidatedThisTick,
            boolean wasEnergizedRecently,
            int connectingTicks,
            SweepPantographSensor.ContactSample contactSample
    ) {
    }

    /**
     * Immutable solved electrical snapshot published asynchronously by {@code FinishElectricSimulationEvent}
     * and read without blocking in Phase 4A.
     */
    record SolvedCircuitSnapshot(
            long circuitGen,
            long enqueuedTick,
            long solvedTick,
            int solverLatencyTicks,
            String feederId,
            boolean connectedInCircuit,
            boolean bridgingDetected,
            double signedWireVoltageV,
            double drawnCurrentA,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            double ceeSolveMs
    ) {
        public double wireVoltageMagV() {
            return Math.abs(signedWireVoltageV);
        }
    }

    /**
     * Result of Phase 4A non-blocking snapshot validation.
     */
    record Phase4aEvaluation(
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            boolean ttlExpired,
            boolean genMismatch,
            boolean underVoltage,
            boolean bridgingDetected,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double wireVoltageV,
            double signedWireVoltageV,
            double drawnCurrentA,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            double ceeSolveMs
    ) {
    }

    /**
     * Registers {@code AddToElectricGraphEvent} and {@code FinishElectricSimulationEvent} listeners.
     */
    void registerEvents();

    /**
     * Step 1.5: Observes pantograph contact via 3D sweep + strict {@code P_t} check, updates the 2-stage BBM
     * state machine, and immediately increments {@code circuitGeneration} on any disconnect/feeder switch.
     */
    Step15Observation step15ObserveAndInvalidate(
            ServerLevel level,
            SableTrain train,
            @Nullable ServerSubLevel subLevel,
            boolean isRailed,
            long obsTick
    );

    /**
     * Phase 4A: Consumes the latest published {@link SolvedCircuitSnapshot} WITHOUT blocking, validates
     * {@code circuitGeneration}, TTL ({@code obsTick - solvedTick <= maxResultAgeTicks}), bridging, and voltage.
     */
    Phase4aEvaluation phase4aConsumeNonBlocking(
            UUID trainId,
            Step15Observation step15,
            long obsTick
    );

    /**
     * Phase 4B: Enqueues the next-tick circuit intent (topology connect/disconnect/break vs same-edge resistance
     * or Norton reverse-feed current) to be applied at the next {@code AddToElectricGraphEvent}.
     */
    void phase4bEnqueueIntent(
            ServerLevel level,
            UUID trainId,
            Step15Observation step15,
            double targetLoadResistanceOhm,
            double regenInjectedW,
            double regenReferenceVoltageSignedV,
            boolean forceTopologyRecreate,
            long obsTick
    );

    void setTapStrategyMode(CatenaryTapStrategy.Mode mode);

    CatenaryTapStrategy.Mode getTapStrategyMode();

    void injectSolverDelay(UUID trainId, int ticks);

    void injectForceDisconnect(UUID trainId, int ticks);

    boolean isDelayFaultActive(UUID trainId);

    boolean isForceDisconnectActive(UUID trainId);

    void removeTrain(UUID trainId);

    void clearAll();
}
