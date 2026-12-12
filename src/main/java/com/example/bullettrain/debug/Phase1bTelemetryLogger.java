package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.rollingstock.BogeyTier;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;

/**
 * Per-tick Stage 1B CSV telemetry logger writing {@code run/logs/bullet_train/phase1b/<test_id>_run<N>.csv}.
 *
 * <p>Records continuous cant, boundary discontinuity checks, 1-hop recalc counts, turnout zero-cant &amp;
 * speed-limit enforcement, roll-rate speed limits, passive vs active lookahead tilting bogey lag/comfort/derail
 * factors, and hunting oscillation limits above 56.0 b/s.
 */
public final class Phase1bTelemetryLogger {
    public static final String HEADER =
            "obs_tick,apply_tick,cmd_id,cmd_gen,cmd_status,consist_cars,"
                    + "speed_bps,tip_s,permit_end_s,d_ready,env_v,effective_speed_limit_bps,speed_limit_reason,"
                    + "applied_traction,applied_brake,effective_decel_bps2,"
                    + "bogey_tier,on_high_speed_slab,"
                    + "signed_curvature,effective_radius_b,cant_rad,cant_slope_rad_per_b,transition_length_b,"
                    + "boundary_cant_jump_rad,edge_boundary_crossed,"
                    + "on_turnout_zone,on_intersection,turnout_speed_limit_bps,roll_rate_speed_limit_bps,curve_speed_limit_bps,"
                    + "tilt_target_rad,tilt_actual_rad,tilt_lag_rad,comfort_lat_accel,derail_tilt_factor,comfort_tilt_factor,"
                    + "hunting_warning,hunting_amplitude_rad,hunting_speed_cap_bps,"
                    + "one_hop_recalc_count,effective_loaded_chunks,tick_ms,bench_tag";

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
            Path logDir = server.getServerDirectory().resolve("logs").resolve("bullet_train").resolve("phase1b");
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
            CreateBulletTrain.LOGGER.info("[Phase1B] Started telemetry recording: {}", file.toAbsolutePath());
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
                CreateBulletTrain.LOGGER.warn("[Phase1B] Failed closing telemetry CSV {}", finished, e);
            }
            CreateBulletTrain.LOGGER.info(
                    "[Phase1B] Stopped telemetry recording: {} ({} rows)",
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
            int consistCars,
            double speedBps,
            double tipS,
            double permitEndS,
            double dReady,
            double envV,
            double effectiveSpeedLimitBps,
            String speedLimitReason,
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2,
            BogeyTier bogeyTier,
            boolean onHighSpeedSlab,
            double signedCurvature,
            double effectiveRadiusB,
            double cantRad,
            double cantSlopeRadPerB,
            double transitionLengthB,
            double boundaryCantJumpRad,
            boolean edgeBoundaryCrossed,
            boolean onTurnoutZone,
            boolean onIntersection,
            double turnoutSpeedLimitBps,
            double rollRateSpeedLimitBps,
            double curveSpeedLimitBps,
            double tiltTargetRad,
            double tiltActualRad,
            double tiltLagRad,
            double comfortLatAccel,
            boolean huntingWarning,
            double huntingAmplitudeRad,
            double huntingSpeedCapBps,
            long oneHopRecalcCount,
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
                        "%d,%d,%d,%d,%s,%d,"
                                + "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,"
                                + "%.4f,%.4f,%.4f,"
                                + "%s,%s,"
                                + "%.6f,%.3f,%.6f,%.6f,%.3f,"
                                + "%.6f,%s,"
                                + "%s,%s,%.4f,%.4f,%.4f,"
                                + "%.6f,%.6f,%.6f,%.4f,%.4f,%.4f,"
                                + "%s,%.6f,%.4f,"
                                + "%d,%d,%.3f,%s",
                        obsTick,
                        applyTick,
                        cmdId,
                        cmdGen,
                        cmdStatus.name(),
                        consistCars,
                        speedBps,
                        tipS,
                        permitEndS,
                        dReady,
                        envV,
                        finiteCap(effectiveSpeedLimitBps),
                        sanitizeField(speedLimitReason),
                        appliedTraction,
                        appliedBrake,
                        effectiveDecelBps2,
                        bogeyTier.wireName(),
                        onHighSpeedSlab,
                        signedCurvature,
                        finiteCap(effectiveRadiusB),
                        cantRad,
                        cantSlopeRadPerB,
                        transitionLengthB,
                        boundaryCantJumpRad,
                        edgeBoundaryCrossed,
                        onTurnoutZone,
                        onIntersection,
                        finiteCap(turnoutSpeedLimitBps),
                        finiteCap(rollRateSpeedLimitBps),
                        finiteCap(curveSpeedLimitBps),
                        tiltTargetRad,
                        tiltActualRad,
                        tiltLagRad,
                        comfortLatAccel,
                        bogeyTier.derailTiltFactor(),
                        bogeyTier.comfortTiltFactor(),
                        huntingWarning,
                        huntingAmplitudeRad,
                        finiteCap(huntingSpeedCapBps),
                        oneHopRecalcCount,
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
                CreateBulletTrain.LOGGER.error("[Phase1B] Error writing telemetry row; stopping recorder", e);
                stopInternal();
            }
        }
    }

    private static double finiteCap(double v) {
        return Double.isFinite(v) ? Math.min(9999.0, v) : 9999.0;
    }

    private static String sanitizeTestId(String raw) {
        String cleaned = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return cleaned.isEmpty() ? "phase1b_test" : cleaned;
    }

    private static String sanitizeField(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "none";
        }
        return raw.replace(',', '_').replace('\n', '_').replace('\r', '_');
    }
}
