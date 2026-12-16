package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.item.CatenaryStringerState;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * Client-to-server action packet for {@code bullet_train:catenary_stringer}:
 * curved Bezier selection ({@code TrackBlockOutline.result}), settings updates, confirm, cancel, and Undo.
 */
public record CatenaryStringerActionPayload(
        Action action,
        BlockPos anchorPos,
        BlockPos curveTarget,
        int curveSegment,
        double hitX,
        double hitY,
        double hitZ,
        CatenaryStringerState.ConnectionMode connectionMode,
        CatenaryStringerState.SupportMode supportMode,
        int wireHeightOffset
) implements CustomPacketPayload {

    public enum Action {
        SELECT_BEZIER_POINT,
        UPDATE_SETTINGS,
        CONFIRM_DEPLOY,
        CANCEL_SELECTION,
        UNDO_LAST
    }

    public static final Type<CatenaryStringerActionPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "catenary_stringer_action"));

    public static final StreamCodec<ByteBuf, CatenaryStringerActionPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public CatenaryStringerActionPayload decode(ByteBuf buf) {
            int actOrd = ByteBufCodecs.VAR_INT.decode(buf);
            Action act = Action.values()[Math.floorMod(actOrd, Action.values().length)];
            BlockPos anchor = BlockPos.STREAM_CODEC.decode(buf);
            BlockPos target = BlockPos.STREAM_CODEC.decode(buf);
            int seg = ByteBufCodecs.VAR_INT.decode(buf);
            double hx = buf.readDouble();
            double hy = buf.readDouble();
            double hz = buf.readDouble();
            CatenaryStringerState.ConnectionMode conn = CatenaryStringerState.ConnectionMode.STREAM_CODEC.decode(buf);
            CatenaryStringerState.SupportMode sup = CatenaryStringerState.SupportMode.STREAM_CODEC.decode(buf);
            int height = ByteBufCodecs.VAR_INT.decode(buf);
            return new CatenaryStringerActionPayload(act, anchor, target, seg, hx, hy, hz, conn, sup, height);
        }

        @Override
        public void encode(ByteBuf buf, CatenaryStringerActionPayload value) {
            ByteBufCodecs.VAR_INT.encode(buf, value.action().ordinal());
            BlockPos.STREAM_CODEC.encode(buf, value.anchorPos());
            BlockPos.STREAM_CODEC.encode(buf, value.curveTarget());
            ByteBufCodecs.VAR_INT.encode(buf, value.curveSegment());
            buf.writeDouble(value.hitX());
            buf.writeDouble(value.hitY());
            buf.writeDouble(value.hitZ());
            CatenaryStringerState.ConnectionMode.STREAM_CODEC.encode(buf, value.connectionMode());
            CatenaryStringerState.SupportMode.STREAM_CODEC.encode(buf, value.supportMode());
            ByteBufCodecs.VAR_INT.encode(buf, value.wireHeightOffset());
        }
    };

    public static CatenaryStringerActionPayload selectBezier(BlockPos bePos, BlockPos curveTarget, int segment, Vec3 hit) {
        return new CatenaryStringerActionPayload(
                Action.SELECT_BEZIER_POINT,
                bePos.immutable(),
                curveTarget.immutable(),
                segment,
                hit.x, hit.y, hit.z,
                CatenaryStringerState.ConnectionMode.NORMAL,
                CatenaryStringerState.SupportMode.AUTO_TUNNEL,
                CatenaryStringerState.DEFAULT_WIRE_HEIGHT
        );
    }

    public static CatenaryStringerActionPayload updateSettings(
            CatenaryStringerState.ConnectionMode conn,
            CatenaryStringerState.SupportMode sup,
            int heightOffset
    ) {
        return new CatenaryStringerActionPayload(
                Action.UPDATE_SETTINGS,
                BlockPos.ZERO,
                BlockPos.ZERO,
                0,
                0.0, 0.0, 0.0,
                conn, sup, heightOffset
        );
    }

    public static CatenaryStringerActionPayload undoLast() {
        return new CatenaryStringerActionPayload(
                Action.UNDO_LAST,
                BlockPos.ZERO,
                BlockPos.ZERO,
                0,
                0.0, 0.0, 0.0,
                CatenaryStringerState.ConnectionMode.NORMAL,
                CatenaryStringerState.SupportMode.AUTO_TUNNEL,
                CatenaryStringerState.DEFAULT_WIRE_HEIGHT
        );
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
