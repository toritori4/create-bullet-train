package com.example.bullettrain.control;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.datapack.RollingStockProfile;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * Davis Aerodynamic Resistance Cache &amp; Tunnel / Portal Hood Micro-Pressure Wave Model
 * (Spec v1.2 §4.3; Phase 2 Stage 2B §4.1(2), {@code 2B-T2}).
 *
 * <p>Implements:
 * <ul>
 *   <li>Davis equation: {@code F_resist(v) = m*(A + B*v) + C_aero * rho_eff * v^2}.</li>
 *   <li><b>Zero-Recalculation Cache:</b> {@code C_aero} is calculated strictly ONCE per consist assembly /
 *       topology change (keyed by {@link TrainConsistSnapshot#topologyFingerprint()}) and NEVER recomputed
 *       during normal running ({@code cAeroRecalcCountDuringMotion == 0}).</li>
 *   <li><b>Read-Only Tunnel &amp; Hood Sensing:</b> samples solid world enclosure around the lead car nose
 *       to derive blockage ratio {@code beta}, elevated effective density {@code rho_eff}, portal entry
 *       micro-pressure wave peak (Pa), and Shinkansen portal hood mitigation (flared opening, roof/side
 *       relief slits, and acoustic buffer blocks) with ZERO {@code BlockState} mutations.</li>
 * </ul>
 */
public final class AerodynamicsModel {

    public record AeroSnapshot(
            double cAeroCached,
            int cAeroRecalcCountDuringMotion,
            double rhoEff,
            double davisResistAccelBps2,
            double extraAeroDragAccelBps2,
            boolean inTunnel,
            double tunnelBlockageRatio,
            boolean tunnelHoodDetected,
            double tunnelPressurePeakPa,
            float tunnelPressureNorm
    ) {
        public static AeroSnapshot disabled(double speedBps) {
            double b = Phase2Config.aeroDavisB();
            return new AeroSnapshot(
                    0.0, 0, Phase2Config.aeroAirDensityOpen(),
                    b * speedBps, 0.0,
                    false, 0.0, false, 0.0, 0.0f
            );
        }
    }

    private static final class ConsistAeroState {
        String cachedFingerprint;
        String cachedProfileKey = "";
        double cachedCAero;
        double cachedTrainCrossSectionM2 = 12.0;
        int recalcCountDuringMotion;
        int recalcCountOnProfileReload;

        boolean prevInTunnel;
        boolean currentTunnelHasHood;
        double currentHoodMitigation;
        double activePressureWavePa;
        double smoothedBlockageRatio;
    }

    private final Map<UUID, ConsistAeroState> states = new HashMap<>();

    public void resetMotionRecalcCounter(UUID consistId) {
        ConsistAeroState st = states.get(consistId);
        if (st != null) {
            st.recalcCountDuringMotion = 0;
            st.recalcCountOnProfileReload = 0;
        }
    }

    public void resetAllMotionRecalcCounters() {
        for (ConsistAeroState st : states.values()) {
            st.recalcCountDuringMotion = 0;
            st.recalcCountOnProfileReload = 0;
        }
    }

    public int getProfileReloadRecalcCount(UUID consistId) {
        ConsistAeroState st = states.get(consistId);
        return st != null ? st.recalcCountOnProfileReload : 0;
    }

    public AeroSnapshot evaluate(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps,
            double totalMass
    ) {
        return evaluate(level, consist, cursor, speedBps, totalMass, null, 0L);
    }

    public AeroSnapshot evaluate(
            ServerLevel level,
            TrainConsistSnapshot consist,
            TrackCursor cursor,
            double speedBps,
            double totalMass,
            @Nullable RollingStockProfile profile,
            long profileReloadGeneration
    ) {
        if (!Phase2Config.aeroEnabled()) {
            return AeroSnapshot.disabled(speedBps);
        }

        UUID consistId = consist.consistId();
        ConsistAeroState st = states.computeIfAbsent(consistId, k -> new ConsistAeroState());
        String fp = consist.topologyFingerprint();
        double cAeroMult = profile != null ? profile.aerodynamics().cAeroMultiplier() : 1.0;
        String profKey = (profile != null ? profile.id().toString() : "default") + "|g" + profileReloadGeneration;

        // 1. Strict cache lookup: compute C_aero ONLY on initial discovery, topology change, or datapack /reload change
        if (st.cachedFingerprint == null) {
            computeAndCacheAerodynamics(st, consist, cAeroMult);
            st.cachedFingerprint = fp;
            st.cachedProfileKey = profKey;
        } else if (!st.cachedFingerprint.equals(fp)) {
            computeAndCacheAerodynamics(st, consist, cAeroMult);
            st.cachedFingerprint = fp;
            st.cachedProfileKey = profKey;
            if (speedBps > Phase0aConfig.stopSpeedThresholdBps()) {
                st.recalcCountDuringMotion++;
            }
        } else if (!st.cachedProfileKey.equals(profKey)) {
            // Datapack /reload or profile switch: recompute ONCE cleanly without incrementing motion-recalc fault counter
            computeAndCacheAerodynamics(st, consist, cAeroMult);
            st.cachedProfileKey = profKey;
            st.recalcCountOnProfileReload++;
        }

        // 2. Read-only tunnel cross-section & portal hood sensing around lead car nose
        Vector3d nosePos = cursor.obsBodyPosCopy();
        Vector3d fwd = cursor.travelDirCopy();
        boolean hasPose = cursor.hasObsBodyPos() && fwd.lengthSquared() > 1.0e-6;
        if (hasPose) {
            fwd.normalize();
        }

        TunnelSample sample = hasPose
                ? scanTunnelCrossSection(level, nosePos, fwd, st.cachedTrainCrossSectionM2)
                : TunnelSample.OPEN_AIR;

        boolean inTunnel = sample.inTunnel();
        if (inTunnel && !st.prevInTunnel) {
            // Just entered a tunnel portal -> inspect portal hood geometry once at entry!
            HoodSample hood = scanPortalHood(level, nosePos, fwd, sample.clearAreaM2());
            st.currentTunnelHasHood = hood.hoodDetected();
            st.currentHoodMitigation = hood.mitigationFactor();

            double rho0 = Phase2Config.aeroAirDensityOpen();
            double beta = Mth.clamp(sample.blockageRatio(), 0.15, 0.72);
            double oneMinusBeta = Math.max(0.25, 1.0 - beta);
            double rawPeakPa = 0.5 * rho0 * speedBps * speedBps
                    * (beta * (1.0 + beta)) / (oneMinusBeta * oneMinusBeta);
            st.activePressureWavePa = rawPeakPa * (1.0 - st.currentHoodMitigation);
        } else if (inTunnel) {
            // Smoothly decay entry pressure wave while maintaining steady-state bore pressure
            double rho0 = Phase2Config.aeroAirDensityOpen();
            double beta = Mth.clamp(sample.blockageRatio(), 0.10, 0.72);
            double steadyPa = 0.12 * 0.5 * rho0 * speedBps * speedBps * beta;
            st.activePressureWavePa = steadyPa + (st.activePressureWavePa - steadyPa) * 0.88;
        } else {
            st.currentTunnelHasHood = false;
            st.currentHoodMitigation = 0.0;
            st.activePressureWavePa *= 0.72;
            if (st.activePressureWavePa < 1.0) {
                st.activePressureWavePa = 0.0;
            }
        }
        st.prevInTunnel = inTunnel;

        double targetBeta = inTunnel ? sample.blockageRatio() : 0.0;
        st.smoothedBlockageRatio = inTunnel
                ? (0.55 * targetBeta + 0.45 * st.smoothedBlockageRatio)
                : (0.40 * st.smoothedBlockageRatio);
        if (!inTunnel && st.smoothedBlockageRatio < 0.005) {
            st.smoothedBlockageRatio = 0.0;
        }

        // 3. Davis equation: F_resist = m*(A + B*v) + C_aero * rho_eff * v^2
        double rho0 = Phase2Config.aeroAirDensityOpen();
        double betaEff = Mth.clamp(st.smoothedBlockageRatio, 0.0, 0.75);
        double rhoEff;
        if (betaEff > 1.0e-3) {
            double oneMinusB = Math.max(0.25, 1.0 - betaEff);
            double tunnelBoost = Phase2Config.aeroTunnelBlockageGain() * betaEff / (oneMinusB * oneMinusB);
            rhoEff = rho0 * (1.0 + tunnelBoost);
        } else {
            rhoEff = rho0;
        }

        double massSafe = Math.max(1.0, totalMass);
        double baseDavisA = profile != null ? profile.aerodynamics().davisA() : Phase2Config.aeroDavisA();
        double baseDavisB = profile != null ? profile.aerodynamics().davisB() : Phase2Config.aeroDavisB();
        double davisA = speedBps > 0.05 ? baseDavisA : 0.0;
        double davisB = baseDavisB;
        double extraAeroAccel = (st.cachedCAero * rhoEff * speedBps * speedBps) / massSafe;
        double totalDavisAccel = davisA + davisB * speedBps + extraAeroAccel;

        float pressureNorm = (float) Mth.clamp(st.activePressureWavePa / 8000.0, 0.0, 1.0);

        return new AeroSnapshot(
                st.cachedCAero,
                st.recalcCountDuringMotion,
                rhoEff,
                totalDavisAccel,
                extraAeroAccel,
                inTunnel,
                betaEff,
                st.currentTunnelHasHood,
                st.activePressureWavePa,
                pressureNorm
        );
    }

    private static void computeAndCacheAerodynamics(ConsistAeroState st, TrainConsistSnapshot consist, double cAeroMultiplier) {
        double avgWidth = 3.0;
        double avgHeight = 4.0;
        int validBoxes = 0;
        double sumW = 0.0;
        double sumH = 0.0;
        for (BoundingBox3dc bb : consist.allCarWorldBoxes()) {
            if (bb == null) {
                continue;
            }
            double spanX = Math.max(0.5, bb.maxX() - bb.minX());
            double spanZ = Math.max(0.5, bb.maxZ() - bb.minZ());
            double width = Math.min(spanX, spanZ);
            double height = Math.max(1.5, bb.maxY() - bb.minY());
            sumW += Mth.clamp(width, 2.5, 6.0);
            sumH += Mth.clamp(height, 2.5, 6.0);
            validBoxes++;
        }
        if (validBoxes > 0) {
            avgWidth = sumW / validBoxes;
            avgHeight = sumH / validBoxes;
        }
        double crossSectionM2 = avgWidth * avgHeight;
        st.cachedTrainCrossSectionM2 = crossSectionM2;

        // C_aero scales gently with consist length & frontal area (streamlined nose + skin friction per car)
        int cars = Math.max(1, consist.carCount());
        double baseC = Phase2Config.aeroBaseDragCoeff();
        double frontalFactor = crossSectionM2 / 12.0; // Normalized to 3x4 reference EMU cross-section
        double lengthSkinFactor = 0.65 + 0.35 * (cars / 6.0);
        double safeMult = Double.isFinite(cAeroMultiplier) ? Mth.clamp(cAeroMultiplier, 0.25, 4.0) : 1.0;
        st.cachedCAero = baseC * frontalFactor * lengthSkinFactor * safeMult;
    }

    private record TunnelSample(boolean inTunnel, double clearAreaM2, double blockageRatio) {
        static final TunnelSample OPEN_AIR = new TunnelSample(false, 999.0, 0.0);
    }

    private record HoodSample(boolean hoodDetected, double mitigationFactor) {
    }

    /**
     * Read-only ray-probe of ceiling and left/right walls at the lead carriage cross-section.
     * Detects enclosed tunnel bore and measures inner cross-sectional clearance area.
     */
    private static TunnelSample scanTunnelCrossSection(
            ServerLevel level,
            Vector3d nosePos,
            Vector3d fwd,
            double trainCrossSectionM2
    ) {
        // Horizontal perpendicular right vector (-fwd.z, 0, fwd.x)
        double rx = -fwd.z;
        double rz = fwd.x;
        double rLen = Math.hypot(rx, rz);
        if (rLen < 1.0e-5) {
            rx = 0.0;
            rz = 1.0;
        } else {
            rx /= rLen;
            rz /= rLen;
        }

        int baseY = Mth.floor(nosePos.y);
        int roofHits = 0;
        int roofTotal = 0;
        double roofHeightSum = 0.0;
        int wallHits = 0;
        double leftClearSum = 0.0;
        double rightClearSum = 0.0;
        int sliceSamples = 0;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        // Probe 3 longitudinal slices (-2, 0, +2 blocks around nose) for rock-solid tunnel detection
        for (int sOff = -2; sOff <= 2; sOff += 2) {
            double sx = nosePos.x + fwd.x * sOff;
            double sz = nosePos.z + fwd.z * sOff;
            int cx = Mth.floor(sx);
            int cz = Mth.floor(sz);
            if (!level.isLoaded(mpos.set(cx, baseY, cz))) {
                continue;
            }
            sliceSamples++;

            // Probe ceiling directly overhead (dy = +3 .. +10 blocks above bogey base)
            roofTotal++;
            for (int dy = 3; dy <= 10; dy++) {
                mpos.set(cx, baseY + dy, cz);
                if (isOpaqueTunnelWall(level, mpos)) {
                    roofHits++;
                    roofHeightSum += dy;
                    break;
                }
            }

            // Probe left & right side walls at mid-car height (dy = +2) up to +/-6 blocks laterally
            double leftClear = 6.0;
            for (int d = 2; d <= 6; d++) {
                mpos.set(Mth.floor(sx - rx * d), baseY + 2, Mth.floor(sz - rz * d));
                if (isOpaqueTunnelWall(level, mpos)) {
                    leftClear = d - 0.5;
                    wallHits++;
                    break;
                }
            }
            double rightClear = 6.0;
            for (int d = 2; d <= 6; d++) {
                mpos.set(Mth.floor(sx + rx * d), baseY + 2, Mth.floor(sz + rz * d));
                if (isOpaqueTunnelWall(level, mpos)) {
                    rightClear = d - 0.5;
                    wallHits++;
                    break;
                }
            }
            leftClearSum += leftClear;
            rightClearSum += rightClear;
        }

        if (sliceSamples == 0 || roofTotal == 0) {
            return TunnelSample.OPEN_AIR;
        }

        double roofFrac = (double) roofHits / roofTotal;
        double wallFrac = (double) wallHits / (sliceSamples * 2.0);
        // Enclosed tunnel requires overhead roof + at least partial side confinement (avoids thin bridges/posts)
        boolean inTunnel = roofFrac >= 0.65 && wallFrac >= 0.50;
        if (!inTunnel) {
            return TunnelSample.OPEN_AIR;
        }

        double clearWidth = Math.max(3.5, (leftClearSum + rightClearSum) / sliceSamples);
        double clearHeight = roofHits > 0 ? Math.max(4.0, roofHeightSum / roofHits) : 6.0;
        double clearArea = clearWidth * clearHeight;
        double blockage = Mth.clamp(trainCrossSectionM2 / Math.max(trainCrossSectionM2 + 2.0, clearArea), 0.15, 0.72);
        return new TunnelSample(true, clearArea, blockage);
    }

    /**
     * Inspects the portal approach zone ({@code -18 .. +8 b} around tunnel entry) for Shinkansen micro-pressure
     * wave mitigation features: flared/expanded cross-section, periodic roof/side relief slits, or acoustic
     * buffer materials (wool, copper grates, iron bars, slabs, hay/sponge).
     */
    private static HoodSample scanPortalHood(
            ServerLevel level,
            Vector3d entryPos,
            Vector3d fwd,
            double interiorClearAreaM2
    ) {
        double rx = -fwd.z;
        double rz = fwd.x;
        double rLen = Math.hypot(rx, rz);
        if (rLen < 1.0e-5) {
            rx = 0.0;
            rz = 1.0;
        } else {
            rx /= rLen;
            rz /= rLen;
        }

        int baseY = Mth.floor(entryPos.y);
        int roofTransitions = 0;
        boolean prevRoofSolid = false;
        boolean hasPrevRoof = false;
        int acousticBlocks = 0;
        int flaredSlices = 0;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int s = -18; s <= 12; s += 2) {
            double sx = entryPos.x + fwd.x * s;
            double sz = entryPos.z + fwd.z * s;
            int cx = Mth.floor(sx);
            int cz = Mth.floor(sz);
            if (!level.isLoaded(mpos.set(cx, baseY, cz))) {
                continue;
            }

            boolean roofFound = false;
            int roofDy = 10;
            for (int dy = 3; dy <= 11; dy++) {
                mpos.set(cx, baseY + dy, cz);
                BlockState bs = level.getBlockState(mpos);
                if (isAcousticBufferBlock(bs)) {
                    acousticBlocks++;
                }
                if (bs.isSolidRender(level, mpos)) {
                    roofFound = true;
                    roofDy = dy;
                    break;
                }
            }
            if (hasPrevRoof && roofFound != prevRoofSolid) {
                roofTransitions++;
            }
            prevRoofSolid = roofFound;
            hasPrevRoof = true;

            // Check side wall flare and acoustic wall linings
            double leftC = 7.0;
            double rightC = 7.0;
            for (int d = 2; d <= 7; d++) {
                mpos.set(Mth.floor(sx - rx * d), baseY + 2, Mth.floor(sz - rz * d));
                BlockState bsL = level.getBlockState(mpos);
                if (isAcousticBufferBlock(bsL)) {
                    acousticBlocks++;
                }
                if (bsL.isSolidRender(level, mpos)) {
                    leftC = d - 0.5;
                    break;
                }
            }
            for (int d = 2; d <= 7; d++) {
                mpos.set(Mth.floor(sx + rx * d), baseY + 2, Mth.floor(sz + rz * d));
                BlockState bsR = level.getBlockState(mpos);
                if (isAcousticBufferBlock(bsR)) {
                    acousticBlocks++;
                }
                if (bsR.isSolidRender(level, mpos)) {
                    rightC = d - 0.5;
                    break;
                }
            }
            if (roofFound) {
                double localArea = (leftC + rightC) * roofDy;
                if (localArea >= interiorClearAreaM2 * 1.25) {
                    flaredSlices++;
                }
            }
        }

        double maxMit = Phase2Config.aeroHoodMitigationMax();
        double mit = 0.0;
        if (roofTransitions >= 3) {
            // Slatted relief openings along portal hood roof (classic Shinkansen buffer hood)
            mit += 0.30;
        }
        if (flaredSlices >= 2) {
            // Expanded / flared portal cross-section
            mit += 0.22;
        }
        if (acousticBlocks >= 4) {
            // Acoustic / porous buffer material lining
            mit += 0.18;
        }
        mit = Mth.clamp(mit, 0.0, maxMit);
        return new HoodSample(mit >= 0.18, mit);
    }

    private static boolean isOpaqueTunnelWall(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && state.isSolidRender(level, pos);
    }

    private static boolean isAcousticBufferBlock(BlockState state) {
        if (state.isAir()) {
            return false;
        }
        return state.is(BlockTags.WOOL)
                || state.is(Blocks.SPONGE)
                || state.is(Blocks.WET_SPONGE)
                || state.is(Blocks.HAY_BLOCK)
                || state.is(Blocks.COPPER_GRATE)
                || state.is(Blocks.EXPOSED_COPPER_GRATE)
                || state.is(Blocks.WEATHERED_COPPER_GRATE)
                || state.is(Blocks.OXIDIZED_COPPER_GRATE)
                || state.is(Blocks.WAXED_COPPER_GRATE)
                || state.getBlock() instanceof IronBarsBlock
                || state.getBlock() instanceof SlabBlock;
    }

    public void removeTrain(UUID consistId) {
        states.remove(consistId);
    }

    public void clearAll() {
        states.clear();
    }
}
