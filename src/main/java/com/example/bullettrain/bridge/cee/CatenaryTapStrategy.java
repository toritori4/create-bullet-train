package com.example.bullettrain.bridge.cee;

import com.george_vi.electroenergetics.foundation.nodes.AttachedNode;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.george_vi.electroenergetics.simulation.CircuitBuilder;
import com.george_vi.electroenergetics.simulation.SimulationResults;
import com.george_vi.electroenergetics.simulation.electrical_properties.ElectricalProperties;
import com.george_vi.electroenergetics.simulation.infrastructure.ConnectionEntry;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import com.george_vi.electroenergetics.simulation.infrastructure.WireSimulationState;
import java.util.Locale;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * Abstraction for connecting a train's virtual HV bus node ({@link AttachedNode}) to a CEE catenary span
 * without modifying any {@code BlockState} (Phase 0B probe report §2.2 &amp; approved policy #4).
 *
 * <ul>
 *   <li>{@link Mode#SPAN_CUT} (Path A, default): uses {@link WireSimulationState#createCut(WireSimulationState.WireCutHandle, InWorldNodeConnection, float)}
 *       ONLY on span entry (never calls {@code relocateCut} every tick; strictly avoids the buggy {@code ConnectionEntry} overload).</li>
 *   <li>{@link Mode#ENDPOINT_TAP} (Path B): connects {@code busNode} directly to {@code span.node1()}/{@code span.node2()}
 *       in {@link CircuitBuilder} with zero {@link WireSimulationState} mutation and zero {@code reloadLazyConnections()} cost.</li>
 * </ul>
 */
public interface CatenaryTapStrategy {

    enum Mode {
        SPAN_CUT,
        ENDPOINT_TAP;

        @Nullable
        public static Mode parse(@Nullable String raw) {
            if (raw == null) {
                return null;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "span_cut", "cut", "path_a" -> SPAN_CUT;
                case "endpoint_tap", "endpoint", "path_b" -> ENDPOINT_TAP;
                default -> null;
            };
        }

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Mutable per-train state held exclusively on the main server thread (accessed in
     * {@code AddToElectricGraphEvent} / {@code FinishElectricSimulationEvent}).
     */
    final class TrainTapState {
        @Nullable
        WireSimulationState boundWireState;
        @Nullable
        WireSimulationState.WireCutHandle cutHandle;
        @Nullable
        InWorldNodeConnection cutSpan;
        @Nullable
        AttachedNode activeCutNode;
        @Nullable
        AttachedNode lastRemovedCutNode;

        // Snapshot of nodes actually connected in the most recent AddToElectricGraphEvent
        @Nullable
        AttachedNode injectedCutNode;
        @Nullable
        InWorldNodeConnection injectedEndpointSpan;
        @Nullable
        AttachedNode injectedBusNode;
    }

    Mode mode();

    /**
     * Connects {@code busNode} to {@code span} at parameter {@code t} ({@code 0..1}) with contact resistance
     * {@code contactResistanceOhm}. Called strictly inside {@code AddToElectricGraphEvent}.
     *
     * @param forceTopologyRecreate if {@code true} (used by {@code 0B-T4} topology benchmark), removes and recreates
     *                              the span cut even when staying on the same span.
     * @return {@code true} if the electrical tap was successfully injected into {@code builder}.
     */
    boolean connect(
            UUID trainId,
            TrainTapState state,
            CircuitBuilder builder,
            InfrastructureSavedData sd,
            InWorldNodeConnection span,
            float t,
            AttachedNode busNode,
            double contactResistanceOhm,
            boolean forceTopologyRecreate
    );

    /**
     * Removes any active cut and records disconnect metadata. Called strictly inside {@code AddToElectricGraphEvent}
     * during {@code DISCONNECTED} or {@code SWITCHING_BREAK}.
     */
    void disconnect(
            TrainTapState state,
            InfrastructureSavedData sd
    );

    /**
     * Verifies inside {@code FinishElectricSimulationEvent} that the previous connection was truly absent from
     * the solved {@link CircuitBuilder} (and from {@link WireSimulationState} cuts) before permitting Make
     * in 2-stage Break-Before-Make.
     */
    boolean verifyDisconnected(
            TrainTapState state,
            SimulationResults results,
            InfrastructureSavedData sd,
            AttachedNode busNode
    );

    /**
     * Reads net pantograph current [A] flowing FROM the catenary INTO {@code busNode} across the contact resistor(s).
     * Positive when current enters {@code busNode}; negative when current is exported into the catenary.
     */
    double readPantographCurrentIntoTrain(
            TrainTapState state,
            SimulationResults results
    );

    /**
     * Cleans up and invalidates any owned {@link WireSimulationState.WireCutHandle} (on train removal,
     * strategy switch, or server stop).
     */
    void cleanup(TrainTapState state);

    static CatenaryTapStrategy create(Mode mode) {
        return switch (mode) {
            case SPAN_CUT -> new SpanCutTapStrategy();
            case ENDPOINT_TAP -> new EndpointTapStrategy();
        };
    }

    // -------------------------------------------------------------------------
    // Path A: InWorldNodeConnection createCut on span entry only (no per-tick relocateCut)
    // -------------------------------------------------------------------------

    final class SpanCutTapStrategy implements CatenaryTapStrategy {
        @Override
        public Mode mode() {
            return Mode.SPAN_CUT;
        }

        @Override
        public boolean connect(
                UUID trainId,
                TrainTapState state,
                CircuitBuilder builder,
                InfrastructureSavedData sd,
                InWorldNodeConnection span,
                float t,
                AttachedNode busNode,
                double contactResistanceOhm,
                boolean forceTopologyRecreate
        ) {
            WireSimulationState wss = sd.wireSimulationState;
            if (wss.getConnection(span) == null) {
                disconnect(state, sd);
                return false;
            }
            ensureHandle(trainId, state, wss);

            float clampedT = Math.max(0.01f, Math.min(0.99f, t));
            boolean sameSpan = span.equals(state.cutSpan);
            boolean cutStillExists = state.activeCutNode != null
                    && state.cutHandle != null
                    && state.cutHandle.valid()
                    && wss.cutExists(state.cutHandle, state.activeCutNode);

            if (!sameSpan || !cutStillExists || forceTopologyRecreate) {
                if (state.activeCutNode != null && state.cutHandle != null && state.cutHandle.valid()) {
                    if (wss.cutExists(state.cutHandle, state.activeCutNode)) {
                        wss.removeCut(state.cutHandle, state.activeCutNode);
                    }
                    state.lastRemovedCutNode = state.activeCutNode;
                }
                state.activeCutNode = null;
                state.cutSpan = null;

                // STRICTLY use InWorldNodeConnection overload (avoids upstream ConnectionEntry overload sort bug)
                AttachedNode newCut = wss.createCut(state.cutHandle, span, clampedT);
                state.activeCutNode = newCut;
                state.cutSpan = span;
            }

            double rContact = Math.max(1.0e-3, contactResistanceOhm);
            builder.connect(state.activeCutNode, busNode, ElectricalProperties.resistor(rContact));
            state.injectedCutNode = state.activeCutNode;
            state.injectedEndpointSpan = null;
            state.injectedBusNode = busNode;
            return true;
        }

        @Override
        public void disconnect(TrainTapState state, InfrastructureSavedData sd) {
            WireSimulationState wss = sd.wireSimulationState;
            if (state.cutHandle != null && state.cutHandle.valid() && state.boundWireState == wss) {
                if (state.activeCutNode != null) {
                    if (wss.cutExists(state.cutHandle, state.activeCutNode)) {
                        wss.removeCut(state.cutHandle, state.activeCutNode);
                    }
                    state.lastRemovedCutNode = state.activeCutNode;
                } else {
                    wss.removeCutsFrom(state.cutHandle);
                }
            } else if (state.boundWireState != null && state.cutHandle != null && state.cutHandle.valid()) {
                state.boundWireState.removeCutsFrom(state.cutHandle);
                if (state.activeCutNode != null) {
                    state.lastRemovedCutNode = state.activeCutNode;
                }
            }
            state.activeCutNode = null;
            state.cutSpan = null;
            state.injectedCutNode = null;
            state.injectedEndpointSpan = null;
            state.injectedBusNode = null;
        }

        @Override
        public boolean verifyDisconnected(
                TrainTapState state,
                SimulationResults results,
                InfrastructureSavedData sd,
                AttachedNode busNode
        ) {
            if (results == null || results.circuitBuilder == null) {
                return false;
            }
            if (results.circuitBuilder.getNode(busNode) != null) {
                return false;
            }
            AttachedNode oldCut = state.lastRemovedCutNode;
            if (oldCut != null) {
                if (results.circuitBuilder.getNode(oldCut) != null) {
                    return false;
                }
                if (state.cutHandle != null
                        && state.cutHandle.valid()
                        && state.boundWireState == sd.wireSimulationState
                        && sd.wireSimulationState.cutExists(state.cutHandle, oldCut)) {
                    return false;
                }
            }
            return state.activeCutNode == null;
        }

        @Override
        public double readPantographCurrentIntoTrain(TrainTapState state, SimulationResults results) {
            if (state.injectedCutNode == null || state.injectedBusNode == null || results == null) {
                return 0.0;
            }
            // Pure resistor edge (cutNode -> busNode): works cleanly on AttachedNodes without sourceAmps limitation
            double current = results.getCurrentThrough(state.injectedCutNode, state.injectedBusNode);
            return Double.isFinite(current) ? current : 0.0;
        }

        @Override
        public void cleanup(TrainTapState state) {
            if (state.boundWireState != null && state.cutHandle != null && state.cutHandle.valid()) {
                state.boundWireState.invalidateHandle(state.cutHandle);
            }
            state.boundWireState = null;
            state.cutHandle = null;
            state.activeCutNode = null;
            state.cutSpan = null;
            state.lastRemovedCutNode = null;
            state.injectedCutNode = null;
            state.injectedEndpointSpan = null;
            state.injectedBusNode = null;
        }

        private static void ensureHandle(UUID trainId, TrainTapState state, WireSimulationState wss) {
            if (state.boundWireState != wss || state.cutHandle == null || !state.cutHandle.valid()) {
                if (state.boundWireState != null && state.cutHandle != null && state.cutHandle.valid()) {
                    state.boundWireState.invalidateHandle(state.cutHandle);
                }
                state.boundWireState = wss;
                state.cutHandle = wss.createHandle("bullet_train_panto_" + trainId.toString().substring(0, 8));
                state.activeCutNode = null;
                state.cutSpan = null;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Path B: Direct CircuitBuilder endpoint tap (zero WireSimulationState mutation)
    // -------------------------------------------------------------------------

    final class EndpointTapStrategy implements CatenaryTapStrategy {
        @Override
        public Mode mode() {
            return Mode.ENDPOINT_TAP;
        }

        @Override
        public boolean connect(
                UUID trainId,
                TrainTapState state,
                CircuitBuilder builder,
                InfrastructureSavedData sd,
                InWorldNodeConnection span,
                float t,
                AttachedNode busNode,
                double contactResistanceOhm,
                boolean forceTopologyRecreate
        ) {
            // Ensure no leftover cuts remain if strategy switched from SPAN_CUT
            if (state.cutHandle != null && state.cutHandle.valid() && state.boundWireState != null) {
                state.boundWireState.invalidateHandle(state.cutHandle);
                state.cutHandle = null;
                state.boundWireState = null;
                state.activeCutNode = null;
                state.cutSpan = null;
            }
            ConnectionEntry entry = sd.wireSimulationState.getConnection(span);
            if (entry == null) {
                state.injectedEndpointSpan = null;
                state.injectedBusNode = null;
                return false;
            }
            double rSpan = entry.resistance > 0.0 ? entry.resistance : 0.05;
            double rContact = Math.max(1.0e-3, contactResistanceOhm);
            double clampedT = Math.max(0.01, Math.min(0.99, t));

            // Equivalent parallel split to span endpoints matching position t along the catenary
            double r1 = Math.max(1.0e-3, rContact + clampedT * rSpan);
            double r2 = Math.max(1.0e-3, rContact + (1.0 - clampedT) * rSpan);

            builder.connect(span.node1(), busNode, ElectricalProperties.resistor(r1));
            builder.connect(span.node2(), busNode, ElectricalProperties.resistor(r2));

            state.injectedCutNode = null;
            state.injectedEndpointSpan = span;
            state.injectedBusNode = busNode;
            return true;
        }

        @Override
        public void disconnect(TrainTapState state, InfrastructureSavedData sd) {
            state.injectedCutNode = null;
            state.injectedEndpointSpan = null;
            state.injectedBusNode = null;
        }

        @Override
        public boolean verifyDisconnected(
                TrainTapState state,
                SimulationResults results,
                InfrastructureSavedData sd,
                AttachedNode busNode
        ) {
            if (results == null || results.circuitBuilder == null) {
                return false;
            }
            return results.circuitBuilder.getNode(busNode) == null
                    && state.injectedEndpointSpan == null;
        }

        @Override
        public double readPantographCurrentIntoTrain(TrainTapState state, SimulationResults results) {
            if (state.injectedEndpointSpan == null || state.injectedBusNode == null || results == null) {
                return 0.0;
            }
            double i1 = results.getCurrentThrough(state.injectedEndpointSpan.node1(), state.injectedBusNode);
            double i2 = results.getCurrentThrough(state.injectedEndpointSpan.node2(), state.injectedBusNode);
            double total = (Double.isFinite(i1) ? i1 : 0.0) + (Double.isFinite(i2) ? i2 : 0.0);
            return Double.isFinite(total) ? total : 0.0;
        }

        @Override
        public void cleanup(TrainTapState state) {
            if (state.boundWireState != null && state.cutHandle != null && state.cutHandle.valid()) {
                state.boundWireState.invalidateHandle(state.cutHandle);
            }
            state.boundWireState = null;
            state.cutHandle = null;
            state.activeCutNode = null;
            state.cutSpan = null;
            state.lastRemovedCutNode = null;
            state.injectedCutNode = null;
            state.injectedEndpointSpan = null;
            state.injectedBusNode = null;
        }
    }
}
