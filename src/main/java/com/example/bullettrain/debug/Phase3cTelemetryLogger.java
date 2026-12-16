package com.example.bullettrain.debug;

import com.example.bullettrain.CreateBulletTrain;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;

/**
 * Stage 3C telemetry logger outputting under {@code run/logs/bullet_train/phase3c/<test_id>_run<N>.csv}
 * for {@code 3C-T1} (datapack {@code /reload} dynamic reflection), {@code 3C-T2} (malformed/clamped pack
 * fail-safe validation), {@code 3C-T4} (Path A visual vs physical roll comparison), and {@code 3C-REG}.
 */
public final class Phase3cTelemetryLogger {

    public static final String DRIVE_CSV_HEADER =
            "obs_tick,apply_tick,substep_count,substeps_applied,duplicate_substep_count,"
                    + "consist_cars,players_online,propulsion_mode,total_traction_motors,total_pantographs,virtual_equipment_active,"
                    + "profile_id,profile_reload_gen,profile_motor_power_w,profile_max_consist_power_w,profile_op_max_speed_bps,"
                    + "profile_max_tilt_deg,profile_c_aero_mult,profile_vvvf_id,"
                    + "c_aero_cached,c_aero_recalc_motion,c_aero_recalc_reload,"
                    + "speed_bps,drawn_power_w,wire_voltage_v,applied_traction,applied_brake,"
                    + "panto_connected,bridging_detected,solver_latency_ticks,main_thread_wait_ns,injected_virtual_nodes,"
                    + "experimental_physical_roll,target_roll_deg,actual_physical_roll_deg,roll_error_deg,roll_delta_step_deg,"
                    + "max_coupling_stress,any_derailed,glue_frame_aligned,cant_deg,tilt_deg,"
                    + "ato_stopped_at_target,station_stop_error_b,all_cars_tier1_covered,tick_ms";

    public static final String EVENT_CSV_HEADER =
            "tick,test_id,check_type,target_id,reload_gen,total_profiles,loaded_count,skipped_malformed,"
                    + "clamped_fields,crashed,b_min_bps2,overvoltage_cutoff_v,priority_invariant_ok,"
                    + "effective_motor_power_w,effective_op_max_speed_bps,effective_vvvf_pitch_ok,"
                    + "fallback_profile_active,passed,notes,tick_ms";

    private final Object lock = new Object();
    @Nullable
    private BufferedWriter writer;
    @Nullable
    private Path currentFile;
    @Nullable
    private String currentTestId;
    private final AtomicInteger rowCount = new AtomicInteger(0);

    public Path startDrive(Path gameDir, String testId, int runNo) throws IOException {
        synchronized (lock) {
            stopInternal();
            Path dir = gameDir.resolve("logs").resolve("bullet_train").resolve("phase3c");
            Files.createDirectories(dir);
            String safeTest = sanitize(testId);
            Path file = dir.resolve(safeTest + "_run" + Math.max(1, runNo) + ".csv");
            BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            bw.write(DRIVE_CSV_HEADER);
            bw.newLine();
            bw.flush();
            this.writer = bw;
            this.currentFile = file;
            this.currentTestId = safeTest;
            this.rowCount.set(0);
            CreateBulletTrain.LOGGER.info("[Phase3C] Drive telemetry recording started -> {}", file.toAbsolutePath());
            return file;
        }
    }

