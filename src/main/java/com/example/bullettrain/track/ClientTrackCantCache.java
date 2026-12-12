package com.example.bullettrain.track;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;

/**
 * Side-safe client cache of synced {@link CantEdgeConfig} entries received via {@code SyncTrackCantPayload}.
 *
 * <p>Never imports {@code net.minecraft.client.*} directly; client-only Flywheel rebuild hooks register via
 * {@link #setUpdateListener(Consumer)} during {@code FMLClientSetupEvent}.
 */
public final class ClientTrackCantCache {
    private static final Map<TrackEdgeKey, CantEdgeConfig> ENTRIES = new ConcurrentHashMap<>();
    private static volatile Consumer<Set<TrackEdgeKey>> updateListener;

    private ClientTrackCantCache() {
    }

    public static void setUpdateListener(@Nullable Consumer<Set<TrackEdgeKey>> listener) {
        updateListener = listener;
    }

    public static void applySync(boolean fullReplace, @Nullable ResourceLocation replaceDim, Map<TrackEdgeKey, CantEdgeConfig> updates) {
        if (fullReplace) {
            if (replaceDim == null) {
                ENTRIES.clear();
            } else {
                ENTRIES.keySet().removeIf(k -> k.dimension().equals(replaceDim));
            }
        }
        for (Map.Entry<TrackEdgeKey, CantEdgeConfig> entry : updates.entrySet()) {
            if (entry.getValue() == null) {
                ENTRIES.remove(entry.getKey());
            } else {
                ENTRIES.put(entry.getKey(), entry.getValue());
            }
        }
        Consumer<Set<TrackEdgeKey>> listener = updateListener;
        if (listener != null) {
            listener.accept(Collections.unmodifiableSet(updates.keySet()));
        }
    }

    @Nullable
    public static CantEdgeConfig get(TrackEdgeKey key) {
        return ENTRIES.get(key);
    }

    public static Map<TrackEdgeKey, CantEdgeConfig> snapshot() {
        return Collections.unmodifiableMap(ENTRIES);
    }

    public static void clear() {
        ENTRIES.clear();
    }
}
