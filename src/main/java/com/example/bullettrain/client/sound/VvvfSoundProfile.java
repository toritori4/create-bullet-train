package com.example.bullettrain.client.sound;

import com.example.bullettrain.CreateBulletTrain;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.Mth;
import net.minecraft.util.profiling.ProfilerFiller;

/**
 * Data-driven VVVF sound profile supporting resource-pack JSON overrides under
 * {@code assets/<ns>/vvvf_profiles/<id>.json} with built-in defaults for {@code vvvf_sic_hsr}
 * and {@code vvvf_gto_tilting} (Spec v1.2 §4.7; Phase 2 Stage 2B §4.1(3)).
 *
 * <p>Side-safe: does not reference client-only Minecraft classes so {@link VvvfSoundState} can evaluate
 * profiles identically on both Dedicated Server verification harnesses and live NeoForge Clients.
 */
public record VvvfSoundProfile(
        String id,
        String displayName,
        float asyncMaxSpeedBps,
        float syncMaxSpeedBps,
        float asyncBasePitch,
        float asyncSlope,
        boolean steppedScale,
        float syncBasePitch,
        float syncSlope,
        float onePulseBasePitch,
        float onePulseSlope,
        float inverterGain,
        float gearGain,
        float aeroThresholdBps
) {
    public static final String ID_SIC_HSR = "vvvf_sic_hsr";
    public static final String ID_GTO_TILTING = "vvvf_gto_tilting";

    public static final VvvfSoundProfile SIC_HSR = new VvvfSoundProfile(
            ID_SIC_HSR,
            "SiC-MOSFET HSR (N700S/E8 Style)",
            14.0f, 34.0f,
            1.10f, 0.025f, false,
            0.72f, 0.036f,
            0.65f, 0.0155f,
            0.72f, 0.65f, 55.0f
    );

    public static final VvvfSoundProfile GTO_TILTING = new VvvfSoundProfile(
            ID_GTO_TILTING,
            "GTO Thyristor Tilting Express (Stepped Scale)",
            16.0f, 36.0f,
            0.62f, 0.055f, true,
            0.68f, 0.038f,
            0.60f, 0.0165f,
            0.85f, 0.70f, 55.0f
    );

    private static final Map<String, VvvfSoundProfile> REGISTRY = new ConcurrentHashMap<>();

    static {
        REGISTRY.put(ID_SIC_HSR, SIC_HSR);
        REGISTRY.put(ID_GTO_TILTING, GTO_TILTING);
    }

    public static VvvfSoundProfile resolve(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return SIC_HSR;
        }
        String norm = rawId.trim().toLowerCase(Locale.ROOT);
        if (norm.contains(":")) {
            norm = norm.substring(norm.indexOf(':') + 1);
        }
        return REGISTRY.getOrDefault(norm, SIC_HSR);
    }

    public static boolean isKnown(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return false;
        }
        String norm = rawId.trim().toLowerCase(Locale.ROOT);
        if (norm.contains(":")) {
            norm = norm.substring(norm.indexOf(':') + 1);
        }
        return REGISTRY.containsKey(norm);
    }

    /**
     * Resource-pack reload listener loading {@code assets/<ns>/vvvf_profiles/*.json} on the client.
     */
    public static final class ReloadListener extends SimpleJsonResourceReloadListener {
        private static final Gson GSON = new GsonBuilder().create();

        public ReloadListener() {
            super(GSON, "vvvf_profiles");
        }

        @Override
        protected void apply(
                Map<ResourceLocation, JsonElement> objects,
                ResourceManager resourceManager,
                ProfilerFiller profiler
        ) {
            REGISTRY.clear();
            REGISTRY.put(ID_SIC_HSR, SIC_HSR);
            REGISTRY.put(ID_GTO_TILTING, GTO_TILTING);
            int loaded = 0;
            for (Map.Entry<ResourceLocation, JsonElement> entry : objects.entrySet()) {
                try {
                    JsonObject obj = GsonHelper.convertToJsonObject(entry.getValue(), "vvvf_profile");
                    String id = GsonHelper.getAsString(obj, "id", entry.getKey().getPath()).toLowerCase(Locale.ROOT);
                    VvvfSoundProfile prof = new VvvfSoundProfile(
                            id,
                            GsonHelper.getAsString(obj, "display_name", id),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "async_max_speed_bps", 14.0f), 4.0f, 35.0f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "sync_max_speed_bps", 34.0f), 12.0f, 65.0f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "async_base_pitch", 1.0f), 0.55f, 1.80f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "async_slope", 0.03f), 0.0f, 0.25f),
                            GsonHelper.getAsBoolean(obj, "stepped_scale", false),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "sync_base_pitch", 0.70f), 0.55f, 1.80f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "sync_slope", 0.035f), 0.0f, 0.25f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "one_pulse_base_pitch", 0.62f), 0.55f, 1.80f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "one_pulse_slope", 0.016f), 0.0f, 0.10f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "inverter_gain", 0.75f), 0.1f, 1.5f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "gear_gain", 0.65f), 0.1f, 1.5f),
                            Mth.clamp(GsonHelper.getAsFloat(obj, "aero_threshold_bps", 55.0f), 20.0f, 90.0f)
                    );
                    REGISTRY.put(id, prof);
                    loaded++;
                } catch (Exception ex) {
                    CreateBulletTrain.LOGGER.warn("[Phase2B] Failed to parse VVVF sound profile {}: {}", entry.getKey(), ex.getMessage());
                }
            }
            CreateBulletTrain.LOGGER.info("[Phase2B] Loaded {} VVVF sound profile(s) ({} total registered)", loaded, REGISTRY.size());
        }
    }
}
