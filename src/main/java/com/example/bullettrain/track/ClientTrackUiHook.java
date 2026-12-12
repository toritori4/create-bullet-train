package com.example.bullettrain.track;

import com.simibubi.create.content.trains.track.BezierConnection;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Side-safe indirection allowing common {@link HighSpeedTrackBlock#onWrenched} to open client-only
 * {@code CantConfigScreen} without importing {@code net.minecraft.client.*} into server-loaded classes.
 */
public final class ClientTrackUiHook {

    @FunctionalInterface
    public interface CantScreenOpener {
        void open(Level level, BlockPos anchorPos, @Nullable BezierConnection preferredConnection);
    }

    private static volatile CantScreenOpener opener;

    private ClientTrackUiHook() {
    }

    public static void registerOpener(CantScreenOpener handler) {
        opener = handler;
    }

    public static boolean openCantConfig(Level level, BlockPos anchorPos, @Nullable BezierConnection preferredConnection) {
        CantScreenOpener handler = opener;
        if (handler == null || !level.isClientSide) {
            return false;
        }
        handler.open(level, anchorPos, preferredConnection);
        return true;
    }
}
