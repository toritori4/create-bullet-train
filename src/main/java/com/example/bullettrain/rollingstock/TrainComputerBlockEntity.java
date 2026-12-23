package com.example.bullettrain.rollingstock;

import com.example.bullettrain.config.Phase2Config;
import com.george_vi.electroenergetics.content.accumulator.AccumulatorBlockEntity;
import com.simibubi.create.content.kinetics.KineticNetwork;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.flywheel.FlywheelBlockEntity;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * BlockEntity for {@link TrainComputerBlock} monitoring Create 3-axis kinetic requirements:
 * <ol>
 *   <li>Minimum RPM (ATC {@code >= 32 RPM}, ATO + Active Tilting {@code >= 128 RPM})</li>
 *   <li>Required SU capacity headroom ({@code !isOverStressed()})</li>
 *   <li>Dual power-loss backup:
 *     <ul>
 *       <li>System A ({@code 5×5} cars): {@link FlywheelBlockEntity} on the same {@link KineticNetwork} ({@code 12.0 s})</li>
 *       <li>System B ({@code 3×3} cars): adjacent {@link CompactUpsBlockEntity} or charged CEE
 *           {@link AccumulatorBlockEntity} ({@code 10.0 s})</li>
 *     </ul>
 *   </li>
 * </ol>
 *
 * <p>Never mutates {@link BlockState} during motion.
 */
public class TrainComputerBlockEntity extends KineticBlockEntity {

    public enum BackupSource {
        NONE("none"),
        FLYWHEEL("flywheel"),
        COMPACT_UPS("compact_ups"),
        CEE_ACCUMULATOR("cee_accumulator"),
        DUAL("dual");

        private final String wireName;

