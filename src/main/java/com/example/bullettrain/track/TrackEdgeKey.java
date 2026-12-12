package com.example.bullettrain.track;

import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.BezierConnection;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/**
 * Canonical, direction-invariant identifier for an undirected {@link TrackEdge} based on exact integer
 * {@link TrackNodeLocation} coordinates and {@code yOffsetPixels}.
 *
 * <p>Stores node A and node B in strict lexicographical order ({@code A <= B}) so lookups match identically
 * regardless of traversal direction or client/server side without floating-point rounding drift.
 */
public record TrackEdgeKey(
        ResourceLocation dimension,
        int ax,
        int ay,
        int az,
        int ayOff,
        int bx,
        int by,
        int bz,
        int byOff
) {

    public static TrackEdgeKey of(TrackNodeLocation n1, TrackNodeLocation n2) {
        ResourceLocation dim = n1.getDimension() != null
                ? n1.getDimension().location()
                : Level.OVERWORLD.location();
        int x1 = n1.getX();
        int y1 = n1.getY();
        int z1 = n1.getZ();
        int o1 = n1.yOffsetPixels;

        int x2 = n2.getX();
        int y2 = n2.getY();
        int z2 = n2.getZ();
        int o2 = n2.yOffsetPixels;

        if (compareNode(x1, y1, z1, o1, x2, y2, z2, o2) <= 0) {
            return new TrackEdgeKey(dim, x1, y1, z1, o1, x2, y2, z2, o2);
        }
        return new TrackEdgeKey(dim, x2, y2, z2, o2, x1, y1, z1, o1);
    }

    public static TrackEdgeKey of(TrackEdge edge) {
        return of(edge.node1.getLocation(), edge.node2.getLocation());
    }

    /**
     * Constructs a {@link TrackEdgeKey} directly from a {@link BezierConnection} (safe on client without TrackGraph).
     */
    public static TrackEdgeKey fromBezier(ResourceKey<Level> dimension, BezierConnection bc) {
        TrackNodeLocation n1 = new TrackNodeLocation(bc.starts.getFirst()).in(dimension);
        n1.yOffsetPixels = bc.yOffsetAt(bc.starts.getFirst());
        TrackNodeLocation n2 = new TrackNodeLocation(bc.starts.getSecond()).in(dimension);
        n2.yOffsetPixels = bc.yOffsetAt(bc.starts.getSecond());
        return of(n1, n2);
    }

    /**
     * Returns {@code true} if {@code n1 -> n2} matches the canonical {@code A -> B} direction of this key.
     */
    public static boolean isCanonicalDirection(TrackNodeLocation n1, TrackNodeLocation n2) {
        return compareNode(
                n1.getX(), n1.getY(), n1.getZ(), n1.yOffsetPixels,
                n2.getX(), n2.getY(), n2.getZ(), n2.yOffsetPixels
        ) <= 0;
    }

    public static boolean isCanonicalDirection(TrackEdge edge) {
        return isCanonicalDirection(edge.node1.getLocation(), edge.node2.getLocation());
    }

    public static boolean isBezierCanonicalDirection(ResourceKey<Level> dimension, BezierConnection bc) {
        TrackNodeLocation n1 = new TrackNodeLocation(bc.starts.getFirst()).in(dimension);
        n1.yOffsetPixels = bc.yOffsetAt(bc.starts.getFirst());
        TrackNodeLocation n2 = new TrackNodeLocation(bc.starts.getSecond()).in(dimension);
        n2.yOffsetPixels = bc.yOffsetAt(bc.starts.getSecond());
        return isCanonicalDirection(n1, n2);
    }

    public boolean matchesNodeA(TrackNodeLocation n) {
        return n.getX() == ax && n.getY() == ay && n.getZ() == az && n.yOffsetPixels == ayOff;
    }

    public boolean matchesNodeB(TrackNodeLocation n) {
        return n.getX() == bx && n.getY() == by && n.getZ() == bz && n.yOffsetPixels == byOff;
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putString("Dim", dimension.toString());
        tag.putInt("Ax", ax);
        tag.putInt("Ay", ay);
        tag.putInt("Az", az);
        tag.putInt("Ao", ayOff);
        tag.putInt("Bx", bx);
        tag.putInt("By", by);
        tag.putInt("Bz", bz);
        tag.putInt("Bo", byOff);
        return tag;
    }

    public static TrackEdgeKey fromNbt(CompoundTag tag) {
        ResourceLocation dim = ResourceLocation.tryParse(tag.getString("Dim"));
        if (dim == null) {
            dim = Level.OVERWORLD.location();
        }
        return new TrackEdgeKey(
                dim,
                tag.getInt("Ax"),
                tag.getInt("Ay"),
                tag.getInt("Az"),
                tag.getInt("Ao"),
                tag.getInt("Bx"),
                tag.getInt("By"),
                tag.getInt("Bz"),
                tag.getInt("Bo")
        );
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeResourceLocation(dimension);
        buf.writeVarInt(ax);
        buf.writeVarInt(ay);
        buf.writeVarInt(az);
        buf.writeVarInt(ayOff);
        buf.writeVarInt(bx);
        buf.writeVarInt(by);
        buf.writeVarInt(bz);
        buf.writeVarInt(byOff);
    }

    public static TrackEdgeKey read(FriendlyByteBuf buf) {
        return new TrackEdgeKey(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt()
        );
    }

    public String shortLabel() {
        return String.format("(%d,%d,%d)->(%d,%d,%d)", ax, ay, az, bx, by, bz);
    }

    private static int compareNode(int x1, int y1, int z1, int o1, int x2, int y2, int z2, int o2) {
        int c = Integer.compare(x1, x2);
        if (c != 0) return c;
        c = Integer.compare(y1, y2);
        if (c != 0) return c;
        c = Integer.compare(z1, z2);
        if (c != 0) return c;
        return Integer.compare(o1, o2);
    }
}
