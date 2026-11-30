package com.example.bullettrain.control;

import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/**
 * Immutable directed view of a Create {@link TrackEdge} oriented from {@code fromNode} toward {@code toNode}.
 *
 * <p>Create stores bidirectional connections in {@link TrackGraph#getConnectionsFrom(TrackNode)} as separate
 * {@link TrackEdge} objects where {@code edge.node1 == fromNode} and {@code edge.node2 == toNode}.
 * Equality is keyed by {@link TrackNodeLocation} so graph refreshes preserve identity.
 */
public final class DirectedTrackEdge {
    private final TrackNode fromNode;
    private final TrackNode toNode;
    private final TrackEdge edge;
    private final TrackNodeLocation fromLocation;
    private final TrackNodeLocation toLocation;

    public DirectedTrackEdge(TrackEdge edge) {
        this.edge = Objects.requireNonNull(edge, "edge");
        this.fromNode = Objects.requireNonNull(edge.node1, "edge.node1");
        this.toNode = Objects.requireNonNull(edge.node2, "edge.node2");
        this.fromLocation = Objects.requireNonNull(this.fromNode.getLocation(), "fromNode.location");
        this.toLocation = Objects.requireNonNull(this.toNode.getLocation(), "toNode.location");
    }

    public TrackNode fromNode() {
        return fromNode;
    }

    public TrackNode toNode() {
        return toNode;
    }

    public TrackEdge edge() {
        return edge;
    }

    public TrackNodeLocation fromLocation() {
        return fromLocation;
    }

    public TrackNodeLocation toLocation() {
        return toLocation;
    }

    public double length() {
        return edge.getLength();
    }

    public boolean isInterDimensional() {
        return edge.isInterDimensional();
    }

    public boolean isTurn() {
        return edge.isTurn();
    }

    /**
     * World position at arc-length distance {@code distFromStart} along this directed edge.
     */
    public Vec3 positionAtDistance(TrackGraph graph, double distFromStart) {
        double len = edge.getLength();
        double t = len > 1.0e-9 ? Math.max(0.0, Math.min(1.0, distFromStart / len)) : 0.0;
        return edge.getPosition(graph, t);
    }

    public Vec3 startDirection() {
        return edge.getDirection(true);
    }

    public Vec3 endDirection() {
        return edge.getDirection(false);
    }

    public boolean canTravelTo(DirectedTrackEdge next) {
        if (next == null) {
            return false;
        }
        return this.edge.canTravelTo(next.edge);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof DirectedTrackEdge other)) {
            return false;
        }
        return fromLocation.equals(other.fromLocation) && toLocation.equals(other.toLocation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fromLocation, toLocation);
    }

    @Override
    public String toString() {
        return "DirectedTrackEdge[" + fromLocation.getLocation() + " -> " + toLocation.getLocation() + "]";
    }
}