        BackupSource(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    private BackupSource detectedBackupSource = BackupSource.NONE;
    private int backupRemainingTicks;
    private int maxBackupTicks;
    private boolean lastPrimarySuOk;
    private boolean lastPrimaryAtoRpmOk;
    private boolean atoRpmLatchedForBackup;
    private BackupSource lastSyncedBackupSource = BackupSource.NONE;
    private int lastSyncedBackupBucket = -1;
    private boolean lastSyncedPrimarySuOk;
    private boolean lastSyncedPrimaryAtoOk;
    private String rollingStockProfileId = "";

    public TrainComputerBlockEntity(BlockEntityType<?> typeIn, BlockPos pos, BlockState state) {
        super(typeIn, pos, state);
    }

    @Override
    public float calculateStressApplied() {
        float impact = (float) Phase2Config.computerStressImpactPerRpm();
        this.lastStressApplied = impact;
        return impact;
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide) {
            return;
        }

        double absRpm = Math.abs(getSpeed());
        boolean notOverStressed = !isOverStressed();
        boolean primaryAtcOk = notOverStressed && absRpm >= Phase2Config.computerMinRpmAtc();
        boolean primaryAtoOk = notOverStressed && absRpm >= Phase2Config.computerMinRpmAto();

        // System A: Flywheel on the exact same Create KineticNetwork (zero BFS, zero Mixins)
        boolean hasFlywheel = false;
        if (hasNetwork()) {
            KineticNetwork net = getOrCreateNetwork();
            if (net != null && net.members != null) {
                for (KineticBlockEntity member : net.members.keySet()) {
                    if (member instanceof FlywheelBlockEntity && !member.isRemoved()) {
                        hasFlywheel = true;
                        break;
                    }
                }
            }
        }

        // System B: Adjacent 1x1x1 Compact UPS or charged CEE Accumulator (for 3x3 cross-section cars)
        boolean hasCompactUps = false;
        boolean hasCeeAccumulator = false;
        for (Direction dir : Direction.values()) {
            BlockPos neighborPos = worldPosition.relative(dir);
            if (!level.isLoaded(neighborPos)) {
                continue;
            }
            BlockEntity neighborBe = level.getBlockEntity(neighborPos);
            if (neighborBe instanceof CompactUpsBlockEntity ups && !ups.isRemoved()) {
                if (primaryAtcOk) {
                    ups.rechargeTick();
                }
                if (ups.hasCharge()) {
                    hasCompactUps = true;
                }
            } else if (neighborBe instanceof AccumulatorBlockEntity acc && !acc.isRemoved()) {
                if (acc.cell1Charge > 1.0e-3 || (acc.isDoubleCell && acc.cell2Charge > 1.0e-3)) {
                    hasCeeAccumulator = true;
                }
            }
        }

        boolean hasSystemB = hasCompactUps || hasCeeAccumulator;
        if (hasFlywheel && hasSystemB) {
            this.detectedBackupSource = BackupSource.DUAL;
            this.maxBackupTicks = Math.max(Phase2Config.backupFlywheelTicks(), Phase2Config.backupUpsTicks());
        } else if (hasFlywheel) {
            this.detectedBackupSource = BackupSource.FLYWHEEL;
            this.maxBackupTicks = Phase2Config.backupFlywheelTicks();
        } else if (hasCompactUps) {
            this.detectedBackupSource = BackupSource.COMPACT_UPS;
            this.maxBackupTicks = Phase2Config.backupUpsTicks();
        } else if (hasCeeAccumulator) {
            this.detectedBackupSource = BackupSource.CEE_ACCUMULATOR;
            this.maxBackupTicks = Phase2Config.backupUpsTicks();
        } else {
            this.detectedBackupSource = BackupSource.NONE;
            this.maxBackupTicks = 0;
        }

        if (primaryAtcOk) {
            // Recharge backup store smoothly while primary SU is healthy and latch whether 128 RPM ATO tier was active
            this.atoRpmLatchedForBackup = primaryAtoOk;
            if (this.maxBackupTicks > 0) {
                this.backupRemainingTicks = Math.min(this.maxBackupTicks, this.backupRemainingTicks + 4);
            } else {
                this.backupRemainingTicks = 0;
            }
        } else if (this.backupRemainingTicks > 0) {
            // Drain backup ticks during power/SU cutout (System B UPS drains in lockstep if present)
            this.backupRemainingTicks = Math.max(0, this.backupRemainingTicks - 1);
            if (this.backupRemainingTicks == 0) {
                this.atoRpmLatchedForBackup = false;
            }
            if (hasCompactUps && !hasFlywheel) {
                for (Direction dir : Direction.values()) {
                    BlockPos neighborPos = worldPosition.relative(dir);
                    if (level.isLoaded(neighborPos)
                            && level.getBlockEntity(neighborPos) instanceof CompactUpsBlockEntity ups
                            && !ups.isRemoved()
                            && ups.hasCharge()) {
                        ups.consumeTick();
                        break;
                    }
                }
            }
        } else {
            this.atoRpmLatchedForBackup = false;
        }

        this.lastPrimarySuOk = primaryAtcOk;
        this.lastPrimaryAtoRpmOk = primaryAtoOk;

        // Sync goggle/client BlockEntity state without mutating BlockState (zero setBlock writes)
        int backupBucket = this.backupRemainingTicks == 0 ? 0 : (this.backupRemainingTicks + 9) / 10;
        if (this.lastPrimarySuOk != this.lastSyncedPrimarySuOk
                || this.lastPrimaryAtoRpmOk != this.lastSyncedPrimaryAtoOk
                || this.detectedBackupSource != this.lastSyncedBackupSource
                || backupBucket != this.lastSyncedBackupBucket) {
            this.lastSyncedPrimarySuOk = this.lastPrimarySuOk;
            this.lastSyncedPrimaryAtoOk = this.lastPrimaryAtoRpmOk;
            this.lastSyncedBackupSource = this.detectedBackupSource;
            this.lastSyncedBackupBucket = backupBucket;
            sendData();
        }
    }

