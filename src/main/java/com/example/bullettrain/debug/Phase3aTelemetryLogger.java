package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.control.TrainConsistSnapshot;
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
 * Per-tick Phase 3 Stage 3A CSV telemetry logger writing to
 * {@code run/logs/bullet_train/phase3a/<test_id>_run<N>.csv}.
 *
 * <p>Covers all quantitative gates in {@code docs/phase3a_instructions.md} §4 ({@code 3A-T1}, {@code 3A-T2},
 * {@code 3A-T4}, {@code 3A-REG}) plus universal safety invariants ({@code substeps=3/3/0},
 * {@code tip_s <= permit_end_s}, {@code bridging_detected == false}, {@code wire_voltage_v <= 20000}).
 */
public final class Phase3aTelemetryLogger {

    public static final String HEADER =
            "obs_tick,apply_tick,cmd_id,cmd_gen,cmd_status,substep_count,substeps_applied,duplicate_substep_count,"
                    + "consist_cars,players_online,unmanned_run,"
                    + "speed_bps,tip_s,tail_s,permit_end_s,d_ready,env_v,all_cars_tier1_covered,sticky_permit_revoked,"
                    + "active_control_layer,applied_traction,applied_brake,effective_decel_bps2,"
                    + "propulsion_mode,total_traction_motors,active_energized_motors,motor_cars,trailer_cars,"
                    + "total_pantographs,virtual_equipment_active,equipment_scan_count,"
                    + "high_bypass_active,external_drive_powered,non_electrified_clamped,"
                    + "circuit_gen,result_gen,result_age_ticks,result_valid,bridging_detected,panto_connected,"
                    + "tie_breaker_closed,hv_energized_units,injected_virtual_nodes,"
                    + "panto1_feeder,panto1_state,panto2_feeder,panto2_state,"
                    + "wire_voltage_v,drawn_power_w,regen_brake_bps2,regen_injected_w,regen_accepted_w,"
                    + "cee_solve_ms,main_thread_wait_ns,solver_latency_ticks,"
                    + "bogey_tier,curve_speed_limit_bps,hunting_speed_cap_bps,effective_speed_limit_bps,"
                    + "tilt_actual_rad,hunting_warning,"
                    + "ato_phase,station_stop_error_b,ato_stopped_at_target,"
                    + "active_consist_count,effective_loaded_chunks,tick_ms,bench_tag";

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
        return start(server, "phase3a", testId, runNo);
    }

    public synchronized Path start(MinecraftServer server, String phaseDir, String testId, int runNo) throws IOException {
        stop();
        String sanitized = testId.replaceAll("[^a-zA-Z0-9_\\-]", "_");
        if (sanitized.isEmpty()) {
            sanitized = phaseDir;
        }
        Path dir = server.getServerDirectory()
                .resolve("logs")
                .resolve("bullet_train")
                .resolve(phaseDir);
        Files.createDirectories(dir);

        Path file = dir.resolve(sanitized + "_run" + runNo + ".csv");
        this.writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
        this.currentFile = file;
        this.activeTestId = sanitized;
        this.activeRunNo = runNo;
        this.rowsWritten = 0L;

        this.writer.write(HEADER);
        this.writer.newLine();
        this.writer.flush();
        return file;
    }

    @Nullable
    public synchronized Path stop() {
        Path closed = this.currentFile;
        if (this.writer != null) {
            try {
                this.writer.flush();
                this.writer.close();
            } catch (IOException ignored) {
            }
        }
        this.writer = null;
        this.currentFile = null;
        this.activeTestId = null;
        this.activeRunNo = 0;
        return closed;
    }

    public synchronized void recordTick(
            long obsTick,
            long applyTick,
            long cmdId,
            long cmdGen,
            TrainPhysicsBridge.CommandStatus cmdStatus,
            int substepCount,
            int substepsApplied,
            int duplicateSubsteps,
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
            double appliedTraction,
            double appliedBrake,
            double effectiveDecelBps2,
            TrainConsistSnapshot.PropulsionMode propulsionMode,
            int totalTractionMotors,
            int activeEnergizedMotors,
            int motorCars,
            int trailerCars,
            int totalPantographs,
            boolean virtualEquipmentActive,
            long equipmentScanCount,
            boolean highBypassActive,
            boolean externalDrivePowered,
            boolean nonElectrifiedClamped,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            boolean bridgingDetected,
            boolean pantoConnected,
            boolean tieBreakerClosed,
            int hvEnergizedUnits,
            int injectedVirtualNodes,
            String panto1Feeder,
            CeeCircuitBridge.PantoState panto1State,
            String panto2Feeder,
            CeeCircuitBridge.PantoState panto2State,
            double wireVoltageV,
            double drawnPowerW,
            double regenBrakeBps2,
            double regenInjectedW,
            double regenAcceptedW,
            double ceeSolveMs,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            BogeyTier bogeyTier,
            double curveSpeedLimitBps,
            double huntingSpeedCapBps,
            double effectiveSpeedLimitBps,
            double tiltActualRad,
            boolean huntingWarning,
            String atoPhase,
            double stationStopErrorB,
            boolean atoStoppedAtTarget,
            int activeConsistCount,
            int effectiveLoadedChunks,
            double tickMs,
            String benchTag
    ) {
        if (this.writer == null) {
            return;
        }
        try {
            this.writer.write(String.format(
                    Locale.ROOT,
                    "%d,%d,%d,%d,%s,%d,%d,%d,"
                            + "%d,%d,%s,"
                            + "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%d,"
                            + "%s,%.4f,%.4f,%.4f,"
                            + "%s,%d,%d,%d,%d,"
                            + "%d,%s,%d,"
                            + "%s,%s,%s,"
                            + "%d,%d,%d,%s,%s,%s,"
                            + "%s,%d,%d,"
                            + "%s,%s,%s,%s,"
                            + "%.2f,%.2f,%.4f,%.2f,%.2f,"
                            + "%.4f,%d,%d,"
                            + "%s,%.4f,%.4f,%.4f,"
                            + "%.5f,%s,"
                            + "%s,%.4f,%s,"
                            + "%d,%d,%.3f,%s",
                    obsTick,
                    applyTick,
                    cmdId,
                    cmdGen,
                    cmdStatus.name(),
                    substepCount,
                    substepsApplied,
                    duplicateSubsteps,
                    consistCars,
                    playersOnline,
                    unmannedRun,
                    finite(speedBps),
                    finite(tipS),
                    finite(tailS),
                    finite(permitEndS),
                    finite(dReady),
                    finite(envV),
                    allCarsTier1Covered,
                    stickyPermitRevoked,
                    sanitizeCsv(activeControlLayer),
                    finite(appliedTraction),
                    finite(appliedBrake),
                    finite(effectiveDecelBps2),
                    propulsionMode.wireName(),
                    totalTractionMotors,
                    activeEnergizedMotors,
                    motorCars,
                    trailerCars,
                    totalPantographs,
                    virtualEquipmentActive,
                    equipmentScanCount,
                    highBypassActive,
                    externalDrivePowered,
                    nonElectrifiedClamped,
                    circuitGen,
                    resultGen,
                    resultAgeTicks,
                    resultValid,
                    bridgingDetected,
                    pantoConnected,
                    tieBreakerClosed,
                    hvEnergizedUnits,
                    injectedVirtualNodes,
                    sanitizeCsv(panto1Feeder),
                    panto1State.name(),
                    sanitizeCsv(panto2Feeder),
                    panto2State.name(),
                    finite(wireVoltageV),
                    finite(drawnPowerW),
                    finite(regenBrakeBps2),
                    finite(regenInjectedW),
                    finite(regenAcceptedW),
                    finite(ceeSolveMs),
                    mainThreadWaitNs,
                    solverLatencyTicks,
                    bogeyTier.name(),
                    finite(curveSpeedLimitBps),
                    finite(huntingSpeedCapBps),
                    finite(effectiveSpeedLimitBps),
                    finite(tiltActualRad),
                    huntingWarning,
                    sanitizeCsv(atoPhase),
                    finite(stationStopErrorB),
                    atoStoppedAtTarget,
                    activeConsistCount,
                    effectiveLoadedChunks,
                    finite(tickMs),
                    sanitizeCsv(benchTag)
            ));
            this.writer.newLine();
            this.rowsWritten++;
            if ((this.rowsWritten & 31L) == 0L) {
                this.writer.flush();
            }
        } catch (IOException ignored) {
        }
    }

    private static double finite(double v) {
        return Double.isFinite(v) ? v : 9999.0;
    }

    private static String sanitizeCsv(@Nullable String s) {
        if (s == null || s.isEmpty()) {
            return "none";
        }
        return s.replace(',', '_').replace('\n', '_').replace('\r', '_');
    }
}
