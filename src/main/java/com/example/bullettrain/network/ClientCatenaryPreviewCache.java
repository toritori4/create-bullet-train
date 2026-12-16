package com.example.bullettrain.network;

import javax.annotation.Nullable;

/**
 * Side-safe client preview cache updated by {@link SyncCatenaryPreviewPayload} and read by the
 * client-only {@code CatenaryStringerPreviewRenderer}.
 */
public final class ClientCatenaryPreviewCache {
    @Nullable
    private static volatile SyncCatenaryPreviewPayload current;

    private ClientCatenaryPreviewCache() {
    }

    public static void apply(@Nullable SyncCatenaryPreviewPayload payload) {
        if (payload == null || !payload.active()) {
            current = null;
        } else {
            current = payload;
        }
    }

    @Nullable
    public static SyncCatenaryPreviewPayload current() {
        return current;
    }

    public static void clear() {
        current = null;
    }
}
