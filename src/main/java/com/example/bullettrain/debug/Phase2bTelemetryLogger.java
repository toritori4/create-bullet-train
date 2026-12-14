package com.example.bullettrain.debug;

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
 * Per-tick Stage 2B CSV telemetry logger writing to
 * {@code run/logs/bullet_train/phase2b/<test_id>_run<N>.csv}.
 *
 * <p>Covers all quantitative gates in {@code docs/phase2_instructions.md} §4.2 ({@code 2B-T1}, {@code 2B-T2},
 * {@code 2B-T4}) plus universal Stage 2A safety invariants ({@code consist_cars >= 6}, {@code substeps=3/3/0},
 * {@code tip_s <= permit_end_s}, {@code bridging_detected == false}, {@code wire_voltage_v <= 20000}).
 */
public final class Phase2bTelemetryLogger {

    public static final String HEADER =
            "obs_tick,apply_tick,cmd_id,cmd_gen,cmd_status,substep_count,substeps_applied,duplicate_substep_count,"
                    + "consist_cars,players_online,unmanned_run,"
                    + "speed_bps,tip_s,tail_s,permit_end_s,d_ready,env_v,all_cars_tier1_covered,sticky_permit_revoked,"
                    + "active_control_layer,applied_traction,applied_brake,effective_decel_bps2,"
                    + "brake_demand_bps2,regen_brake_bps2,eddy_brake_bps2,air_brake_bps2,emergency_brake_bps2,"
                    + "eddy_temp_c,eddy_overheated,air_temp_c,air_efficiency,regen_fade_factor,regen_failed_handoff,handoff_latency_ticks,"
                    + "circuit_gen,result_gen,result_age_ticks,result_valid,bridging_detected,panto_connected,"
                    + "wire_voltage_v,drawn_power_w,regen_injected_w,regen_accepted_w,absorber_power_w,absorber_voltage_v,"
                    + "cee_solve_ms,main_thread_wait_ns,solver_latency_ticks,"
                    + "c_aero_cached,c_aero_recalc_count,rho_eff,davis_resist_accel_bps2,aero_drag_accel_bps2,"
                    + "in_tunnel,tunnel_blockage_ratio,tunnel_hood_detected,tunnel_pressure_peak_pa,"
                    + "active_consist_count,effective_loaded_chunks,baseline_loaded_chunks,hsr_added_chunks,"
                    + "tier1_effective_chunks,tier2_effective_chunks,pending_new_gen_chunks,new_gen_requests_this_tick,"
                    + "tick_ms,bench_tag";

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
        stop();
        String sanitized = testId.replaceAll("[^a-zA-Z0-9_\\-]", "_");
        if (sanitized.isEmpty()) {
            sanitized = "stage2b";
        }
        Path dir = server.getServerDirectory()
                .resolve("logs")
                .resolve("bullet_train")
                .resolve("phase2b");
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
            double brakeDemandBps2,
            double regenBrakeBps2,
            double eddyBrakeBps2,
            double airBrakeBps2,
            double emergencyBrakeBps2,
            double eddyTempC,
            boolean eddyOverheated,
            double airTempC,
            double airEfficiency,
            double regenFadeFactor,
            boolean regenFailedHandoff,
            int handoffLatencyTicks,
            long circuitGen,
            long resultGen,
            int resultAgeTicks,
            boolean resultValid,
            boolean bridgingDetected,
            boolean pantoConnected,
            double wireVoltageV,
            double drawnPowerW,
            double regenInjectedW,
            double regenAcceptedW,
            double absorberPowerW,
            double absorberVoltageV,
            double ceeSolveMs,
            long mainThreadWaitNs,
            int solverLatencyTicks,
            double cAeroCached,
            int cAeroRecalcCount,
            double rhoEff,
            double davisResistAccelBps2,
            double aeroDragAccelBps2,
            boolean inTunnel,
            double tunnelBlockageRatio,
            boolean tunnelHoodDetected,
            double tunnelPressurePeakPa,
            int activeConsistCount,
            int effectiveLoadedChunks,
            int baselineLoadedChunks,
            int hsrAddedChunks,
            int tier1EffectiveChunks,
            int tier2EffectiveChunks,
            int pendingNewGenChunks,
            int newGenRequestsThisTick,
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
                            + "%.4f,%.4f,%.4f,%.4f,%.4f,"
                            + "%.2f,%s,%.2f,%.4f,%.4f,%s,%d,"
                            + "%d,%d,%d,%s,%s,%s,"
                            + "%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,"
                            + "%.4f,%d,%d,"
                            + "%.6f,%d,%.4f,%.4f,%.4f,"
                            + "%s,%.4f,%s,%.2f,"
                            + "%d,%d,%d,%d,%d,%d,%d,%d,"
                            + "%.3f,%s",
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
                    finite(brakeDemandBps2),
                    finite(regenBrakeBps2),
                    finite(eddyBrakeBps2),
                    finite(airBrakeBps2),
                    finite(emergencyBrakeBps2),
                    finite(eddyTempC),
                    eddyOverheated,
                    finite(airTempC),
                    finite(airEfficiency),
                    finite(regenFadeFactor),
                    regenFailedHandoff,
                    handoffLatencyTicks,
                    circuitGen,
                    resultGen,
                    resultAgeTicks,
                    resultValid,
                    bridgingDetected,
                    pantoConnected,
                    finite(wireVoltageV),
                    finite(drawnPowerW),
                    finite(regenInjectedW),
                    finite(regenAcceptedW),
                    finite(absorberPowerW),
                    finite(absorberVoltageV),
                    finite(ceeSolveMs),
                    mainThreadWaitNs,
                    solverLatencyTicks,
                    finite(cAeroCached),
                    cAeroRecalcCount,
                    finite(rhoEff),
                    finite(davisResistAccelBps2),
                    finite(aeroDragAccelBps2),
                    inTunnel,
                    finite(tunnelBlockageRatio),
                    tunnelHoodDetected,
                    finite(tunnelPressurePeakPa),
                    activeConsistCount,
                    effectiveLoadedChunks,
                    baselineLoadedChunks,
                    hsrAddedChunks,
                    tier1EffectiveChunks,
                    tier2EffectiveChunks,
                    pendingNewGenChunks,
                    newGenRequestsThisTick,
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
