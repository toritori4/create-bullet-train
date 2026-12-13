package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;

/**
 * Per-tick Stage 2A CSV telemetry logger writing {@code run/logs/bullet_train/phase2a/<test_id>_run<N>.csv}.
 *
 * <p>Records {@code substeps=3} accounting, {@code consist_cars >= 6}, unmanned run verification
 * ({@code players_online == 0}), strict control priority layers ({@code [1] Protection > [2] ATC > [3] ATO/Manual}),
 * {@code TrainComputer} 3-axis status &amp; Server-Side EB latch, ATO station stopping error, and Digital ATC
 * block occupancy &amp; zero-miss transponder crossings.
 */
public final class Phase2aTelemetryLogger {
    public static final String HEADER =
            "obs_tick,apply_tick,cmd_id,cmd_gen,cmd_status,"
                    + "substep_count,substeps_applied,duplicate_substep_count,"
                    + "consist_cars,players_online,unmanned_run,"
                    + "speed_bps,tip_s,tail_s,permit_end_s,d_ready,env_v,all_cars_tier1_covered,sticky_permit_revoked,"
                    + "active_control_layer,engine_limit_bps,atc_limit_bps,ato_target_bps,effective_limit_bps,"
                    + "applied_traction,applied_brake,effective_decel_bps2,"
                    + "has_computer,computer_rpm,computer_su_ok,backup_source,backup_remaining_s,"
                    + "su_lost,comm_lost,eb_latched,eb_latch_reason,eb_stable_recovery_ticks,eb_reset_count,"
                    + "atc_operational,ato_operational,"
                    + "ato_enabled,ato_phase,station_target_s,station_distance_b,station_stop_error_b,ato_stopped_at_target,"
                    + "lead_train_dist_b,active_tsr_bps,dead_section_notice,ato_pass_mode,grade_warning_pct,"
                    + "transponder_pass_count,last_transponder_mode,last_transponder_redstone,"
                    + "effective_loaded_chunks,tick_ms,bench_tag";

    private final Object lock = new Object();
    @Nullable
    private BufferedWriter writer;
    @Nullable
    private Path currentFile;
    @Nullable
    private String activeTestId;
    private int activeRunNo;
    private long rowsWritten;
    private long lastLoggedApplyTick = Long.MIN_VALUE;

    public boolean isRecording() {
        synchronized (lock) {
            return writer != null;
        }
    }

    @Nullable
    public Path currentFile() {
        synchronized (lock) {
            return currentFile;
        }
    }

    @Nullable
    public String activeTestId() {
        synchronized (lock) {
            return activeTestId;
        }
    }

    public int activeRunNo() {
        synchronized (lock) {
            return activeRunNo;
        }
    }

    public long rowsWritten() {
        synchronized (lock) {
            return rowsWritten;
        }
    }

    public Path start(MinecraftServer server, String testId, int runNo) throws IOException {
        synchronized (lock) {
            stopInternal();
            String safeTestId = sanitizeTestId(testId);
            Path logDir = server.getServerDirectory().resolve("logs").resolve("bullet_train").resolve("phase2a");
            Files.createDirectories(logDir);
            Path file = logDir.resolve(safeTestId + "_run" + runNo + ".csv");
            BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            bw.write(HEADER);
            bw.newLine();
            bw.flush();
            this.writer = bw;
            this.currentFile = file;
            this.activeTestId = safeTestId;
            this.activeRunNo = runNo;
            this.rowsWritten = 0L;
            this.lastLoggedApplyTick = Long.MIN_VALUE;
            CreateBulletTrain.LOGGER.info("[Phase2A] Started telemetry recording: {}", file.toAbsolutePath());
            return file;
        }
    }

    @Nullable
    public Path stop() {
        synchronized (lock) {
            return stopInternal();
        }
    }

    @Nullable
    private Path stopInternal() {
        Path finished = this.currentFile;
        if (this.writer != null) {
            try {
                this.writer.flush();
                this.writer.close();
            } catch (IOException e) {
                CreateBulletTrain.LOGGER.warn("[Phase2A] Failed closing telemetry CSV {}", finished, e);
            }
            CreateBulletTrain.LOGGER.info(
                    "[Phase2A] Stopped telemetry recording: {} ({} rows)",
                    finished != null ? finished.toAbsolutePath() : "none",
                    rowsWritten
            );
        }
        this.writer = null;
        this.currentFile = null;
        this.activeTestId = null;
        this.activeRunNo = 0;
        this.lastLoggedApplyTick = Long.MIN_VALUE;
        return finished;
    }

