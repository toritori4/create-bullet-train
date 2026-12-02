package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.rollingstock.HvBusCoupler;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;

/**
 * CSV telemetry logger for Phase 1 Stage 1A Dedicated Server verification runs
 * ({@code 1A-T1}..{@code 1A-T4}, {@code 1A-REG}).
 *
 * <p>Writes 41-column CSV logs to:
 * {@code <serverDir>/logs/bullet_train/phase1a/<test_id>_run<N>.csv}
 * (resolving to {@code run/logs/bullet_train/phase1a/<test_id>_run<N>.csv} under {@code ./gradlew runServer}).
 */
public final class Phase1aTelemetryLogger {

    public static final String CSV_HEADER =
            "obs_tick,consist_cars,cmd_gen,circuit_gen,result_gen,result_age_ticks,result_valid,"
                    + "panto1_feeder,panto1_state,panto1_connected,panto2_feeder,panto2_state,panto2_connected,"
                    + "breaker_mode,tie_breaker_closed,hv_energized_units,control_link_active,bridging_detected,"
                    + "main_thread_wait_ns,solver_latency_ticks,wire_voltage_v,drawn_current_a,max_panto_current_a,drawn_power_w,"
                    + "speed_bps,tip_s,tail_s,permit_end_s,applied_traction,applied_brake,effective_decel_bps2,"
                    + "effective_loaded_chunks,baseline_loaded_chunks,hsr_added_chunks,tier1_effective_chunks,tier2_effective_chunks,"
                    + "all_cars_tier1_covered,sticky_permit_revoked,cee_solve_ms,tick_ms,bench_tag";

    @Nullable
    private BufferedWriter writer;
    @Nullable
    private Path currentFile;
    @Nullable
    private String activeTestId;
    private int activeRunNo;
    private long rowsWritten;

    public synchronized boolean isRecording() {
        return writer != null;
    }

    @Nullable
    public synchronized Path currentFile() {
        return currentFile;
    }

    @Nullable
    public synchronized String activeTestId() {
        return activeTestId;
    }

    public synchronized int activeRunNo() {
        return activeRunNo;
    }

    public synchronized long rowsWritten() {
        return rowsWritten;
    }

    public synchronized Path start(MinecraftServer server, String testId, int runNo) throws IOException {
        stop();
        String sanitizedId = sanitizeFileSegment(testId);
        Path dir = server.getServerDirectory()
                .resolve("logs")
                .resolve(CreateBulletTrain.MODID)
                .resolve("phase1a");
        Files.createDirectories(dir);

        Path file = dir.resolve(sanitizedId + "_run" + runNo + ".csv");
        BufferedWriter bw = Files.newBufferedWriter(
                file,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );
        bw.write(CSV_HEADER);
        bw.newLine();
        bw.flush();

        this.writer = bw;
        this.currentFile = file;
        this.activeTestId = sanitizedId;
        this.activeRunNo = runNo;
        this.rowsWritten = 0L;
        CreateBulletTrain.LOGGER.info("[Phase1A] Started CSV telemetry recording -> {}", file.toAbsolutePath());
        return file;
    }

    public synchronized void recordTick(
            long obsTick,
            int consistCars,
            long cmdGen,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            String panto1Feeder,
            CeeCircuitBridge.PantoState panto1State,
            boolean panto1Connected,
            String panto2Feeder,
            CeeCircuitBridge.PantoState panto2State,
            boolean panto2Connected,
            HvBusCoupler.BreakerMode breakerMode,
            boolean tieBreakerClosed,
            int hvEnergizedUnits,
            boolean controlLinkActive,
            boolean bridgingDetected,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double wireVoltageV,
            double drawnCurrentA,
            double maxPantoCurrentA,
            double drawnPowerW,
            double speedBps,
            double tipS,
            double tailS,
            double permitEndS,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2,
            int effectiveLoadedChunks,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            boolean allCarsTier1Covered,
            int stickyPermitRevoked,
            double ceeSolveMs,
            double tickMs,
            String benchTag
    ) {
        if (writer == null) {
            return;
        }
        try {
            writer.write(String.format(
                    Locale.ROOT,
                    "%d,%d,%d,%d,%d,%d,%s,%s,%s,%s,%s,%s,%s,%s,%s,%d,%s,%s,%d,%d,%.4f,%.4f,%.4f,%.2f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%d,%d,%d,%d,%d,%s,%d,%.4f,%.4f,%s",
                    obsTick,
                    consistCars,
                    cmdGen,
                    circuitGen,
                    resultGen,
                    resultAgeTicks,
                    resultValid,
                    sanitizeCsvToken(panto1Feeder),
                    panto1State != null ? panto1State.name() : "DISCONNECTED",
                    panto1Connected,
                    sanitizeCsvToken(panto2Feeder),
                    panto2State != null ? panto2State.name() : "DISCONNECTED",
                    panto2Connected,
                    breakerMode != null ? breakerMode.wireName() : "auto",
                    tieBreakerClosed,
                    hvEnergizedUnits,
                    controlLinkActive,
                    bridgingDetected,
                    mainThreadWaitNs,
                    solverLatencyTicks,
                    finiteOrZero(wireVoltageV),
                    finiteOrZero(drawnCurrentA),
                    finiteOrZero(maxPantoCurrentA),
                    finiteOrZero(drawnPowerW),
                    finiteOrZero(speedBps),
                    finiteOrZero(tipS),
                    finiteOrZero(tailS),
                    finiteOrZero(permitEndS),
                    finiteOrZero(appliedTraction),
                    finiteOrZero(appliedBrake),
                    finiteOrZero(effectiveDecelBps2),
                    effectiveLoadedChunks,
                    baselineLoadedChunks,
                    hsrAddedChunks,
                    tier1EffectiveChunks,
                    tier2EffectiveChunks,
                    allCarsTier1Covered,
                    stickyPermitRevoked,
                    finiteOrZero(ceeSolveMs),
                    finiteOrZero(tickMs),
                    sanitizeCsvToken(benchTag)
            ));
            writer.newLine();
            rowsWritten++;
            writer.flush();
        } catch (IOException e) {
            CreateBulletTrain.LOGGER.error("[Phase1A] Failed writing telemetry row to {}", currentFile, e);
            stop();
        }
    }

    @Nullable
    public synchronized Path stop() {
        Path closed = this.currentFile;
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
                CreateBulletTrain.LOGGER.info(
                        "[Phase1A] Stopped CSV telemetry recording ({} rows) -> {}",
                        rowsWritten,
                        closed != null ? closed.toAbsolutePath() : "unknown"
                );
            } catch (IOException e) {
                CreateBulletTrain.LOGGER.error("[Phase1A] Failed closing telemetry file {}", closed, e);
            } finally {
                writer = null;
                currentFile = null;
                activeTestId = null;
                activeRunNo = 0;
            }
        }
        return closed;
    }

    private static double finiteOrZero(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }

    private static String sanitizeFileSegment(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isEmpty() ? "phase1a" : cleaned;
    }

    private static String sanitizeCsvToken(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "none";
        }
        return raw.replace(',', '_').replace('\n', '_').replace('\r', '_');
    }
}
