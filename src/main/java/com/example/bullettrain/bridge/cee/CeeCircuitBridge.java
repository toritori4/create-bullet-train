package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.lycoris.loconautics.trainphysics.SableTrain;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.List;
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

    enum ConsistPantoCommand {
        AUTO_RAISE,
        FORCE_LOWER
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
     * Per-pantograph snapshot inside a multi-car consist (Phase 1 Stage 1A).
     */
    record PantoSnapshot(
            int canonicalCarIndex,
            String feederId,
            PantoState state,
            boolean connected,
            @Nullable InWorldNodeConnection activeSpan,
            float activeSpanT,
            int connectingTicks
    ) {
        public static final PantoSnapshot ABSENT = new PantoSnapshot(
                -1,
                FeederTopologyIndex.FEEDER_NONE,
                PantoState.DISCONNECTED,
                false,
                null,
                0.5f,
                0
        );
    }

    /**
     * Multi-car consist Step 1.5 observation covering 2-pantograph sensing, HV bus tie breaker state,
     * independent control/safety link status, and 2-stage BBM state across all units (Phase 1 Stage 1A).
     */
    record ConsistStep15Observation(
            long circuitGen,
            HvBusCoupler.BreakerMode breakerMode,
            boolean tieBreakerClosed,
            boolean controlLinkActive,
            List<PantoSnapshot> pantographs,
            int connectedUnitCount,
            boolean anyPantoConnected,
            boolean anySwitchingBreak,
            boolean anyConnecting,
            int maxConnectingTicks,
            boolean bridgingDetected,
            boolean forceDisconnectActive,
            boolean delayFaultActive,
            boolean invalidatedThisTick,
            boolean wasEnergizedRecently,
            Step15Observation primaryStep15,
            List<Boolean> carUnitConnected,
            int activeConnectedMotors,
            ConsistPantoCommand pantoCommand,
            boolean pantoAutoLowered,
            int pantoNoWireTicks,
            float pantoExtension,
            boolean anySpatialWireDetected,
            List<Float> carSpatialWireWorldY
    ) {
        public ConsistStep15Observation(
                long circuitGen,
                HvBusCoupler.BreakerMode breakerMode,
                boolean tieBreakerClosed,
                boolean controlLinkActive,
                List<PantoSnapshot> pantographs,
                int connectedUnitCount,
                boolean anyPantoConnected,
                boolean anySwitchingBreak,
                boolean anyConnecting,
                int maxConnectingTicks,
                boolean bridgingDetected,
                boolean forceDisconnectActive,
                boolean delayFaultActive,
                boolean invalidatedThisTick,
                boolean wasEnergizedRecently,
                Step15Observation primaryStep15
        ) {
            this(
                    circuitGen,
                    breakerMode,
                    tieBreakerClosed,
                    controlLinkActive,
                    pantographs,
                    connectedUnitCount,
                    anyPantoConnected,
                    anySwitchingBreak,
                    anyConnecting,
                    maxConnectingTicks,
                    bridgingDetected,
                    forceDisconnectActive,
                    delayFaultActive,
                    invalidatedThisTick,
                    wasEnergizedRecently,
                    primaryStep15,
                    List.of(),
                    0,
                    ConsistPantoCommand.AUTO_RAISE,
                    false,
                    0,
                    anyPantoConnected ? 1.0f : 0.0f,
                    anyPantoConnected,
                    List.of()
            );
        }

        public PantoSnapshot panto1() {
            return pantographs.isEmpty() ? PantoSnapshot.ABSENT : pantographs.get(0);
        }

        public PantoSnapshot panto2() {
            return pantographs.size() < 2 ? PantoSnapshot.ABSENT : pantographs.get(1);
        }

        public float spatialWireWorldYForCar(int canonicalCarIndex) {
            if (canonicalCarIndex >= 0 && canonicalCarIndex < carSpatialWireWorldY.size()) {
                Float y = carSpatialWireWorldY.get(canonicalCarIndex);
                if (y != null && Float.isFinite(y)) {
                    return y;
                }
            }
            for (Float y : carSpatialWireWorldY) {
                if (y != null && Float.isFinite(y)) {
                    return y;
                }
            }
            return Float.NaN;
        }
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
            double maxPantoCurrentA,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            int hvEnergizedUnits,
            double ceeSolveMs,
            List<Boolean> carUnitEnergized,
            int activeEnergizedMotors,
            int injectedVirtualNodes
    ) {
        public SolvedCircuitSnapshot(
                long circuitGen,
                long enqueuedTick,
                long solvedTick,
                int solverLatencyTicks,
                String feederId,
                boolean connectedInCircuit,
                boolean bridgingDetected,
                double signedWireVoltageV,
                double drawnCurrentA,
                double maxPantoCurrentA,
                double drawnPowerW,
                double regenInjectedW,
                double regenAcceptedW,
                int hvEnergizedUnits,
                double ceeSolveMs
        ) {
            this(
                    circuitGen,
                    enqueuedTick,
                    solvedTick,
                    solverLatencyTicks,
                    feederId,
                    connectedInCircuit,
                    bridgingDetected,
                    signedWireVoltageV,
                    drawnCurrentA,
                    maxPantoCurrentA,
                    drawnPowerW,
                    regenInjectedW,
                    regenAcceptedW,
                    hvEnergizedUnits,
                    ceeSolveMs,
                    List.of(),
                    0,
                    0
            );
        }

        public SolvedCircuitSnapshot(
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
            this(
                    circuitGen,
                    enqueuedTick,
                    solvedTick,
                    solverLatencyTicks,
                    feederId,
                    connectedInCircuit,
                    bridgingDetected,
                    signedWireVoltageV,
                    drawnCurrentA,
                    drawnCurrentA,
                    drawnPowerW,
                    regenInjectedW,
                    regenAcceptedW,
                    connectedInCircuit ? 1 : 0,
                    ceeSolveMs,
                    List.of(),
                    0,
                    0
            );
        }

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
            double maxPantoCurrentA,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            int hvEnergizedUnits,
            double ceeSolveMs,
            List<Boolean> carUnitEnergized,
            int activeEnergizedMotors,
            int injectedVirtualNodes
    ) {
        public Phase4aEvaluation(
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
                double maxPantoCurrentA,
                double drawnPowerW,
                double regenInjectedW,
                double regenAcceptedW,
                int hvEnergizedUnits,
                double ceeSolveMs
        ) {
            this(
                    resultGen,
                    resultAgeTicks,
                    resultValid,
                    ttlExpired,
                    genMismatch,
                    underVoltage,
                    bridgingDetected,
                    mainThreadWaitNs,
                    solverLatencyTicks,
                    wireVoltageV,
                    signedWireVoltageV,
                    drawnCurrentA,
                    maxPantoCurrentA,
                    drawnPowerW,
                    regenInjectedW,
                    regenAcceptedW,
                    hvEnergizedUnits,
                    ceeSolveMs,
                    List.of(),
                    0,
                    0
            );
        }

        public Phase4aEvaluation(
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
            this(
                    resultGen,
                    resultAgeTicks,
                    resultValid,
                    ttlExpired,
                    genMismatch,
                    underVoltage,
                    bridgingDetected,
                    mainThreadWaitNs,
                    solverLatencyTicks,
                    wireVoltageV,
                    signedWireVoltageV,
                    drawnCurrentA,
                    drawnCurrentA,
                    drawnPowerW,
                    regenInjectedW,
                    regenAcceptedW,
                    resultValid ? 1 : 0,
                    ceeSolveMs,
                    List.of(),
                    0,
                    0
            );
        }

        public boolean isCarEnergized(int canonicalCarIndex) {
            return resultValid
                    && !bridgingDetected
                    && canonicalCarIndex >= 0
                    && canonicalCarIndex < carUnitEnergized.size()
                    && Boolean.TRUE.equals(carUnitEnergized.get(canonicalCarIndex));
        }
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

    /**
     * Phase 1 Stage 1A: Multi-car consist Step 1.5 observation covering 2-pantograph sensing,
     * {@link HvBusCoupler} tie-breaker arbitration, and 2-stage Break-Before-Make.
     */
    ConsistStep15Observation step15ObserveConsist(
            ServerLevel level,
            TrainConsistSnapshot consist,
            long obsTick
    );

    /**
     * Phase 1 Stage 1A: Non-blocking Phase 4A snapshot consumption for a consist.
     */
    Phase4aEvaluation phase4aConsumeConsistNonBlocking(
            UUID consistId,
            ConsistStep15Observation step15,
            long obsTick
    );

    /**
     * Phase 1 Stage 1A: Non-blocking Phase 4B intent enqueue for a multi-car consist with
     * virtual {@code 0.02 Ohm} HV bus couplers and per-unit load distribution.
     */
    void phase4bEnqueueConsistIntent(
            ServerLevel level,
            TrainConsistSnapshot consist,
            ConsistStep15Observation step15,
            double targetConsistLoadResistanceOhm,
            double regenInjectedW,
            double regenReferenceVoltageSignedV,
            boolean forceTopologyRecreate,
            long obsTick
    );

    void setBreakerMode(UUID consistId, HvBusCoupler.BreakerMode mode);

    HvBusCoupler.BreakerMode getBreakerMode(UUID consistId);

    void setConsistPantoCommand(UUID consistId, ConsistPantoCommand command);

    ConsistPantoCommand toggleConsistPantoCommand(UUID consistId);

    ConsistPantoCommand getConsistPantoCommand(UUID consistId);

    void setAutoLowerOverride(@Nullable Boolean enabled);

    boolean isAutoLowerEffective();

    String formatPantoStatus(UUID consistId);

    void setTapStrategyMode(CatenaryTapStrategy.Mode mode);

    CatenaryTapStrategy.Mode getTapStrategyMode();

    void injectSolverDelay(UUID trainId, int ticks);

    void injectForceDisconnect(UUID trainId, int ticks);

    boolean isDelayFaultActive(UUID trainId);

    boolean isForceDisconnectActive(UUID trainId);

    /**
     * Phase 3 Stage 3A: Immediately cleans up any stale CEE taps/nodes for a {@code NON_ELECTRIFIED}
     * consist ({@code totalTractionMotors == 0}) so zero virtual nodes are injected into CEE.
     */
    void bypassNonElectrifiedConsist(ServerLevel level, UUID consistId);

    /**
     * Phase 3 Stage 3B: Forces an immediate non-blocking refresh of the per-dimension
     * {@link FeederTopologyIndex} after static catenary deployment or undo.
     */
    void forceRefreshFeederTopology(ServerLevel level);

    void removeTrain(UUID trainId);

    void clearAll();
}