    public void recordTick(
            long obsTick,
            long applyTick,
            long cmdId,
            long cmdGen,
            TrainPhysicsBridge.CommandStatus cmdStatus,
            int substepCount,
            int substepsApplied,
            int duplicateSubstepCount,
            int consistCars,
            int playersOnline,
            boolean unmannedRun,
            double speedBps,
            double tipS,
            double tailS,
            double permitEndS,
            double dReady,
            double envV,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            String activeControlLayer,
            double engineLimitBps,
            double atcLimitBps,
            double atoTargetBps,
            double effectiveLimitBps,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2,
            boolean hasComputer,
            double computerRpm,
            boolean computerSuOk,
            String backupSource,
            double backupRemainingS,
            boolean suLost,
            boolean commLost,
            boolean ebLatched,
            String ebLatchReason,
            int ebStableRecoveryTicks,
            int ebResetCount,
            boolean atcOperational,
            boolean atoOperational,
            boolean atoEnabled,
            String atoPhase,
            double stationTargetS,
            double stationDistanceB,
            double stationStopErrorB,
            boolean atoStoppedAtTarget,
            double leadTrainDistB,
            double activeTsrBps,
            boolean deadSectionNotice,
            boolean atoPassMode,
            double gradeWarningPct,
            long transponderPassCount,
            String lastTransponderMode,
            int lastTransponderRedstone,
            int effectiveLoadedChunks,
            double tickMs,
            String benchTag
    ) {
        synchronized (lock) {
            if (writer == null) {
                return;
            }
            if (applyTick == lastLoggedApplyTick) {
                return;
            }
            lastLoggedApplyTick = applyTick;
            try {
                writer.write(String.format(
                        Locale.ROOT,
                        "%d,%d,%d,%d,%s,"
                                + "%d,%d,%d,"
                                + "%d,%d,%s,"
                                + "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%d,"
                                + "%s,%.4f,%.4f,%.4f,%.4f,"
                                + "%.4f,%.4f,%.4f,"
                                + "%s,%.2f,%s,%s,%.2f,"
                                + "%s,%s,%s,%s,%d,%d,"
                                + "%s,%s,"
                                + "%s,%s,%.4f,%.4f,%.4f,%s,"
                                + "%.4f,%.4f,%s,%s,%.2f,"
                                + "%d,%s,%d,"
                                + "%d,%.3f,%s",
                        obsTick,
                        applyTick,
                        cmdId,
                        cmdGen,
                        cmdStatus.name(),
                        substepCount,
                        substepsApplied,
                        duplicateSubstepCount,
                        consistCars,
                        playersOnline,
                        unmannedRun,
                        speedBps,
                        tipS,
                        tailS,
                        permitEndS,
                        dReady,
                        envV,
                        allCarsTier1Covered,
                        stickyPermitRevoked,
                        sanitizeField(activeControlLayer),
                        finiteCap(engineLimitBps),
                        finiteCap(atcLimitBps),
                        finiteCap(atoTargetBps),
                        finiteCap(effectiveLimitBps),
                        appliedTraction,
                        appliedBrake,
                        effectiveDecelBps2,
                        hasComputer,
                        computerRpm,
                        computerSuOk,
                        sanitizeField(backupSource),
                        backupRemainingS,
                        suLost,
                        commLost,
                        ebLatched,
                        sanitizeField(ebLatchReason),
                        ebStableRecoveryTicks,
                        ebResetCount,
                        atcOperational,
                        atoOperational,
                        atoEnabled,
                        sanitizeField(atoPhase),
                        finiteSigned(stationTargetS),
                        finiteCap(stationDistanceB),
                        finiteSigned(stationStopErrorB),
                        atoStoppedAtTarget,
                        finiteCap(leadTrainDistB),
                        finiteCap(activeTsrBps),
                        deadSectionNotice,
                        atoPassMode,
                        gradeWarningPct,
                        transponderPassCount,
                        sanitizeField(lastTransponderMode),
                        lastTransponderRedstone,
                        effectiveLoadedChunks,
                        tickMs,
                        sanitizeField(benchTag)
                ));
                writer.newLine();
                rowsWritten++;
                if ((rowsWritten & 0x3FL) == 0L) {
                    writer.flush();
                }
            } catch (IOException e) {
                CreateBulletTrain.LOGGER.error("[Phase2A] Error writing telemetry row; stopping recorder", e);
                stopInternal();
            }
        }
    }

    private static double finiteCap(double v) {
        return Double.isFinite(v) ? Math.min(9999.0, v) : 9999.0;
    }

    private static double finiteSigned(double v) {
        return Double.isFinite(v) ? v : 9999.0;
    }

    private static String sanitizeTestId(String raw) {
        String cleaned = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return cleaned.isEmpty() ? "phase2a_test" : cleaned;
    }

    private static String sanitizeField(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "none";
        }
        return raw.replace(',', '_').replace('\n', '_').replace('\r', '_');
    }
}
