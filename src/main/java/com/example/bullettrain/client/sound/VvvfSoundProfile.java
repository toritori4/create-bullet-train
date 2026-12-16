package com.example.bullettrain.client.sound;

import com.example.bullettrain.CreateBulletTrain;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.Mth;
import net.minecraft.util.profiling.ProfilerFiller;

/**
 * Data-driven VVVF sound profile supporting external resource-pack JSON additions &amp; overrides under
 * {@code assets/<ns>/vvvf_profiles/<id>.json} with built-in defaults for {@code bullet_train:vvvf_sic_hsr}
 * and {@code bullet_train:vvvf_gto_tilting} (Spec v1.2 §4.7; Phase 2 Stage 2B §4.1(3); Phase 3 Stage 3C §1.2).
 *
 * <p>Stage 3C hardening:
 * <ul>
 *   <li>Full {@code namespace:path} keying so external packs ({@code custom_pack:vvvf_custom_igbt}) never
 *       collide with built-in profiles while preserving backwards-compatible short IDs ({@code vvvf_sic_hsr}).</li>
 *   <li>Explicit {@link Float#isFinite(float)} validation BEFORE clamping so {@code NaN}/{@code Infinity}
 *       cannot leak through {@code Mth.clamp} into OpenAL pitch or gain.</li>
 *   <li>Strict OpenAL pitch clamping into {@code [0.55, 1.95]} and optional custom sound event ID lookup
 *       against {@link BuiltInRegistries#SOUND_EVENT} with safe built-in fallback.</li>
 *   <li>Self-managed {@link SimplePreparableReloadListener} emitting strictly ONE {@code LOGGER.warn} line
 *       for malformed JSON without stack-trace {@code ERROR} spam.</li>
 * </ul>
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
        float aeroThresholdBps,
        @Nullable ResourceLocation customAsyncSound,
        @Nullable ResourceLocation customSyncSound,
        @Nullable ResourceLocation customOnePulseSound
) {
    public static final String ID_SIC_HSR = "vvvf_sic_hsr";
    public static final String ID_GTO_TILTING = "vvvf_gto_tilting";
    public static final String CANONICAL_SIC_HSR = "bullet_train:vvvf_sic_hsr";
    public static final String CANONICAL_GTO_TILTING = "bullet_train:vvvf_gto_tilting";

    public static final float MIN_OPENAL_PITCH = 0.55f;
    public static final float MAX_OPENAL_PITCH = 1.95f;

    public static final VvvfSoundProfile SIC_HSR = new VvvfSoundProfile(
            CANONICAL_SIC_HSR,
            "SiC-MOSFET HSR (N700S/E8 Style)",
            14.0f, 34.0f,
            1.10f, 0.025f, false,
            0.72f, 0.036f,
            0.65f, 0.0155f,
            0.72f, 0.65f, 55.0f,
            null, null, null
    );

    public static final VvvfSoundProfile GTO_TILTING = new VvvfSoundProfile(
            CANONICAL_GTO_TILTING,
            "GTO Thyristor Tilting Express (Stepped Scale)",
            16.0f, 36.0f,
            0.62f, 0.055f, true,
            0.68f, 0.038f,
            0.60f, 0.0165f,
            0.85f, 0.70f, 55.0f,
            null, null, null
    );

    public record ParseOutcome(
            VvvfSoundProfile profile,
            int clampedFields,
            List<String> warnings
    ) {
    }

    public record ReloadStats(
            long reloadGeneration,
            int totalProfiles,
            int loadedFromPacks,
            int skippedMalformedCount,
            int clampedFieldCount
    ) {
    }

    public record RawEntry(ResourceLocation fileLocation, @Nullable JsonElement json, @Nullable String parseError) {
    }

    private static final Map<String, VvvfSoundProfile> REGISTRY = new ConcurrentHashMap<>();
    private static final AtomicLong RELOAD_GENERATION = new AtomicLong(0L);
    private static volatile ReloadStats lastStats = new ReloadStats(0L, 2, 0, 0, 0);

    static {
        seedBuiltIns(REGISTRY);
    }

    private static void seedBuiltIns(Map<String, VvvfSoundProfile> target) {
        target.put(CANONICAL_SIC_HSR, SIC_HSR);
        target.put(CANONICAL_GTO_TILTING, GTO_TILTING);
    }

    public static String canonicalizeId(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return CANONICAL_SIC_HSR;
        }
        String norm = rawId.trim().toLowerCase(Locale.ROOT);
        if (!norm.contains(":")) {
            norm = CreateBulletTrain.MODID + ":" + norm;
        }
        return norm;
    }

    public static VvvfSoundProfile resolve(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return SIC_HSR;
        }
        String norm = rawId.trim().toLowerCase(Locale.ROOT);
        if (norm.contains(":")) {
            VvvfSoundProfile exact = REGISTRY.get(norm);
            if (exact != null) {
                return exact;
            }
            return SIC_HSR;
        }
        // Backwards-compatible bare ID: prefer bullet_train:<id>, then unique external path match
        VvvfSoundProfile builtInHit = REGISTRY.get(CreateBulletTrain.MODID + ":" + norm);
        if (builtInHit != null) {
            return builtInHit;
        }
        String suffix = ":" + norm;
        for (Map.Entry<String, VvvfSoundProfile> entry : REGISTRY.entrySet()) {
            if (entry.getKey().endsWith(suffix)) {
                return entry.getValue();
            }
        }
        return SIC_HSR;
    }

    public static boolean isKnown(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return false;
        }
        String norm = rawId.trim().toLowerCase(Locale.ROOT);
        if (norm.contains(":")) {
            return REGISTRY.containsKey(norm);
        }
        if (REGISTRY.containsKey(CreateBulletTrain.MODID + ":" + norm)) {
            return true;
        }
        String suffix = ":" + norm;
        for (String key : REGISTRY.keySet()) {
            if (key.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    public static Set<String> allIds() {
        return Collections.unmodifiableSet(REGISTRY.keySet());
    }

    public static long reloadGeneration() {
        return RELOAD_GENERATION.get();
    }

    public static ReloadStats lastStats() {
        return lastStats;
    }

    /**
     * Parses a single JSON element into a strictly validated, OpenAL-safe {@link VvvfSoundProfile}.
     */
    public static ParseOutcome parseSafe(ResourceLocation resourceId, JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("VVVF profile root must be a JSON object");
        }
        JsonObject obj = root.getAsJsonObject();
        List<String> warnings = new ArrayList<>();
        int[] clamped = new int[]{0};

        // Determine canonical namespace:path key (resource location namespace takes priority for isolation)
        String declaredId = readStringSafe(obj, "id", resourceId.getPath(), 64, warnings);
        String canonicalKey;
        if (declaredId.contains(":")) {
            ResourceLocation parsedDecl = ResourceLocation.tryParse(declaredId.toLowerCase(Locale.ROOT));
            canonicalKey = parsedDecl != null ? parsedDecl.toString() : resourceId.toString();
        } else {
            canonicalKey = resourceId.getNamespace() + ":" + declaredId.toLowerCase(Locale.ROOT);
        }

        String displayName = readStringSafe(obj, "display_name", canonicalKey, 96, warnings);
        float asyncMax = readClampedFloat(obj, "async_max_speed_bps", 14.0f, 4.0f, 35.0f, warnings, clamped);
        float syncMax = readClampedFloat(obj, "sync_max_speed_bps", 34.0f, 12.0f, 65.0f, warnings, clamped);
        if (syncMax < asyncMax + 4.0f) {
            syncMax = Math.min(65.0f, asyncMax + 4.0f);
            warnings.add("Adjusted sync_max_speed_bps to remain >= async_max_speed_bps + 4.0 (" + syncMax + ")");
            clamped[0]++;
        }

        float asyncPitch = readClampedFloat(obj, "async_base_pitch", 1.0f, MIN_OPENAL_PITCH, MAX_OPENAL_PITCH, warnings, clamped);
        float asyncSlope = readClampedFloat(obj, "async_slope", 0.03f, 0.0f, 0.25f, warnings, clamped);
        boolean stepped = readBooleanSafe(obj, "stepped_scale", false, warnings, clamped);
        float syncPitch = readClampedFloat(obj, "sync_base_pitch", 0.70f, MIN_OPENAL_PITCH, MAX_OPENAL_PITCH, warnings, clamped);
        float syncSlope = readClampedFloat(obj, "sync_slope", 0.035f, 0.0f, 0.25f, warnings, clamped);
        float onePulsePitch = readClampedFloat(obj, "one_pulse_base_pitch", 0.62f, MIN_OPENAL_PITCH, MAX_OPENAL_PITCH, warnings, clamped);
        float onePulseSlope = readClampedFloat(obj, "one_pulse_slope", 0.016f, 0.0f, 0.10f, warnings, clamped);
        float inverterGain = readClampedFloat(obj, "inverter_gain", 0.75f, 0.1f, 1.5f, warnings, clamped);
        float gearGain = readClampedFloat(obj, "gear_gain", 0.65f, 0.1f, 1.5f, warnings, clamped);
        float aeroThreshold = readClampedFloat(obj, "aero_threshold_bps", 55.0f, 20.0f, 90.0f, warnings, clamped);

        ResourceLocation customAsync = readSoundEventSafe(obj, "async_sound", warnings, clamped);
        ResourceLocation customSync = readSoundEventSafe(obj, "sync_sound", warnings, clamped);
        ResourceLocation customOnePulse = readSoundEventSafe(obj, "one_pulse_sound", warnings, clamped);

        VvvfSoundProfile profile = new VvvfSoundProfile(
                canonicalKey,
                displayName,
                asyncMax,
                syncMax,
                asyncPitch,
                asyncSlope,
                stepped,
                syncPitch,
                syncSlope,
                onePulsePitch,
                onePulseSlope,
                inverterGain,
                gearGain,
                aeroThreshold,
                customAsync,
                customSync,
                customOnePulse
        );
        return new ParseOutcome(profile, clamped[0], List.copyOf(warnings));
    }

    /**
     * Programmatic single-entry validator/registrar used by Stage 3C test commands to validate malformed
     * and custom external VVVF profile JSON on headless Dedicated Servers as well as live clients.
     */
    public static boolean registerFromRawJson(ResourceLocation id, String rawJson, List<String> outNotes) {
        try {
            JsonElement parsed = JsonParser.parseString(rawJson);
            ParseOutcome outcome = parseSafe(id, parsed);
            REGISTRY.put(outcome.profile().id(), outcome.profile());
            outNotes.addAll(outcome.warnings());
            if (!outcome.warnings().isEmpty()) {
                CreateBulletTrain.LOGGER.warn(
                        "[Phase3C] Sanitized VVVF profile {} ({} adjustment(s)): {}",
                        id,
                        outcome.warnings().size(),
                        String.join("; ", outcome.warnings())
                );
            }
            return true;
        } catch (Exception ex) {
            String msg = ex.getClass().getSimpleName() + ": " + (ex.getMessage() != null ? ex.getMessage() : "syntax error");
            outNotes.add(msg);
            CreateBulletTrain.LOGGER.warn("[Phase3C] Skipping malformed VVVF profile {}: {}", id, msg);
            return false;
        }
    }

    public static void resetToBuiltIns() {
        REGISTRY.clear();
        seedBuiltIns(REGISTRY);
    }

    private static String readStringSafe(
            JsonObject obj,
            String key,
            String defaultVal,
            int maxLen,
            List<String> warnings
    ) {
        if (!obj.has(key)) {
            return defaultVal;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            warnings.add("Field '" + key + "' not a string; fallback to default");
            return defaultVal;
        }
        String raw = el.getAsString().trim();
        if (raw.isEmpty()) {
            return defaultVal;
        }
        return raw.length() > maxLen ? raw.substring(0, maxLen) : raw;
    }

    private static boolean readBooleanSafe(
            JsonObject obj,
            String key,
            boolean defaultVal,
            List<String> warnings,
            int[] clamped
    ) {
        if (!obj.has(key)) {
            return defaultVal;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            warnings.add("Field '" + key + "' not a boolean; fallback to " + defaultVal);
            clamped[0]++;
            return defaultVal;
        }
        return el.getAsBoolean();
    }

    private static float readClampedFloat(
            JsonObject obj,
            String key,
            float defaultVal,
            float minVal,
            float maxVal,
            List<String> warnings,
            int[] clamped
    ) {
        if (!obj.has(key)) {
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            warnings.add("Field '" + key + "' not numeric; fallback to " + defaultVal);
            clamped[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        JsonPrimitive prim = el.getAsJsonPrimitive();
        float val;
        try {
            if (prim.isNumber()) {
                val = prim.getAsFloat();
            } else if (prim.isString()) {
                val = Float.parseFloat(prim.getAsString().trim());
            } else {
                warnings.add("Field '" + key + "' invalid type; fallback to " + defaultVal);
                clamped[0]++;
                return Mth.clamp(defaultVal, minVal, maxVal);
            }
        } catch (NumberFormatException ex) {
            warnings.add("Field '" + key + "' unparseable float; fallback to " + defaultVal);
            clamped[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        if (!Float.isFinite(val)) {
            warnings.add("Field '" + key + "' non-finite (" + val + "); fallback to " + defaultVal);
            clamped[0]++;
            return Mth.clamp(defaultVal, minVal, maxVal);
        }
        if (val < minVal || val > maxVal) {
            float fixed = Mth.clamp(val, minVal, maxVal);
            warnings.add("Field '" + key + "' out of range (" + val + ") clamped to " + fixed);
            clamped[0]++;
            return fixed;
        }
        return val;
    }

    @Nullable
    private static ResourceLocation readSoundEventSafe(
            JsonObject obj,
            String key,
            List<String> warnings,
            int[] clamped
    ) {
        if (!obj.has(key)) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            warnings.add("Field '" + key + "' invalid sound event type; fallback to built-in sound");
            clamped[0]++;
            return null;
        }
        String raw = el.getAsString().trim();
        if (raw.isEmpty()) {
            return null;
        }
        ResourceLocation parsed = ResourceLocation.tryParse(raw);
        if (parsed == null || !BuiltInRegistries.SOUND_EVENT.containsKey(parsed)) {
            warnings.add("Missing/unknown sound event '" + raw + "' for '" + key + "'; fallback to built-in sound");
            clamped[0]++;
            return null;
        }
        return parsed;
    }

    /**
     * Client resource-pack reload listener loading {@code assets/<ns>/vvvf_profiles/*.json}.
     * Uses explicit {@link SimplePreparableReloadListener} try/catch to emit strictly 1 {@code WARN} line
     * on broken JSON without triggering vanilla {@code ERROR} stack traces.
     */
    public static final class ReloadListener extends SimplePreparableReloadListener<Map<ResourceLocation, RawEntry>> {
        @Override
        protected Map<ResourceLocation, RawEntry> prepare(ResourceManager resourceManager, ProfilerFiller profiler) {
            FileToIdConverter converter = FileToIdConverter.json("vvvf_profiles");
            Map<ResourceLocation, RawEntry> out = new LinkedHashMap<>();
            Map<ResourceLocation, Resource> files = converter.listMatchingResources(resourceManager);
            for (Map.Entry<ResourceLocation, Resource> entry : files.entrySet()) {
                ResourceLocation fileLoc = entry.getKey();
                ResourceLocation id = converter.fileToId(fileLoc);
                try (Reader reader = entry.getValue().openAsReader()) {
                    JsonElement json = JsonParser.parseReader(reader);
                    if (json == null || json.isJsonNull()) {
                        out.put(id, new RawEntry(fileLoc, null, "JSON document is null or empty"));
                    } else {
                        out.put(id, new RawEntry(fileLoc, json, null));
                    }
                } catch (Exception ex) {
                    String msg = ex.getClass().getSimpleName() + ": " + (ex.getMessage() != null ? ex.getMessage() : "syntax error");
                    out.put(id, new RawEntry(fileLoc, null, msg));
                }
            }
            return out;
        }

        @Override
        protected void apply(
                Map<ResourceLocation, RawEntry> objects,
                ResourceManager resourceManager,
                ProfilerFiller profiler
        ) {
            Map<String, VvvfSoundProfile> next = new LinkedHashMap<>();
            seedBuiltIns(next);
            int loaded = 0;
            int skipped = 0;
            int clamped = 0;
            for (Map.Entry<ResourceLocation, RawEntry> entry : objects.entrySet()) {
                ResourceLocation id = entry.getKey();
                RawEntry raw = entry.getValue();
                if (raw.parseError() != null || raw.json() == null) {
                    CreateBulletTrain.LOGGER.warn(
                            "[Phase3C] Skipping malformed VVVF sound profile {} ({}): {}",
                            id,
                            raw.fileLocation(),
                            raw.parseError() != null ? raw.parseError() : "empty JSON"
                    );
                    skipped++;
                    continue;
                }
                try {
                    ParseOutcome outcome = parseSafe(id, raw.json());
                    next.put(outcome.profile().id(), outcome.profile());
                    loaded++;
                    clamped += outcome.clampedFields();
                    if (!outcome.warnings().isEmpty()) {
                        CreateBulletTrain.LOGGER.warn(
                                "[Phase3C] Sanitized VVVF sound profile {} ({} adjustment(s)): {}",
                                id,
                                outcome.warnings().size(),
                                String.join("; ", outcome.warnings())
                        );
                    }
                } catch (Exception ex) {
                    CreateBulletTrain.LOGGER.warn("[Phase3C] Skipping invalid VVVF sound profile {}: {}", id, ex.getMessage());
                    skipped++;
                }
            }
            REGISTRY.clear();
            REGISTRY.putAll(next);
            long gen = RELOAD_GENERATION.incrementAndGet();
            lastStats = new ReloadStats(gen, REGISTRY.size(), loaded, skipped, clamped);
            CreateBulletTrain.LOGGER.info(
                    "[Phase3C] Loaded {} VVVF sound profile(s) (gen={}, total={}, skipped={}, clamped={})",
                    loaded,
                    gen,
                    REGISTRY.size(),
                    skipped,
                    clamped
            );
        }
    }
}
