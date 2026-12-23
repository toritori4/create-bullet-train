package com.example.bullettrain.control;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.rollingstock.TrainComputerBlockEntity;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * Monitors onboard {@link TrainComputerBlockEntity} 3-axis status (RPM, SU, dual Flywheel/UPS backup)
 * across all cars of a consist and enforces the <b>Server-Side Emergency Brake Latch</b>
 * (Spec v1.2 §3.3; Phase 2 Stage 2A §3.1, {@code 2A-T2}).
 *
 * <p><b>Latch Rules (never bypassed):</b>
 * <ul>
 *   <li>On SU loss (after any Flywheel/UPS backup depletes to 0) or control communication loss while
 *       running (or armed), immediately latches {@code ebLatched = true}, forcing server-side protection
 *       to cut traction to 0 and apply {@code >= b_min} braking.</li>
 *   <li>A momentary RPM recovery ({@code < ebLatchStableRecoveryTicks}, or without driver reset while moving)
 *       <b>NEVER</b> releases {@code ebLatched} (0% false release).</li>
 *   <li>Releases ONLY on: (a) complete stop + healthy SU/comm + driver reset, OR (b) {@code >= 40 ticks}
 *       continuous stable recovery + explicit driver reset.</li>
 *   <li>Non-equipped consists (no {@code TrainComputer}) remain in manual mode with {@code [1] Server Engine
 *       Protection} always active.</li>
 * </ul>
 */
public final class TrainComputerMonitor {

    public enum VirtualBackupMode {
        OFF,
        NONE_BACKUP,
        FLYWHEEL,
        UPS;