    public void recordDriveRow(
            long obsTick,
            long applyTick,
            int substepCount,
            int substepsApplied,
            int duplicateSubsteps,
            int consistCars,
            int playersOnline,
            String propulsionMode,
            int totalTractionMotors,
            int totalPantographs,
            boolean virtualEquipmentActive,
            String profileId,
            long profileReloadGen,
            double profileMotorPowerW,
            double profileMaxConsistPowerW,
            double profileOpMaxSpeedBps,
            double profileMaxTiltDeg,
            double profileCAeroMult,
            String profileVvvfId,
            double cAeroCached,
            int cAeroRecalcMotion,
            int cAeroRecalcReload,
            double speedBps,
            double drawnPowerW,
            double wireVoltageV,
            double appliedTraction,
            double appliedBrake,
            boolean pantoConnected,
            boolean bridgingDetected,
            int solverLatencyTicks,
            long mainThreadWaitNs,
            int injectedVirtualNodes,
            boolean experimentalPhysicalRoll,
            double targetRollDeg,
            double actualPhysicalRollDeg,
            double rollErrorDeg,
            double rollDeltaStepDeg,
            double maxCouplingStress,
            boolean anyDerailed,
            boolean glueFrameAligned,
            double cantDeg,
            double tiltDeg,
            boolean atoStoppedAtTarget,
            double stationStopErrorB,
            boolean allCarsTier1Covered,
            double tickMs
    ) {
        synchronized (lock) {
            if (writer == null) {
                return;
            }
            try {
                writer.write(String.format(
                        Locale.ROOT,
                        "%d,%d,%d,%d,%d,"
                                + "%d,%d,%s,%d,%d,%b,"
                                + "%s,%d,%.1f,%.1f,%.2f,%.3f,%.4f,%s,"
                                + "%.5f,%d,%d,"
                                + "%.4f,%.1f,%.1f,%.4f,%.4f,"
                                + "%b,%b,%d,%d,%d,"
                                + "%b,%.4f,%.4f,%.4f,%.4f,"
                                + "%.5f,%b,%b,%.4f,%.4f,"
                                + "%b,%.4f,%b,%.3f",
                        obsTick, applyTick, substepCount, substepsApplied, duplicateSubsteps,
                        consistCars, playersOnline, csvSafe(propulsionMode), totalTractionMotors, totalPantographs, virtualEquipmentActive,
                        csvSafe(profileId), profileReloadGen, profileMotorPowerW, profileMaxConsistPowerW, profileOpMaxSpeedBps,
                        profileMaxTiltDeg, profileCAeroMult, csvSafe(profileVvvfId),
                        cAeroCached, cAeroRecalcMotion, cAeroRecalcReload,
                        speedBps, drawnPowerW, wireVoltageV, appliedTraction, appliedBrake,
                        pantoConnected, bridgingDetected, solverLatencyTicks, mainThreadWaitNs, injectedVirtualNodes,
                        experimentalPhysicalRoll, targetRollDeg, actualPhysicalRollDeg, rollErrorDeg, rollDeltaStepDeg,
                        maxCouplingStress, anyDerailed, glueFrameAligned, cantDeg, tiltDeg,
                        atoStoppedAtTarget, stationStopErrorB, allCarsTier1Covered, tickMs
                ));
                writer.newLine();
                if (rowCount.incrementAndGet() % 20 == 0) {
                    writer.flush();
                }
            } catch (IOException ex) {
                CreateBulletTrain.LOGGER.error("[Phase3C] Drive CSV write failed", ex);
                stopInternal();
            }
        }
    }

    public static Path writeEventCsv(
            Path gameDir,
            String testId,
            int runNo,
            long tick,
            String checkType,
            String targetId,
            long reloadGen,
            int totalProfiles,
            int loadedCount,
            int skippedMalformed,
            int clampedFields,
            boolean crashed,
            double bMinBps2,
            double overvoltageCutoffV,
            boolean priorityInvariantOk,
            double effectiveMotorPowerW,
            double effectiveOpMaxSpeedBps,
            boolean effectiveVvvfPitchOk,
            boolean fallbackProfileActive,
            boolean passed,
            String notes,
            double tickMs
    ) throws IOException {
        Path dir = gameDir.resolve("logs").resolve("bullet_train").resolve("phase3c");
        Files.createDirectories(dir);
        String safeTest = sanitize(testId);
        Path file = dir.resolve(safeTest + "_run" + Math.max(1, runNo) + ".csv");
        try (BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            bw.write(EVENT_CSV_HEADER);
            bw.newLine();
            bw.write(String.format(
                    Locale.ROOT,
                    "%d,%s,%s,%s,%d,%d,%d,%d,%d,%b,%.3f,%.1f,%b,%.1f,%.2f,%b,%b,%b,%s,%.3f",
                    tick,
                    csvSafe(safeTest),
                    csvSafe(checkType),
                    csvSafe(targetId),
                    reloadGen,
                    totalProfiles,
                    loadedCount,
                    skippedMalformed,
                    clampedFields,
                    crashed,
                    bMinBps2,
                    overvoltageCutoffV,
                    priorityInvariantOk,
                    effectiveMotorPowerW,
                    effectiveOpMaxSpeedBps,
                    effectiveVvvfPitchOk,
                    fallbackProfileActive,
                    passed,
                    csvSafe(notes),
                    tickMs
            ));
            bw.newLine();
            bw.flush();
        }
        return file;
    }

    public boolean isRecording() {
        return writer != null;
    }

    @Nullable
    public Path currentFile() {
        return currentFile;
    }

    public int rowsWritten() {
        return rowCount.get();
    }

    public int stop() {
        synchronized (lock) {
            return stopInternal();
        }
    }

    private int stopInternal() {
        int written = rowCount.get();
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
        }
        if (currentFile != null) {
            CreateBulletTrain.LOGGER.info("[Phase3C] Drive telemetry stopped ({} rows) -> {}", written, currentFile.toAbsolutePath());
        }
        currentFile = null;
        currentTestId = null;
        return written;
    }

    private static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "phase3c_test";
        }
        return raw.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String csvSafe(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "none";
        }
        return raw.replace(',', ';').replace('\n', ' ').replace('\r', ' ');
    }
}
