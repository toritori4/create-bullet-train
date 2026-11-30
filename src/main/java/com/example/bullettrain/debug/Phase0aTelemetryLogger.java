package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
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
 * CSV telemetry logger for Phase 0A verification runs (Phase 0A §2.5).
 *
 * <p>Writes exact 15-column CSV logs to:
 * {@code <serverDir>/logs/bullet_train/phase0a/<test_id>_run<N>.csv}
 * (which resolves to {@code run/logs/bullet_train/phase0a/<test_id>_run<N>.csv} under {@code ./gradlew runServer}).
 */
public final class Phase0aTelemetryLogger {
    public static final String CSV_HEADER =
            "obs_tick,cmd_id,cmd_gen,apply_tick,substep_idx,substep_count,cmd_status,"
                    + "speed_bps,tip_s,permit_end_s,d_ready,env_v,applied_traction,applied_brake,effective_loaded_chunks";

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

    /**
     * Starts a new CSV log file for {@code testId} and {@code runNo}. Closes any previously active session first.
     */
    public synchronized Path start(MinecraftServer server, String testId, int runNo) throws IOException {
        stop();
        String sanitizedId = sanitizeFileSegment(testId);
        Path dir = server.getServerDirectory()
                .resolve("logs")
                .resolve(CreateBulletTrain.MODID)
                .resolve("phase0a");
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
        CreateBulletTrain.LOGGER.info("[Phase0A] Started CSV telemetry recording -> {}", file.toAbsolutePath());
        return file;
    }

    /**
     * Appends one physics-substep telemetry row using exact Phase 0A 15-column schema.
     */
    public synchronized void recordSubstep(
            long obsTick,
            long cmdId,
            long cmdGen,
            long applyTick,
            int substepIdx,
            int substepCount,
            TrainPhysicsBridge.CommandStatus cmdStatus,
            double speedBps,
            double tipS,
            double permitEndS,
            double dReady,
            double envV,
            double appliedTraction,
            double appliedBrake,
            int effectiveLoadedChunks
    ) {
        if (writer == null) {
            return;
        }
        try {
            writer.write(String.format(
                    Locale.ROOT,
                    "%d,%d,%d,%d,%d,%d,%s,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%d",
                    obsTick,
                    cmdId,
                    cmdGen,
                    applyTick,
                    substepIdx,
                    substepCount,
                    cmdStatus.name(),
                    finiteOrZero(speedBps),
                    finiteOrZero(tipS),
                    finiteOrZero(permitEndS),
                    finiteOrZero(dReady),
                    finiteOrZero(envV),
                    finiteOrZero(appliedTraction),
                    finiteOrZero(appliedBrake),
                    effectiveLoadedChunks
            ));
            writer.newLine();
            rowsWritten++;
            // Flush once per game tick (on final substep) to preserve data on crash without excess syscalls
            if (substepIdx >= substepCount - 1) {
                writer.flush();
            }
        } catch (IOException e) {
            CreateBulletTrain.LOGGER.error("[Phase0A] Failed writing telemetry row to {}", currentFile, e);
            stop();
        }
    }

    /**
     * Flushes and closes the active CSV file if recording.
     */
    @Nullable
    public synchronized Path stop() {
        Path closed = this.currentFile;
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
                CreateBulletTrain.LOGGER.info(
                        "[Phase0A] Stopped CSV telemetry recording ({} rows) -> {}",
                        rowsWritten,
                        closed != null ? closed.toAbsolutePath() : "unknown"
                );
            } catch (IOException e) {
                CreateBulletTrain.LOGGER.error("[Phase0A] Failed closing telemetry file {}", closed, e);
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
        return cleaned.isEmpty() ? "phase0a" : cleaned;
    }
}
