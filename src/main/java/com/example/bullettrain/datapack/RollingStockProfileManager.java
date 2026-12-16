package com.example.bullettrain.datapack;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.control.TrainConsistSnapshot;
import com.example.bullettrain.network.SyncRollingStockProfilesPayload;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Server-authoritative datapack manager for {@code data/<ns>/bullet_train/rolling_stock_profiles/*.json}
 * with fail-safe single-line {@code WARN} skipping on malformed JSON, reload generation tracking,
 * {@link OnDatapackSyncEvent} S2C sync, and O(1) per-consist resolution (Phase 3 Stage 3C §1.1).
 *
 * <p>Uses {@link SimplePreparableReloadListener} with explicit {@code try/catch} instead of vanilla
 * {@code SimpleJsonResourceReloadListener#scanDirectory} so syntax-broken external datapack JSON files
 * emit strictly ONE clean {@code WARN} log line without stack-trace {@code ERROR} pollution.
 */
public final class RollingStockProfileManager {

    public static final String DIRECTORY = "bullet_train/rolling_stock_profiles";
    private static final Gson GSON = new GsonBuilder().create();

    public record RawEntry(ResourceLocation fileLocation, @Nullable JsonElement json, @Nullable String parseError) {
    }

    public record PreparedBatch(Map<ResourceLocation, RawEntry> entries) {
    }

    public record ReloadStats(
            long reloadGeneration,
            int totalProfiles,
            int loadedFromDatapack,
            int skippedMalformedCount,
            int clampedFieldCount
    ) {
    }

    public record ClientProfileSummary(
            ResourceLocation id,
            String displayName,
            String defaultVvvfProfile,
            float operationalMaxSpeedBps,
            float maxTiltDeg
    ) {
    }

    private static final Map<ResourceLocation, RollingStockProfile> PROFILES = new ConcurrentHashMap<>();
    private static final Map<UUID, ResourceLocation> CONSIST_ASSIGNMENTS = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, ClientProfileSummary> CLIENT_CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong RELOAD_GENERATION = new AtomicLong(0L);
    private static final AtomicLong CLIENT_SYNC_GENERATION = new AtomicLong(0L);

    private static volatile ReloadStats lastStats = new ReloadStats(0L, 3, 0, 0, 0);

    static {
        seedBuiltInDefaults(PROFILES);
    }

    private RollingStockProfileManager() {
    }

    private static void seedBuiltInDefaults(Map<ResourceLocation, RollingStockProfile> target) {
        target.put(RollingStockProfile.ID_HSR_EMU_DEFAULT, RollingStockProfile.builtInHsrEmuDefault());
        target.put(RollingStockProfile.ID_TILTING_EMU_EXPRESS, RollingStockProfile.builtInTiltingEmuExpress());
        target.put(RollingStockProfile.ID_TILTING_DMU_EXPRESS, RollingStockProfile.builtInTiltingDmuExpress());
    }

    public static void onAddReloadListeners(AddReloadListenerEvent event) {
        event.addListener(new ReloadListener());
    }

    public static void onDatapackSync(OnDatapackSyncEvent event) {
        SyncRollingStockProfilesPayload payload = buildSyncPayload();
        event.getRelevantPlayers().forEach(player -> PacketDistributor.sendToPlayer(player, payload));
    }

    public static SyncRollingStockProfilesPayload buildSyncPayload() {
        List<ClientProfileSummary> list = new ArrayList<>();
        for (RollingStockProfile prof : PROFILES.values()) {
            list.add(new ClientProfileSummary(
                    prof.id(),
                    prof.displayName(),
                    prof.audio().defaultVvvfProfile(),
                    (float) prof.propulsion().operationalMaxSpeedBps(),
                    (float) prof.bogie().maxTiltDeg()
            ));
        }
        list.sort(Comparator.comparing(s -> s.id().toString()));
        return new SyncRollingStockProfilesPayload(RELOAD_GENERATION.get(), list);
    }

    public static void applyClientSync(SyncRollingStockProfilesPayload payload) {
        CLIENT_CACHE.clear();
        for (ClientProfileSummary summary : payload.profiles()) {
            CLIENT_CACHE.put(summary.id(), summary);
        }
        CLIENT_SYNC_GENERATION.set(payload.reloadGeneration());
        CreateBulletTrain.LOGGER.info(
                "[Phase3C] Synced {} rolling stock profile(s) to client (gen={})",
                CLIENT_CACHE.size(),
                payload.reloadGeneration()
        );
    }

    public static long reloadGeneration() {
        return RELOAD_GENERATION.get();
    }

    public static long clientSyncGeneration() {
        return CLIENT_SYNC_GENERATION.get();
    }

    public static ReloadStats lastStats() {
        return lastStats;
    }

    public static Set<ResourceLocation> allProfileIds() {
        return Collections.unmodifiableSet(PROFILES.keySet());
    }

    @Nullable
    public static RollingStockProfile getById(@Nullable ResourceLocation id) {
        if (id == null) {
            return null;
        }
        return PROFILES.get(id);
    }

    @Nullable
    public static ResourceLocation parseProfileId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!norm.contains(":")) {
            norm = CreateBulletTrain.MODID + ":" + norm;
        }
        return ResourceLocation.tryParse(norm);
    }

    public static boolean setConsistProfile(UUID consistId, @Nullable ResourceLocation profileId) {
        if (consistId == null) {
            return false;
        }
        if (profileId == null) {
            CONSIST_ASSIGNMENTS.remove(consistId);
            return true;
        }
        if (!PROFILES.containsKey(profileId)) {
            return false;
        }
        CONSIST_ASSIGNMENTS.put(consistId, profileId);
        return true;
    }

    public static void clearConsistProfile(UUID consistId) {
        if (consistId != null) {
            CONSIST_ASSIGNMENTS.remove(consistId);
        }
    }

    @Nullable
    public static ResourceLocation getAssignedProfileId(UUID consistId) {
        return consistId != null ? CONSIST_ASSIGNMENTS.get(consistId) : null;
    }

    /**
     * Resolves the effective {@link RollingStockProfile} for a consist in O(1):
     * explicit consist assignment -&gt; {@code TrainComputerBlockEntity} persisted profile -&gt;
     * automatic built-in default matched to physical propulsion &amp; bogey tier.
     */
    public static RollingStockProfile resolveForConsist(
            UUID consistId,
            TrainConsistSnapshot.PropulsionMode propulsionMode,
            BogeyTier dominantBogeyTier,
            @Nullable String computerProfileId
    ) {
        ResourceLocation assigned = CONSIST_ASSIGNMENTS.get(consistId);
        if (assigned != null) {
            RollingStockProfile hit = PROFILES.get(assigned);
            if (hit != null) {
                return hit;
            }
        }
        if (computerProfileId != null && !computerProfileId.isBlank()) {
            ResourceLocation parsed = parseProfileId(computerProfileId);
            if (parsed != null) {
                RollingStockProfile hit = PROFILES.get(parsed);
                if (hit != null) {
                    return hit;
                }
            }
        }
        ResourceLocation autoId;
        if (propulsionMode == TrainConsistSnapshot.PropulsionMode.NON_ELECTRIFIED) {
            autoId = RollingStockProfile.ID_TILTING_DMU_EXPRESS;
        } else if (dominantBogeyTier.isTilting()) {
            autoId = RollingStockProfile.ID_TILTING_EMU_EXPRESS;
        } else {
            autoId = RollingStockProfile.ID_HSR_EMU_DEFAULT;
        }
        RollingStockProfile resolved = PROFILES.get(autoId);
        return resolved != null ? resolved : RollingStockProfile.builtInHsrEmuDefault();
    }

    /**
     * Deterministic reload entry point also callable from unit/integration tests.
     */
    public static ReloadStats applyBatch(PreparedBatch batch) {
        Map<ResourceLocation, RollingStockProfile> next = new LinkedHashMap<>();
        seedBuiltInDefaults(next);

        int loaded = 0;
        int skipped = 0;
        int clamped = 0;

        for (Map.Entry<ResourceLocation, RawEntry> entry : batch.entries().entrySet()) {
            ResourceLocation id = entry.getKey();
            RawEntry raw = entry.getValue();
            if (raw.parseError() != null || raw.json() == null) {
                CreateBulletTrain.LOGGER.warn(
                        "[Phase3C] Skipping malformed rolling_stock_profile {} ({}): {}",
                        id,
                        raw.fileLocation(),
                        raw.parseError() != null ? raw.parseError() : "empty JSON"
                );
                skipped++;
                continue;
            }
            try {
                RollingStockProfile baseDefaults = next.getOrDefault(id, RollingStockProfile.builtInHsrEmuDefault());
                RollingStockProfile.ParseResult parsed = RollingStockProfile.parseSafe(id, raw.json(), baseDefaults);
                next.put(id, parsed.profile());
                loaded++;
                clamped += parsed.clampedFieldCount();
                if (!parsed.warnings().isEmpty()) {
                    CreateBulletTrain.LOGGER.warn(
                            "[Phase3C] Sanitized rolling_stock_profile {} ({} adjustment(s)): {}",
                            id,
                            parsed.warnings().size(),
                            String.join("; ", parsed.warnings())
                    );
                }
            } catch (Exception ex) {
                CreateBulletTrain.LOGGER.warn(
                        "[Phase3C] Skipping invalid rolling_stock_profile {}: {}",
                        id,
                        ex.getMessage()
                );
                skipped++;
            }
        }

        PROFILES.clear();
        PROFILES.putAll(next);
        long gen = RELOAD_GENERATION.incrementAndGet();
        ReloadStats stats = new ReloadStats(gen, PROFILES.size(), loaded, skipped, clamped);
        lastStats = stats;

        CreateBulletTrain.LOGGER.info(
                "[Phase3C] Reloaded rolling_stock_profiles (gen={}, total={}, loaded={}, skipped={}, clamped={})",
                gen,
                stats.totalProfiles(),
                stats.loadedFromDatapack(),
                stats.skippedMalformedCount(),
                stats.clampedFieldCount()
        );
        return stats;
    }

    public static void clearAssignments() {
        CONSIST_ASSIGNMENTS.clear();
    }

    public static final class ReloadListener extends SimplePreparableReloadListener<PreparedBatch> {
        @Override
        protected PreparedBatch prepare(ResourceManager resourceManager, ProfilerFiller profiler) {
            FileToIdConverter converter = FileToIdConverter.json(DIRECTORY);
            Map<ResourceLocation, RawEntry> prepared = new LinkedHashMap<>();
            Map<ResourceLocation, Resource> files = converter.listMatchingResources(resourceManager);

            for (Map.Entry<ResourceLocation, Resource> entry : files.entrySet()) {
                ResourceLocation fileLoc = entry.getKey();
                ResourceLocation id = converter.fileToId(fileLoc);
                try (Reader reader = entry.getValue().openAsReader()) {
                    JsonElement json = JsonParser.parseReader(reader);
                    if (json == null || json.isJsonNull()) {
                        prepared.put(id, new RawEntry(fileLoc, null, "JSON document is null or empty"));
                    } else {
                        prepared.put(id, new RawEntry(fileLoc, json, null));
                    }
                } catch (Exception ex) {
                    // Single clean message; NEVER rethrow or log stacktrace ERROR
                    String msg = ex.getClass().getSimpleName() + ": " + (ex.getMessage() != null ? ex.getMessage() : "syntax error");
                    prepared.put(id, new RawEntry(fileLoc, null, msg));
                }
            }
            return new PreparedBatch(prepared);
        }

        @Override
        protected void apply(PreparedBatch batch, ResourceManager resourceManager, ProfilerFiller profiler) {
            applyBatch(batch);
        }
    }
}
