package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.config.Phase2Config;
import com.george_vi.electroenergetics.devices.device.DevicesSavedData;
import com.george_vi.electroenergetics.devices.device.SimulatedDeviceType;
import com.george_vi.electroenergetics.foundation.device.SimpleElectricalDevice;
import com.george_vi.electroenergetics.simulation.BridgeCollector;
import com.george_vi.electroenergetics.simulation.SimulationResults;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * Dedicated CEE 1.1.4 voltage-sensitive regenerative energy absorber ({@code bullet_train:regen_absorber})
 * registered via {@code CEERegistries.SIMULATED_DEVICE_TYPE} (ZERO Mixins, ZERO BlockState mutations).
 *
 * <p>Resolves CEE {@code GeneratingDevice#postTick}'s {@code storedEnergy -= Math.abs(I * V)} reverse-feed
 * limitation (Phase 2 Probe Report §3.2 Option A) while strictly preserving cooperative train-to-train
 * regeneration priority:
 * <ul>
 *   <li>Below {@code regen_absorber_start_voltage_v} (default {@code 15,500 V}): stays in {@code 100 kOhm}
 *       standby ({@code < 2.5 W} trickle), ensuring any accelerating train on the same feeder absorbs
 *       regenerative power first.</li>
 *   <li>Between {@code 15,500 V} and {@code 18,000 V} (both configurable in {@code bullet_train-phase2.toml}):
 *       smoothly ramps shunt conductance (damped quadratic chopper law) down to {@code 40 Ohm} to absorb
 *       surplus regenerative power safely below the {@code 18,000 V} onboard fade threshold and
 *       {@code 20,000 V} catenary limit.</li>
 * </ul>
 */
public class RegenAbsorberDevice extends SimpleElectricalDevice {

    public record AbsorberSummary(
            int deviceCount,
            int enabledCount,
            double totalAbsorbedPowerW,
            double maxTerminalVoltageV,
            double minActiveResistanceOhm
    ) {
        public static final AbsorberSummary EMPTY = new AbsorberSummary(0, 0, 0.0, 0.0, 100_000.0);
    }

    private record DeviceReading(boolean enabled, double voltageV, double absorbedPowerW, double resistanceOhm) {
    }

    private static final Map<ResourceKey<Level>, Map<BlockPos, DeviceReading>> READINGS_BY_DIM = new ConcurrentHashMap<>();
    private static volatile boolean globalTestEnabled = true;

    private double currentResistanceOhm = 100_000.0;
    private double lastVoltageV;
    private double lastAbsorbedPowerW;
    private boolean localEnabled = true;

    public RegenAbsorberDevice(
            Level level,
            BlockPos pos,
            DevicesSavedData deviceSD,
            SimulatedDeviceType<?> type
    ) {
        super(level, pos, deviceSD, type);
    }

    public static void setGlobalEnabled(boolean enabled) {
        globalTestEnabled = enabled;
    }

    public static boolean isGlobalEnabled() {
        return globalTestEnabled;
    }

    public static AbsorberSummary summarizeDimension(ResourceKey<Level> dim) {
        Map<BlockPos, DeviceReading> map = READINGS_BY_DIM.get(dim);
        if (map == null || map.isEmpty()) {
            return AbsorberSummary.EMPTY;
        }
        int count = 0;
        int enabledCount = 0;
        double totalW = 0.0;
        double maxV = 0.0;
        double minR = 100_000.0;
        for (DeviceReading r : map.values()) {
            count++;
            if (r.enabled()) {
                enabledCount++;
            }
            totalW += r.absorbedPowerW();
            maxV = Math.max(maxV, r.voltageV());
            minR = Math.min(minR, r.resistanceOhm());
        }
        return new AbsorberSummary(count, enabledCount, totalW, maxV, minR);
    }

    public static void clearAllReadings() {
        READINGS_BY_DIM.clear();
        globalTestEnabled = true;
    }

    @Override
    public void preTick(BridgeCollector bridges) {
        double rStandby = Phase2Config.regenAbsorberStandbyResistanceOhm();
        double rMin = Phase2Config.regenAbsorberMinResistanceOhm();
        double appliedR = (localEnabled && globalTestEnabled)
                ? Mth.clamp(currentResistanceOhm, rMin, rStandby)
                : rStandby;
        bridges.builder(pos).resistor(0, 1, appliedR);
    }

    @Override
    public void postTick(SimulationResults results) {
        double vStart = Phase2Config.regenAbsorberStartVoltageV();
        double vFull = Math.max(vStart + 100.0, Phase2Config.regenAbsorberFullVoltageV());
        double rStandby = Phase2Config.regenAbsorberStandbyResistanceOhm();
        double rMin = Math.max(1.0, Math.min(rStandby, Phase2Config.regenAbsorberMinResistanceOhm()));

        double v = Math.abs(results.getVoltageAt(pos, 0, 1));
        double p = Math.abs(results.getHeatLoss(pos, 0, 1));
        if (!Double.isFinite(v)) {
            v = 0.0;
        }
        if (!Double.isFinite(p)) {
            p = 0.0;
        }
        this.lastVoltageV = v;
        this.lastAbsorbedPowerW = p;

        boolean active = localEnabled && globalTestEnabled;
        if (!active || v <= vStart) {
            // Smoothly return to high-impedance standby (100 kOhm) below start voltage
            double gPrev = 1.0 / Mth.clamp(this.currentResistanceOhm, rMin, rStandby);
            double gStandby = 1.0 / rStandby;
            double gNext = 0.55 * gStandby + 0.45 * gPrev;
            if (Math.abs(gNext - gStandby) < gStandby * 0.25) {
                gNext = gStandby;
            }
            this.currentResistanceOhm = Mth.clamp(1.0 / Math.max(1.0e-9, gNext), rMin, rStandby);
        } else {
            double frac = Mth.clamp((v - vStart) / (vFull - vStart), 0.0, 1.0);
            double gStandby = 1.0 / rStandby;
            double gMax = 1.0 / rMin;
            // Quadratic conductance curve + 65/35 damping prevents 1-tick voltage hunting oscillation
            double gTarget = gStandby + (gMax - gStandby) * (frac * frac);
            double gPrev = 1.0 / Mth.clamp(this.currentResistanceOhm, rMin, rStandby);
            double gNext = 0.65 * gTarget + 0.35 * gPrev;
            this.currentResistanceOhm = Mth.clamp(1.0 / Math.max(1.0e-9, gNext), rMin, rStandby);
        }

        if (level != null) {
            READINGS_BY_DIM
                    .computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>())
                    .put(pos.immutable(), new DeviceReading(active, this.lastVoltageV, this.lastAbsorbedPowerW, this.currentResistanceOhm));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (level != null) {
            Map<BlockPos, DeviceReading> map = READINGS_BY_DIM.get(level.dimension());
            if (map != null) {
                map.remove(pos);
            }
        }
    }

    @Override
    public void write(CompoundTag tag) {
        tag.putDouble("ResistanceOhm", currentResistanceOhm);
        tag.putBoolean("Enabled", localEnabled);
    }

    @Override
    public void read(CompoundTag tag) {
        if (tag.contains("ResistanceOhm")) {
            this.currentResistanceOhm = Mth.clamp(tag.getDouble("ResistanceOhm"), 1.0, 1.0e7);
        }
        if (tag.contains("Enabled")) {
            this.localEnabled = tag.getBoolean("Enabled");
        }
    }

    public double getLastVoltageV() {
        return lastVoltageV;
    }

    public double getLastAbsorbedPowerW() {
        return lastAbsorbedPowerW;
    }

    public double getCurrentResistanceOhm() {
        return currentResistanceOhm;
    }
}
