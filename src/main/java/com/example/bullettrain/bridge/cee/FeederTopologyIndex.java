package com.example.bullettrain.bridge.cee;

import com.george_vi.electroenergetics.foundation.nodes.AttachedNode;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNode;
import com.george_vi.electroenergetics.foundation.nodes.InWorldNodeConnection;
import com.george_vi.electroenergetics.foundation.nodes.Node;
import com.george_vi.electroenergetics.simulation.CircuitBuilder;
import com.george_vi.electroenergetics.simulation.WrappedIndexedNode;
import com.george_vi.electroenergetics.simulation.electrical_properties.ElectricalProperties;
import com.george_vi.electroenergetics.simulation.infrastructure.ConnectionEntry;
import com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Deterministic galvanic feeder ID index for CEE 1.1.4 (Phase 0B probe report §5.4).
 *
 * <p>CEE 1.1.4 has no built-in feeder identifier. This index partitions real {@link InWorldNode}s into
 * galvanic connected components using:
 * <ol>
 *   <li>Physical wire connections from {@link InfrastructureSavedData#wireSimulationState} (so a mid-span
 *       pantograph cut does not split a continuous feeder into two artificial components).</li>
 *   <li>Conductive {@link WrappedIndexedNode#adjacency} edges from the solved {@link CircuitBuilder}
 *       (excluding Bullet Train's own virtual {@link AttachedNode}s and strictly excluding
 *       {@link WrappedIndexedNode#invisibleAdjacency} magnetic transformer couplings).</li>
 * </ol>
 *
 * <p>Each galvanic component receives a deterministic canonical {@code feederId} derived from its
 * lexicographically smallest {@link InWorldNode} ({@code sourcePos.asLong()} + node {@code id}).
 */
public final class FeederTopologyIndex {
    public static final String FEEDER_NONE = "NONE";
    public static final String VIRTUAL_NODE_OWNER_PREFIX = "bullet_train:";
    private static final double MIN_GALVANIC_CONDUCTANCE = 1.0e-6;

    private final Map<InWorldNode, String> nodeToFeeder = new HashMap<>();
    private long lastRebuildTick = Long.MIN_VALUE;
    private int lastWireCount = -1;
    private int lastNodeCount = -1;

    /**
     * Rebuilds the galvanic feeder map if topology changed or periodically (called on main thread inside
     * {@code FinishElectricSimulationEvent} or lazily on first query).
     */
    public void refresh(
            InfrastructureSavedData sd,
            @Nullable CircuitBuilder solvedBuilder,
            long currentTick,
            boolean force
    ) {
        int wireCount = sd.wireSimulationState.getAllConnections().size();
        int nodeCount = sd.getNodes().size();
        if (!force
                && lastRebuildTick != Long.MIN_VALUE
                && wireCount == lastWireCount
                && nodeCount == lastNodeCount
                && (currentTick - lastRebuildTick) < 200L) {
            return;
        }
        rebuild(sd, solvedBuilder);
        this.lastRebuildTick = currentTick;
        this.lastWireCount = wireCount;
        this.lastNodeCount = nodeCount;
    }

    /**
     * Looks up the canonical feeder ID for a catenary span. If never built yet, bootstraps from
     * {@code sd.wireSimulationState} without blocking.
     */
    public String resolveFeederId(InfrastructureSavedData sd, @Nullable InWorldNodeConnection span) {
        if (span == null) {
            return FEEDER_NONE;
        }
        if (lastRebuildTick == Long.MIN_VALUE) {
            rebuild(sd, null);
            lastRebuildTick = 0L;
            lastWireCount = sd.wireSimulationState.getAllConnections().size();
            lastNodeCount = sd.getNodes().size();
        }
        String f1 = nodeToFeeder.get(span.node1());
        if (f1 != null) {
            return f1;
        }
        String f2 = nodeToFeeder.get(span.node2());
        if (f2 != null) {
            return f2;
        }
        // Fallback for newly placed span before next refresh
        return canonicalKey(minNode(span.node1(), span.node2()));
    }

    /**
     * Looks up the canonical feeder ID for a single {@link InWorldNode}.
     */
    public String resolveFeederId(InfrastructureSavedData sd, @Nullable InWorldNode node) {
        if (node == null) {
            return FEEDER_NONE;
        }
        if (lastRebuildTick == Long.MIN_VALUE) {
            rebuild(sd, null);
            lastRebuildTick = 0L;
            lastWireCount = sd.wireSimulationState.getAllConnections().size();
            lastNodeCount = sd.getNodes().size();
        }
        String f = nodeToFeeder.get(node);
        return f != null ? f : canonicalKey(node);
    }

    public boolean isBulletTrainVirtualNode(@Nullable Node node) {
        return node instanceof AttachedNode attached
                && attached.ownerID != null
                && attached.ownerID.startsWith(VIRTUAL_NODE_OWNER_PREFIX);
    }

    public void clear() {
        nodeToFeeder.clear();
        lastRebuildTick = Long.MIN_VALUE;
        lastWireCount = -1;
        lastNodeCount = -1;
    }

    private void rebuild(InfrastructureSavedData sd, @Nullable CircuitBuilder solvedBuilder) {
        Map<Node, List<Node>> adjacency = new HashMap<>();

        // 1. Add all physical wires from WireSimulationState (preserves continuity across pantograph mid-span cuts)
        for (Map.Entry<InWorldNodeConnection, ConnectionEntry> e : sd.wireSimulationState.getAllConnections()) {
            InWorldNodeConnection conn = e.getKey();
            if (conn == null) {
                continue;
            }
            InWorldNode n1 = conn.node1();
            InWorldNode n2 = conn.node2();
            adjacency.computeIfAbsent(n1, k -> new ArrayList<>(4)).add(n2);
            adjacency.computeIfAbsent(n2, k -> new ArrayList<>(4)).add(n1);
        }

        // 2. Add conductive galvanic edges from solved CircuitBuilder (devices, switches, closed breakers),
        //    STRICTLY excluding Bullet Train's virtual bus/ground nodes and transformer invisibleAdjacency.
        if (solvedBuilder != null) {
            List<WrappedIndexedNode> all = solvedBuilder.allNodes();
            for (WrappedIndexedNode u : all) {
                if (u == null || isBulletTrainVirtualNode(u.node)) {
                    continue;
                }
                if (u.adjacency == null || u.adjacency.isEmpty()) {
                    continue;
                }
                for (Int2ObjectMap.Entry<ElectricalProperties> edge : u.adjacency.int2ObjectEntrySet()) {
                    ElectricalProperties props = edge.getValue();
                    if (props == null || props.conductance() < MIN_GALVANIC_CONDUCTANCE) {
                        continue;
                    }
                    int vOrdinal = edge.getIntKey();
                    if (vOrdinal < 0 || vOrdinal >= all.size()) {
                        continue;
                    }
                    WrappedIndexedNode v = all.get(vOrdinal);
                    if (v == null || isBulletTrainVirtualNode(v.node)) {
                        continue;
                    }
                    adjacency.computeIfAbsent(u.node, k -> new ArrayList<>(4)).add(v.node);
                }
            }
        }

        // 3. Connected-component BFS over all nodes; assign canonical ID to each InWorldNode
        Map<InWorldNode, String> rebuilt = new HashMap<>();
        Set<Node> visited = new HashSet<>(adjacency.size() * 2);
        Deque<Node> queue = new ArrayDeque<>();
        List<InWorldNode> componentInWorld = new ArrayList<>();

        for (Node start : adjacency.keySet()) {
            if (!visited.add(start)) {
                continue;
            }
            componentInWorld.clear();
            queue.clear();
            queue.add(start);
            InWorldNode minRep = null;

            while (!queue.isEmpty()) {
                Node cur = queue.poll();
                if (cur instanceof InWorldNode iwn) {
                    componentInWorld.add(iwn);
                    if (minRep == null || compareInWorldNodes(iwn, minRep) < 0) {
                        minRep = iwn;
                    }
                }
                List<Node> neighbors = adjacency.get(cur);
                if (neighbors != null) {
                    for (Node next : neighbors) {
                        if (visited.add(next)) {
                            queue.add(next);
                        }
                    }
                }
            }

            if (minRep != null) {
                String feederId = canonicalKey(minRep);
                for (InWorldNode member : componentInWorld) {
                    rebuilt.put(member, feederId);
                }
            }
        }

        nodeToFeeder.clear();
        nodeToFeeder.putAll(rebuilt);
    }

    private static int compareInWorldNodes(InWorldNode a, InWorldNode b) {
        int posCmp = Long.compare(a.sourcePos().asLong(), b.sourcePos().asLong());
        return posCmp != 0 ? posCmp : Integer.compare(a.id(), b.id());
    }

    private static InWorldNode minNode(InWorldNode a, InWorldNode b) {
        return compareInWorldNodes(a, b) <= 0 ? a : b;
    }

    private static String canonicalKey(InWorldNode rep) {
        return "F_" + Long.toHexString(rep.sourcePos().asLong()) + "_" + rep.id();
    }
}