        @Nullable
        public static VirtualBackupMode parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "off", "clear", "auto" -> OFF;
                case "none", "none_backup" -> NONE_BACKUP;
                case "flywheel", "system_a" -> FLYWHEEL;
                case "ups", "compact_ups", "system_b" -> UPS;
                default -> null;
            };
        }
    }

    public record ComputerSnapshot(
            boolean hasComputer,
            boolean physicalComputer,
            double computerRpm,
            boolean computerSuOk,
            String backupSource,
            double backupRemainingSeconds,
            boolean suLost,
            boolean commLost,
            boolean ebLatched,
            String ebLatchReason,
            int ebStableRecoveryTicks,
            int ebResetCount,
            boolean atcOperational,
            boolean atoOperational
    ) {
        public static ComputerSnapshot unequipped() {
            return new ComputerSnapshot(
                    false, false, 0.0, false, "none", 0.0,
                    false, false, false, "none", 0, 0,
                    false, false
            );
        }
    }

    private static final class ConsistComputerState {
        // Optional virtual test-bench computer (always superseded if physical TrainComputerBlockEntity exists)
        VirtualBackupMode virtualMode = VirtualBackupMode.OFF;
        double virtualRpm = 128.0;
        int virtualBackupTicks;
        int virtualMaxBackupTicks;

        // Fault injection states for 2A-T2 (negative = permanent ON, 0 = OFF, >0 = remaining ticks)
        int suCutTicks;
        int suRestoreBlipTicks;
        int suCutResumeAfterBlipTicks;
        int commCutTicks;

        // Effective backup tracking when SU cut fault is injected over physical/virtual computer
        boolean suFaultBackupInitialized;
        int suFaultBackupRemainingTicks;

        // Server-side EB latch state
        boolean ebLatched;
        String ebLatchReason = "none";
        int stableRecoveryTicks;
        boolean wasFullyStoppedSinceLatch;
        int stoppedHealthyTicks;
        int ebResetCount;
        boolean computerEverArmed;
        boolean lastSuLost;
        boolean lastCommLost;
        boolean wasAtoRpmBeforeBackup;
        int spaceHoldResetTicks;
    }

    private final Map<UUID, ConsistComputerState> states = new HashMap<>();

    public ComputerSnapshot evaluate(
            TrainConsistSnapshot consist,
            double speedBps,
            boolean controlLinkActive,
            boolean atoRequested
    ) {
        UUID consistId = consist.consistId();
        ConsistComputerState st = states.computeIfAbsent(consistId, k -> new ConsistComputerState());
        boolean isStopped = speedBps <= Phase0aConfig.stopSpeedThresholdBps();

        // Advance timed fault injections
        boolean suCutInjected = false;
        if (st.suRestoreBlipTicks > 0) {
            st.suRestoreBlipTicks--;
            suCutInjected = false;
            if (st.suRestoreBlipTicks == 0 && st.suCutResumeAfterBlipTicks != 0) {
                st.suCutTicks = st.suCutResumeAfterBlipTicks;
                st.suCutResumeAfterBlipTicks = 0;
            }
        } else if (st.suCutTicks < 0) {
            suCutInjected = true;
        } else if (st.suCutTicks > 0) {
            suCutInjected = true;
            st.suCutTicks--;
        }

        boolean commCutInjected = false;
        if (st.commCutTicks < 0) {
            commCutInjected = true;
        } else if (st.commCutTicks > 0) {
            commCutInjected = true;
            st.commCutTicks--;
        }

        // 1. Discover physical TrainComputerBlockEntity across all cars via Loconautics cached SubLevelBlocks
        TrainComputerBlockEntity bestPhysical = null;
        double bestPhysicalScore = -1.0;
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            List<TrainComputerBlockEntity> comps = SubLevelBlocks.findAll(sub, TrainComputerBlockEntity.class);
            for (TrainComputerBlockEntity comp : comps) {
                if (comp == null || comp.isRemoved()) {
                    continue;
                }
                double score = comp.getAbsRpm() + (comp.isPrimarySuOk() ? 1000.0 : 0.0) + comp.getBackupRemainingTicks();
                if (score > bestPhysicalScore) {
                    bestPhysicalScore = score;
                    bestPhysical = comp;
                }
            }
        }

        boolean hasPhysical = bestPhysical != null;
        boolean hasVirtual = !hasPhysical && st.virtualMode != VirtualBackupMode.OFF;
        boolean hasComputer = hasPhysical || hasVirtual;

        if (!hasComputer) {
            // Non-equipped / manual consist: ATC/ATO inactive, server engine protection remains 100% active
            st.ebLatched = false;
            st.ebLatchReason = "none";
            st.stableRecoveryTicks = 0;
            st.wasFullyStoppedSinceLatch = false;
            st.stoppedHealthyTicks = 0;
            st.suFaultBackupInitialized = false;
            st.lastSuLost = false;
            st.lastCommLost = false;
            st.wasAtoRpmBeforeBackup = false;
            st.spaceHoldResetTicks = 0;
            return ComputerSnapshot.unequipped();
        }

        double rawRpm;
        boolean rawPrimarySuOk;
        boolean rawPrimaryAtoOk;
        String backupSource;
        int rawBackupTicks;
        int rawMaxBackupTicks;

        if (hasPhysical) {
            rawRpm = bestPhysical.getAbsRpm();
            rawPrimarySuOk = bestPhysical.isPrimarySuOk();
            rawPrimaryAtoOk = bestPhysical.isPrimaryAtoRpmOk();
            backupSource = bestPhysical.getDetectedBackupSource().wireName();
            rawBackupTicks = bestPhysical.getBackupRemainingTicks();
            rawMaxBackupTicks = switch (bestPhysical.getDetectedBackupSource()) {
                case FLYWHEEL -> Phase2Config.backupFlywheelTicks();
                case COMPACT_UPS, CEE_ACCUMULATOR -> Phase2Config.backupUpsTicks();
                case DUAL -> Math.max(Phase2Config.backupFlywheelTicks(), Phase2Config.backupUpsTicks());
                case NONE -> 0;
            };
        } else {
            rawRpm = st.virtualRpm;
            rawPrimarySuOk = rawRpm >= Phase2Config.computerMinRpmAtc();
            rawPrimaryAtoOk = rawRpm >= Phase2Config.computerMinRpmAto();
            backupSource = switch (st.virtualMode) {
                case FLYWHEEL -> "flywheel";
                case UPS -> "compact_ups";
                default -> "none";
            };
            rawMaxBackupTicks = switch (st.virtualMode) {
                case FLYWHEEL -> Phase2Config.backupFlywheelTicks();
                case UPS -> Phase2Config.backupUpsTicks();
                default -> 0;
            };
            st.virtualMaxBackupTicks = rawMaxBackupTicks;
            if (!suCutInjected && rawPrimarySuOk) {
                st.virtualBackupTicks = Math.min(rawMaxBackupTicks, st.virtualBackupTicks + 4);
            }
            rawBackupTicks = st.virtualBackupTicks;
        }

        // Apply injected SU cut (if any) cleanly on top of physical/virtual backup pool
        double effectiveRpm = suCutInjected ? 0.0 : rawRpm;
        boolean effectivePrimarySuOk = !suCutInjected && rawPrimarySuOk;
        boolean effectivePrimaryAtoOk = !suCutInjected && rawPrimaryAtoOk;
        int effectiveBackupTicks;

        if (suCutInjected) {
            if (!st.suFaultBackupInitialized) {
                st.suFaultBackupInitialized = true;
                st.suFaultBackupRemainingTicks = rawBackupTicks;
            }
            if (st.suFaultBackupRemainingTicks > 0) {
                st.suFaultBackupRemainingTicks--;
            }
            effectiveBackupTicks = st.suFaultBackupRemainingTicks;
            if (hasVirtual) {
                st.virtualBackupTicks = effectiveBackupTicks;
            }
        } else {
            if (st.suFaultBackupInitialized) {
                if (hasVirtual) {
                    st.virtualBackupTicks = Math.min(rawMaxBackupTicks, st.suFaultBackupRemainingTicks + 4);
                }
                st.suFaultBackupInitialized = false;
            }
            effectiveBackupTicks = rawBackupTicks;
        }

        boolean suLost = !effectivePrimarySuOk && effectiveBackupTicks <= 0;
        boolean commLost = !controlLinkActive || commCutInjected;
        st.lastSuLost = suLost;
        st.lastCommLost = commLost;

        // B-11: Latch pre-outage 128 RPM ATO tier while riding through physical/virtual backup power
        if (effectivePrimarySuOk) {
            st.wasAtoRpmBeforeBackup = effectivePrimaryAtoOk;
        } else if (effectiveBackupTicks <= 0) {
            st.wasAtoRpmBeforeBackup = false;
        } else if (hasPhysical && bestPhysical.isAtoBackupLatched()) {
            st.wasAtoRpmBeforeBackup = true;
        }

        if (!suLost && !commLost && (!isStopped || atoRequested || effectivePrimarySuOk)) {
            st.computerEverArmed = true;
        }

        // 2. Server-side Emergency Brake Latch evaluation
        if ((suLost || commLost) && (!isStopped || st.computerEverArmed || st.ebLatched)) {
            if (!st.ebLatched) {
                CreateBulletTrain.LOGGER.info(
                        "[Phase2A] EB LATCHED on consist {} (reason={}, rpm={}, backup={}t, commLost={}, v={} b/s)",
                        consistId.toString().substring(0, 8),
                        suLost && commLost ? "SU_AND_COMM_LOSS" : (suLost ? "SU_LOSS" : "COMM_LOSS"),
                        String.format(Locale.ROOT, "%.1f", effectiveRpm),
                        effectiveBackupTicks,
                        commLost,
                        String.format(Locale.ROOT, "%.2f", speedBps)
                );
            }
            st.ebLatched = true;
            st.ebLatchReason = (suLost && commLost) ? "SU_AND_COMM_LOSS" : (suLost ? "SU_LOSS" : "COMM_LOSS");
            st.stableRecoveryTicks = 0;
            st.stoppedHealthyTicks = 0;
            if (isStopped) {
                st.wasFullyStoppedSinceLatch = true;
            }
        } else if (st.ebLatched) {
            // Fault is currently cleared, but latch MUST stay held!
            st.stableRecoveryTicks++;
            if (isStopped) {
                st.wasFullyStoppedSinceLatch = true;
                st.stoppedHealthyTicks++;
            } else {
                st.stoppedHealthyTicks = 0;
            }
            // Note: momentary RPM recovery (< ebLatchStableRecoveryTicks, or without explicit reset)
            // NEVER clears st.ebLatched here. Release happens ONLY via explicit driver reset once eligible.
        } else {
            st.ebLatchReason = "none";
            st.stableRecoveryTicks = 0;
            st.wasFullyStoppedSinceLatch = false;
            st.stoppedHealthyTicks = 0;
        }

        boolean atcOperational = !st.ebLatched && !suLost && !commLost;
        boolean atoOperational = atcOperational && (effectivePrimaryAtoOk || (effectiveBackupTicks > 0 && st.wasAtoRpmBeforeBackup));

        return new ComputerSnapshot(
                true,
                hasPhysical,
                effectiveRpm,
                effectivePrimarySuOk,
                backupSource,
                effectiveBackupTicks / 20.0,
                suLost,
                commLost,
                st.ebLatched,
                st.ebLatchReason,
                st.stableRecoveryTicks,
                st.ebResetCount,
                atcOperational,
                atoOperational
        );
    }

    public enum ResetStatus {
        RELEASED,
        NOT_LATCHED,
        FAULT_ACTIVE,
        WAIT_RECOVERY
    }

    /**
     * Explicit driver reset operation (survival right-click on {@code TrainComputerBlock},
     * standstill cab {@code Space} hold, or {@code /btdebug phase2a reset_eb}).
     * Succeeds ONLY when physical &amp; injected power/comm are healthy AND either the train came to a complete stop
     * since latching OR continuous healthy recovery has reached {@code >= ebLatchStableRecoveryTicks} (40 ticks).
     */
    public ResetResult tryResetEmergencyBrake(UUID consistId, double currentSpeedBps) {
        ConsistComputerState st = states.get(consistId);
        int requiredTicks = Phase2Config.ebLatchStableRecoveryTicks();
        if (st == null || !st.ebLatched) {
            return new ResetResult(false, "EB is not latched.", ResetStatus.NOT_LATCHED, 0, requiredTicks);
        }
        boolean suCut = st.lastSuLost || (st.suCutTicks != 0 && st.suRestoreBlipTicks <= 0);
        boolean commCut = st.lastCommLost || st.commCutTicks != 0;
        if (suCut || commCut) {
            return new ResetResult(
                    false,
                    "REFUSED: fault still active (suLost=" + suCut + ", commLost=" + commCut + ").",
                    ResetStatus.FAULT_ACTIVE,
                    st.stableRecoveryTicks,
                    requiredTicks
            );
        }
        boolean isStopped = currentSpeedBps <= Phase0aConfig.stopSpeedThresholdBps();
        boolean eligibleByStop = isStopped && st.wasFullyStoppedSinceLatch;
        boolean eligibleByStableRecovery = st.stableRecoveryTicks >= requiredTicks;

        if (!eligibleByStop && !eligibleByStableRecovery) {
            return new ResetResult(
                    false,
                    String.format(
                            Locale.ROOT,
                            "REFUSED: latch held (stopped=%s, stableTicks=%d/%d).",
                            isStopped,
                            st.stableRecoveryTicks,
                            requiredTicks
                    ),
                    ResetStatus.WAIT_RECOVERY,
                    st.stableRecoveryTicks,
                    requiredTicks
            );
        }

        st.ebLatched = false;
        st.ebLatchReason = "none";
        st.stableRecoveryTicks = 0;
        st.wasFullyStoppedSinceLatch = false;
        st.stoppedHealthyTicks = 0;
        st.spaceHoldResetTicks = 0;
        st.ebResetCount++;
        return new ResetResult(
                true,
                "EB latch RELEASED (" + (eligibleByStop ? "after full stop" : "after " + requiredTicks + "-tick stable recovery")
                        + ", totalResets=" + st.ebResetCount + ").",
                ResetStatus.RELEASED,
                requiredTicks,
                requiredTicks
        );
    }

    /**
     * Tracks continuous driver {@code Space}-key hold at standstill while EB is latched and healthy,
     * returning {@code true} once the hold crosses the 20-tick (1.0 s) survival reset threshold.
     */
    public boolean tickSpaceHoldReset(UUID consistId, boolean spaceHeldAtStandstillAndHealthy) {
        ConsistComputerState st = states.get(consistId);
        if (st == null || !st.ebLatched || !spaceHeldAtStandstillAndHealthy) {
            if (st != null) {
                st.spaceHoldResetTicks = 0;
            }
            return false;
        }
        st.spaceHoldResetTicks++;
        return st.spaceHoldResetTicks >= 20;
    }

    public record ResetResult(
            boolean released,
            String message,
            ResetStatus status,
            int stableRecoveryTicks,
            int requiredTicks
    ) {
        public ResetResult(boolean released, String message) {
            this(released, message, released ? ResetStatus.RELEASED : ResetStatus.WAIT_RECOVERY, 0, 0);
        }
    }

    public void setVirtualComputer(UUID consistId, VirtualBackupMode mode, double rpm) {
        ConsistComputerState st = states.computeIfAbsent(consistId, k -> new ConsistComputerState());
        st.virtualMode = mode == null ? VirtualBackupMode.OFF : mode;
        st.virtualRpm = Math.max(0.0, Math.min(256.0, rpm));
        int maxTicks = switch (st.virtualMode) {
            case FLYWHEEL -> Phase2Config.backupFlywheelTicks();
            case UPS -> Phase2Config.backupUpsTicks();
            default -> 0;
        };
        st.virtualMaxBackupTicks = maxTicks;
        st.virtualBackupTicks = maxTicks;
        st.suFaultBackupInitialized = false;
        if (st.virtualMode != VirtualBackupMode.OFF) {
            st.computerEverArmed = true;
        }
    }

    /**
     * Injects SU cutout fault: {@code ticks < 0} = latched ON, {@code 0} = OFF, {@code > 0} = timed ticks.
     * If {@code drainBackupImmediately} is true, empties remaining backup pool immediately to test immediate latch.
     */
    public void injectSuCut(UUID consistId, int ticks, boolean drainBackupImmediately) {
        ConsistComputerState st = states.computeIfAbsent(consistId, k -> new ConsistComputerState());
        st.suCutTicks = ticks;
        st.suRestoreBlipTicks = 0;
        st.suCutResumeAfterBlipTicks = 0;
        if (ticks == 0) {
            st.suFaultBackupInitialized = false;
        } else if (drainBackupImmediately) {
            st.suFaultBackupInitialized = true;
            st.suFaultBackupRemainingTicks = 0;
            st.virtualBackupTicks = 0;
        }
    }

    /**
     * Restores SU momentarily for {@code blipTicks} (e.g. 10 ticks &lt; 40), then resumes permanent SU cut
     * so {@code 2A-T2} can verify 0% spurious EB latch release on momentary RPM recovery.
     */
    public void injectSuRestoreBlip(UUID consistId, int blipTicks) {
        ConsistComputerState st = states.computeIfAbsent(consistId, k -> new ConsistComputerState());
        st.suRestoreBlipTicks = Math.max(1, blipTicks);
        st.suCutResumeAfterBlipTicks = -1;
        st.suFaultBackupInitialized = true;
        st.suFaultBackupRemainingTicks = 0;
        st.virtualBackupTicks = 0;
    }

    public void injectCommCut(UUID consistId, int ticks) {
        ConsistComputerState st = states.computeIfAbsent(consistId, k -> new ConsistComputerState());
        st.commCutTicks = ticks;
    }

    public void removeTrain(UUID consistId) {
        states.remove(consistId);
    }

    public void clearAll() {
        states.clear();
    }

    /**
     * Reads any non-blank rolling stock profile ID persisted on a physical {@link TrainComputerBlockEntity}
     * within the consist (plot-clipped, zero chunk scans, zero BlockState writes).
     */
    @Nullable
    public String findPersistedProfileId(TrainConsistSnapshot consist) {
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            var plot = sub.getPlot();
            var bb = plot != null ? plot.getBoundingBox() : null;
            List<TrainComputerBlockEntity> comps = SubLevelBlocks.findAll(sub, TrainComputerBlockEntity.class);
            for (TrainComputerBlockEntity comp : comps) {
                if (comp == null || comp.isRemoved()) {
                    continue;
                }
                if (bb != null) {
                    var pos = comp.getBlockPos();
                    if (pos.getX() < bb.minX() || pos.getX() > bb.maxX()
                            || pos.getY() < bb.minY() || pos.getY() > bb.maxY()
                            || pos.getZ() < bb.minZ() || pos.getZ() > bb.maxZ()) {
                        continue;
                    }
                }
                String prof = comp.getRollingStockProfileId();
                if (prof != null && !prof.isBlank()) {
                    return prof;
                }
            }
        }
        return null;
    }

    /**
     * Persists a rolling stock profile ID onto any physical {@link TrainComputerBlockEntity} in the consist
     * (pure BlockEntity NBT update, zero BlockState mutation).
     */
    public int writePersistedProfileId(TrainConsistSnapshot consist, String profileId) {
        int updated = 0;
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            var plot = sub.getPlot();
            var bb = plot != null ? plot.getBoundingBox() : null;
            List<TrainComputerBlockEntity> comps = SubLevelBlocks.findAll(sub, TrainComputerBlockEntity.class);
            for (TrainComputerBlockEntity comp : comps) {
                if (comp == null || comp.isRemoved()) {
                    continue;
                }
                if (bb != null) {
                    var pos = comp.getBlockPos();
                    if (pos.getX() < bb.minX() || pos.getX() > bb.maxX()
                            || pos.getY() < bb.minY() || pos.getY() > bb.maxY()
                            || pos.getZ() < bb.minZ() || pos.getZ() > bb.maxZ()) {
                        continue;
                    }
                }
                comp.setRollingStockProfileId(profileId);
                updated++;
            }
        }
        return updated;
    }
}