    public double getAbsRpm() {
        return Math.abs(getSpeed());
    }

    public boolean isPrimarySuOk() {
        return lastPrimarySuOk;
    }

    public boolean isPrimaryAtoRpmOk() {
        return lastPrimaryAtoRpmOk;
    }

    public BackupSource getDetectedBackupSource() {
        return detectedBackupSource;
    }

    public int getBackupRemainingTicks() {
        return backupRemainingTicks;
    }

    public double getBackupRemainingSeconds() {
        return backupRemainingTicks / 20.0;
    }

    public boolean isAtcPowered() {
        return lastPrimarySuOk || backupRemainingTicks > 0;
    }

    public boolean isAtoBackupLatched() {
        return atoRpmLatchedForBackup;
    }

    public boolean isAtoPowered() {
        return lastPrimaryAtoRpmOk || (backupRemainingTicks > 0 && atoRpmLatchedForBackup);
    }

    public String getRollingStockProfileId() {
        return rollingStockProfileId;
    }

    public void setRollingStockProfileId(String profileId) {
        this.rollingStockProfileId = profileId != null ? profileId.trim() : "";
        setChanged();
        if (level != null && !level.isClientSide) {
            sendData();
        }
    }

    @Override
    protected void write(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(compound, registries, clientPacket);
        compound.putInt("BackupTicks", backupRemainingTicks);
        compound.putInt("MaxBackupTicks", maxBackupTicks);
        compound.putString("BackupSource", detectedBackupSource.wireName());
        compound.putBoolean("PrimarySuOk", lastPrimarySuOk);
        compound.putBoolean("PrimaryAtoOk", lastPrimaryAtoRpmOk);
        compound.putBoolean("AtoBackupLatch", atoRpmLatchedForBackup);
        if (rollingStockProfileId != null && !rollingStockProfileId.isEmpty()) {
            compound.putString("RollingStockProfile", rollingStockProfileId);
        }
    }

    @Override
    protected void read(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(compound, registries, clientPacket);
        this.backupRemainingTicks = compound.getInt("BackupTicks");
        this.maxBackupTicks = compound.getInt("MaxBackupTicks");
        this.lastPrimarySuOk = compound.getBoolean("PrimarySuOk");
        this.lastPrimaryAtoRpmOk = compound.getBoolean("PrimaryAtoOk");
        this.atoRpmLatchedForBackup = compound.contains("AtoBackupLatch")
                ? compound.getBoolean("AtoBackupLatch")
                : this.lastPrimaryAtoRpmOk;
        this.rollingStockProfileId = compound.contains("RollingStockProfile")
                ? compound.getString("RollingStockProfile")
                : "";
        String src = compound.getString("BackupSource");
        this.detectedBackupSource = BackupSource.NONE;
        for (BackupSource candidate : BackupSource.values()) {
            if (candidate.wireName().equals(src)) {
                this.detectedBackupSource = candidate;
                break;
            }
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        double rpm = Math.abs(getSpeed());
        String tierKey = !isAtcPowered()
                ? "tooltip.bullet_train.train_computer.tier.offline"
                : (rpm >= Phase2Config.computerMinRpmAto()
                        ? "tooltip.bullet_train.train_computer.tier.ato_atc"
                        : "tooltip.bullet_train.train_computer.tier.atc");
        String backupKey = "tooltip.bullet_train.train_computer.backup." + detectedBackupSource.wireName();
        tooltip.add(Component.literal("    ").append(Component.translatable(
                "tooltip.bullet_train.train_computer.status",
                Component.translatable(tierKey),
                String.format(Locale.ROOT, "%.1f", rpm),
                Component.translatable(backupKey),
                String.format(Locale.ROOT, "%.1f", backupRemainingTicks / 20.0)
        )).withStyle(isAtcPowered() ? ChatFormatting.AQUA : ChatFormatting.RED));
        return true;
    }
}
