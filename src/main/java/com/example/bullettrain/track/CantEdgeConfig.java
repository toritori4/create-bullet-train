package com.example.bullettrain.track;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.config.Phase1Config;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Per-edge cant configuration and 1-hop computed continuous boundary angles (Spec v1.2 §4.2).
 *
 * <p>All angles are stored in radians relative to the canonical {@link TrackEdgeKey} orientation {@code A -> B}.
 * When traversing in reverse ({@code B -> A}), callers negate all three angles and swap {@code start} / {@code end}.
 */
public record CantEdgeConfig(
        double startCantRad,
        double midCantRad,
        double endCantRad,
        double transitionLength,
        BoundaryMode boundaryMode,
        boolean startTurnoutForcedZero,
        boolean endTurnoutForcedZero,
        boolean intersectionForcedZero,
        double sharpestCurvature,
        double edgeLength
) {

    public enum BoundaryMode {
        /** Continuous across same-sign degree-2 curves; zero at straights, dead-ends, S-curves, turnouts, intersections. */
        AUTO,
        /** Forces both endpoints of this edge to 0 rad regardless of neighbors. */
        ZERO,
        /** Requests continuous blending whenever geometrically same-sign and non-turnout/non-intersection. */
        CONTINUOUS;

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static BoundaryMode fromOrdinalSafe(int ord) {
            BoundaryMode[] vals = values();
            if (ord < 0 || ord >= vals.length) {
                return AUTO;
            }
            return vals[ord];
        }

        public static BoundaryMode parseSafe(String raw) {
            if (raw == null) {
                return AUTO;
            }
            for (BoundaryMode m : values()) {
                if (m.name().equalsIgnoreCase(raw.trim())) {
                    return m;
                }
            }
            return AUTO;
        }
    }

    public static CantEdgeConfig flatDefault(double edgeLength) {
        return new CantEdgeConfig(
                0.0,
                0.0,
                0.0,
                Phase1Config.cantDefaultTransitionLength(),
                BoundaryMode.AUTO,
                false,
                false,
                false,
                0.0,
                edgeLength
        );
    }

    public boolean isZeroCant() {
        return Math.abs(startCantRad) < 1.0e-5
                && Math.abs(midCantRad) < 1.0e-5
                && Math.abs(endCantRad) < 1.0e-5;
    }

    public boolean anyTurnoutOrIntersection() {
        return startTurnoutForcedZero || endTurnoutForcedZero || intersectionForcedZero;
    }

    /**
     * Evaluates cant angle (rad) oriented along the traversal direction indicated by {@code canonicalDirection}.
     *
     * @param canonicalDirection {@code true} if traversing {@code A -> B}, {@code false} for {@code B -> A}.
     * @param sFromTravelStart   distance (blocks) from the start of traversal along this edge ({@code [0, edgeLength]}).
     */
    public double evaluateDirectedCantRad(boolean canonicalDirection, double sFromTravelStart) {
        if (canonicalDirection) {
            return CantMath.evaluateCantRad(startCantRad, midCantRad, endCantRad, transitionLength, edgeLength, sFromTravelStart);
        }
        return CantMath.evaluateCantRad(-endCantRad, -midCantRad, -startCantRad, transitionLength, edgeLength, sFromTravelStart);
    }

    /**
     * Evaluates longitudinal roll slope {@code dtheta/ds} (rad/block) along the traversal direction.
     */
    public double evaluateDirectedSlopeRadPerBlock(boolean canonicalDirection, double sFromTravelStart) {
        if (canonicalDirection) {
            return CantMath.evaluateCantSlopeRadPerBlock(startCantRad, midCantRad, endCantRad, transitionLength, edgeLength, sFromTravelStart);
        }
        return CantMath.evaluateCantSlopeRadPerBlock(-endCantRad, -midCantRad, -startCantRad, transitionLength, edgeLength, sFromTravelStart);
    }

    public double maxAbsSlopeRadPerBlock() {
        return CantMath.maxAbsCantSlopeRadPerBlock(startCantRad, midCantRad, endCantRad, transitionLength, edgeLength);
    }

    public double rollRateSpeedLimitBps() {
        return CantMath.maxSpeedForRollRate(maxAbsSlopeRadPerBlock());
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putDouble("StartCant", startCantRad);
        tag.putDouble("MidCant", midCantRad);
        tag.putDouble("EndCant", endCantRad);
        tag.putDouble("Lt", transitionLength);
        tag.putString("Mode", boundaryMode.wireName());
        tag.putBoolean("StartTurnout", startTurnoutForcedZero);
        tag.putBoolean("EndTurnout", endTurnoutForcedZero);
        tag.putBoolean("Intersection", intersectionForcedZero);
        tag.putDouble("SharpestK", sharpestCurvature);
        tag.putDouble("Len", edgeLength);
        return tag;
    }

    public static CantEdgeConfig fromNbt(CompoundTag tag) {
        return new CantEdgeConfig(
                tag.getDouble("StartCant"),
                tag.getDouble("MidCant"),
                tag.getDouble("EndCant"),
                Math.max(1.0, tag.getDouble("Lt")),
                BoundaryMode.parseSafe(tag.getString("Mode")),
                tag.getBoolean("StartTurnout"),
                tag.getBoolean("EndTurnout"),
                tag.getBoolean("Intersection"),
                tag.getDouble("SharpestK"),
                tag.getDouble("Len")
        );
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeDouble(startCantRad);
        buf.writeDouble(midCantRad);
        buf.writeDouble(endCantRad);
        buf.writeDouble(transitionLength);
        buf.writeVarInt(boundaryMode.ordinal());
        buf.writeBoolean(startTurnoutForcedZero);
        buf.writeBoolean(endTurnoutForcedZero);
        buf.writeBoolean(intersectionForcedZero);
        buf.writeDouble(sharpestCurvature);
        buf.writeDouble(edgeLength);
    }

    public static CantEdgeConfig read(FriendlyByteBuf buf) {
        return new CantEdgeConfig(
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                BoundaryMode.fromOrdinalSafe(buf.readVarInt()),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readDouble(),
                buf.readDouble()
        );
    }
}
