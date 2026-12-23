package com.example.bullettrain.control;

import com.example.bullettrain.bridge.loconautics.TrainPhysicsBridge;
import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase2Config;
import com.lycoris.loconautics.common.sable.SubLevelBlocks;
import com.lycoris.loconautics.content.analogcontroller.AnalogControllerBlock;
import com.lycoris.loconautics.content.analogcontroller.AnalogControllerBlockEntity;
import com.lycoris.loconautics.trainphysics.drive.SableTrainDriver;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import org.joml.Vector3d;

/**
 * Manual {@link AnalogControllerBlockEntity} bridge for {@code ELECTRIFIED_EMU} consists
 * (Stage 3D-2 Pre-Polish Spec §4, Option A — ZERO Mixins).
 *
 * <p>Resolves the Loconautics {@code S}-key forward-acceleration bug caused by
 * {@code AnalogControllerBlockEntity#updateNetwork} emitting {@code Math.abs(currentPower)} on Speed
 * frequency and {@code ManualDrive#seedTarget} issuing non-zero reverse targets without CEE arbitration:
 * <ul>
 *   <li>{@code W} ({@code isForwardHeld()}): Forward CEE traction along controller-facing direction
 *       (if moving backward, applies blended service brake to {@code 0} first).</li>
 *   <li>{@code S} ({@code isReverseHeld()}): While moving forward ({@code vAlongCtrlFwd > 0.15 b/s}),
 *       strictly applies 3-stage blended service braking to {@code 0} and latches stop-hold while held
 *       (NEVER accelerates forward and NEVER auto-reverses while held continuously). Only after
 *       releasing {@code S} at standstill and pressing {@code S} again is gentle reverse traction
 *       (up to {@code 15.0 b/s}) permitted.</li>
 *   <li>{@code Space} ({@code isSpaceHeld()}): Strong blended service braking to full stop + hold.</li>
 *   <li>{@code Shift} ({@code isLocked()}): Cruise speed hold within {@code [1] Engine Protection > [2] ATC}.</li>
 * </ul>
 */
public final class EmuManualDriveController {
    public static final double MANUAL_S_BRAKE_DECEL_BPS2 = 3.5;
    public static final double MANUAL_SPACE_BRAKE_DECEL_BPS2 = 5.2;
    public static final double MAX_REVERSE_SPEED_BPS = 15.0;

    private static double standstillThresholdBps() {
        return Phase0aConfig.stopSpeedThresholdBps();
    }

    public enum Intent {
        INACTIVE,
        COAST,
        TRACTION_FORWARD,
        TRACTION_REVERSE,
        CRUISE_HOLD,
        BRAKE_S,
        BRAKE_SPACE,
        HOLD_STOP
    }

    public record ManualDriveCommand(
            boolean active,
            Intent intent,
            double targetSpeedBps,
            double serviceBrakeBps2,
            double desiredDirectionAlongRailSign,
            boolean reverseRequested
    ) {
        public static final ManualDriveCommand INACTIVE = new ManualDriveCommand(
                false, Intent.INACTIVE, 0.0, 0.0, 0.0, false
        );

        public boolean requestsTraction() {
            return active && (intent == Intent.TRACTION_FORWARD
                    || intent == Intent.TRACTION_REVERSE
                    || intent == Intent.CRUISE_HOLD) && targetSpeedBps > 0.05;
        }

        public boolean requestsBrake() {
            return active && serviceBrakeBps2 > 0.0;
        }
    }

    public record SyntheticInput(
            boolean forwardHeld,
            boolean reverseHeld,
            boolean spaceHeld,
            boolean locked,
            int maxPower,
            @Nullable Vector3d worldForwardOverride
    ) {
    }

    private static final class ConsistManualState {
        boolean sBrakeLatchedToZero;
        boolean wBrakeLatchedToZero;
        boolean wasLocked;
        boolean cruiseCancelRequiresRelock;
        double lockedCruiseBps;
    }

    private final Map<UUID, ConsistManualState> states = new ConcurrentHashMap<>();
    private final Map<UUID, SyntheticInput> syntheticOverrides = new ConcurrentHashMap<>();

    public void setSyntheticInput(UUID consistId, @Nullable SyntheticInput input) {
        if (input == null) {
            syntheticOverrides.remove(consistId);
        } else {
            syntheticOverrides.put(consistId, input);
        }
    }

    @Nullable
    public SyntheticInput getSyntheticInput(UUID consistId) {
        return syntheticOverrides.get(consistId);
    }

    public void removeConsist(UUID consistId) {
        states.remove(consistId);
        syntheticOverrides.remove(consistId);
    }

    public void clearAll() {
        states.clear();
        syntheticOverrides.clear();
    }

    /**
     * Computes desired standstill direction hint for {@link TrackCursor#updateConsist} so starting
     * forward ({@code W}) or reversing from standstill ({@code S} re-pressed after stop) immediately
     * aligns {@code cursor.travelDirCopy()} before physics impulse application.
     */
    public double computeStandstillDirectionHintBps(
            TrainConsistSnapshot consist,
            Vector3d consistRelVelWorld,
            double speedBps
    ) {
        if (!consist.isElectrifiedEmu()) {
            return 0.0;
        }
        ResolvedInput input = resolveActiveInput(consist);
        if (input == null) {
            return 0.0;
        }
        ConsistManualState st = states.computeIfAbsent(consist.consistId(), k -> new ConsistManualState());
        if (speedBps > standstillThresholdBps()) {
            return 0.0;
        }
        Vector3d railTan = resolveLeadRailTangent(consist);
        if (railTan == null || railTan.lengthSquared() <= 1.0e-9) {
            return 0.0;
        }
        double fwdDotRail = input.ctrlFwdWorld.x * railTan.x + input.ctrlFwdWorld.z * railTan.z;
        if (Math.abs(fwdDotRail) <= 1.0e-4) {
            return 0.0;
        }
        double railSign = fwdDotRail >= 0.0 ? 1.0 : -1.0;

        if (input.spaceHeld) {
            return 0.0;
        }
        if (input.forwardHeld && !st.wBrakeLatchedToZero) {
            return 10.0 * railSign;
        }
        if (input.reverseHeld && !st.sBrakeLatchedToZero) {
            return -10.0 * railSign;
        }
        return 0.0;
    }

    /**
     * Evaluates active {@link AnalogControllerBlockEntity} (or debug synthetic input) on an
     * {@code ELECTRIFIED_EMU} consist. Always subordinate to {@code [1] Engine Protection} and
     * {@code [2] Digital ATC}.
     */
    public ManualDriveCommand evaluate(
            TrainConsistSnapshot consist,
            Vector3d consistRelVelWorld,
            double speedBps,
            double effectiveControlLimitBps,
            boolean atoActive,
            boolean benchActive
    ) {
        if (!consist.isElectrifiedEmu() || atoActive || benchActive) {
            return ManualDriveCommand.INACTIVE;
        }

        ResolvedInput input = resolveActiveInput(consist);
        if (input == null) {
            ConsistManualState prev = states.get(consist.consistId());
            if (prev != null) {
                prev.sBrakeLatchedToZero = false;
                prev.wBrakeLatchedToZero = false;
                prev.wasLocked = false;
                prev.cruiseCancelRequiresRelock = false;
                prev.lockedCruiseBps = 0.0;
            }
            return ManualDriveCommand.INACTIVE;
        }

        ConsistManualState st = states.computeIfAbsent(consist.consistId(), k -> new ConsistManualState());

        // Signed velocity along the active controller's world forward vector
        double stopThresh = standstillThresholdBps();
        double vAlongCtrlFwd = consistRelVelWorld.x * input.ctrlFwdWorld.x
                + consistRelVelWorld.z * input.ctrlFwdWorld.z;
        boolean movingForward = vAlongCtrlFwd > stopThresh;
        boolean movingBackward = vAlongCtrlFwd < -stopThresh;
        boolean stopped = speedBps <= stopThresh;

        // Release zero-hold latches only once the player releases the corresponding key
        if (!input.reverseHeld) {
            st.sBrakeLatchedToZero = false;
        }
        if (!input.forwardHeld) {
            st.wBrakeLatchedToZero = false;
        }
        if (!input.locked) {
            st.cruiseCancelRequiresRelock = false;
        }

        double cappedLimit = Double.isFinite(effectiveControlLimitBps)
                ? Math.max(0.0, effectiveControlLimitBps)
                : Phase2Config.operationalMaxSpeedBps();
        double throttleFraction = Mth.clamp(input.maxPower / 15.0, 0.1, 1.0);
        double maxForwardTarget = cappedLimit * throttleFraction;
        double maxReverseTarget = Math.min(cappedLimit, MAX_REVERSE_SPEED_BPS * throttleFraction);

        // 1. Space key -> unconditionally apply strong blended service brake & hold stop (never accelerates)
        if (input.spaceHeld) {
            st.wasLocked = false;
            st.lockedCruiseBps = 0.0;
            if (input.locked) {
                st.cruiseCancelRequiresRelock = true;
            }
            if (movingForward) {
                st.sBrakeLatchedToZero = true;
            }
            return new ManualDriveCommand(
                    true,
                    stopped ? Intent.HOLD_STOP : Intent.BRAKE_SPACE,
                    0.0,
                    MANUAL_SPACE_BRAKE_DECEL_BPS2,
                    0.0,
                    false
            );
        }

        // 2. S key (reverse / brake) — Option A:
        //    - While moving forward: strictly brake to 0 and latch stop-hold while continuously held
        //    - Once stopped with latch active: hold still at 0 (NEVER accelerates forward or auto-reverses)
        //    - At standstill after releasing & re-pressing S (or already moving backward): gentle reverse <= 15 b/s
        if (input.reverseHeld) {
            st.wasLocked = false;
            st.lockedCruiseBps = 0.0;
            if (input.locked) {
                st.cruiseCancelRequiresRelock = true;
            }
            if (movingForward) {
                st.sBrakeLatchedToZero = true;
                return new ManualDriveCommand(
                        true,
                        Intent.BRAKE_S,
                        0.0,
                        MANUAL_S_BRAKE_DECEL_BPS2,
                        0.0,
                        false
                );
            }
            if (st.sBrakeLatchedToZero) {
                return new ManualDriveCommand(
                        true,
                        Intent.HOLD_STOP,
                        0.0,
                        MANUAL_S_BRAKE_DECEL_BPS2,
                        0.0,
                        false
                );
            }
            // Stopped (fresh S press) or already moving backward -> controlled reverse traction
            if (speedBps > maxReverseTarget + 0.25) {
                return new ManualDriveCommand(
                        true,
                        Intent.BRAKE_S,
                        maxReverseTarget,
                        MANUAL_S_BRAKE_DECEL_BPS2,
                        -1.0,
                        true
                );
            }
            return new ManualDriveCommand(
                    true,
                    Intent.TRACTION_REVERSE,
                    maxReverseTarget,
                    0.0,
                    -1.0,
                    true
            );
        }

        // 3. W key (forward throttle):
        //    - While moving backward: strictly brake to 0 and latch until released/stopped
        //    - Stopped or moving forward: CEE electric traction forward up to cappedLimit * throttleFraction
        if (input.forwardHeld) {
            if (movingBackward) {
                st.wBrakeLatchedToZero = true;
                st.wasLocked = false;
                st.lockedCruiseBps = 0.0;
                if (input.locked) {
                    st.cruiseCancelRequiresRelock = true;
                }
                return new ManualDriveCommand(
                        true,
                        Intent.BRAKE_S,
                        0.0,
                        MANUAL_S_BRAKE_DECEL_BPS2,
                        0.0,
                        false
                );
            }
            if (st.wBrakeLatchedToZero) {
                return new ManualDriveCommand(
                        true,
                        Intent.HOLD_STOP,
                        0.0,
                        MANUAL_S_BRAKE_DECEL_BPS2,
                        0.0,
                        false
                );
            }
            if (input.locked && !st.cruiseCancelRequiresRelock) {
                st.wasLocked = true;
                st.lockedCruiseBps = Math.min(maxForwardTarget, Math.max(speedBps, 1.0));
            }
            return new ManualDriveCommand(
                    true,
                    Intent.TRACTION_FORWARD,
                    maxForwardTarget,
                    0.0,
                    1.0,
                    false
            );
        }

        // 4. Shift cruise lock (no W/S/Space held; requires false->true relock after S/Space cancellation, B-24)
        if (input.locked && !st.cruiseCancelRequiresRelock) {
            if (!st.wasLocked) {
                st.wasLocked = true;
                st.lockedCruiseBps = Math.min(cappedLimit, speedBps);
            }
            double target = Math.min(cappedLimit, st.lockedCruiseBps);
            if (target > stopThresh) {
                return new ManualDriveCommand(
                        true,
                        Intent.CRUISE_HOLD,
                        target,
                        0.0,
                        movingBackward ? -1.0 : 1.0,
                        movingBackward
                );
            }
        } else {
            st.wasLocked = false;
            st.lockedCruiseBps = 0.0;
        }

        // 5. Mounted controller with all keys released -> clean coasting (HIGH bypass still prevents stray Loconautics thrust)
        return new ManualDriveCommand(true, Intent.COAST, 0.0, 0.0, 0.0, false);
    }

    private record ResolvedInput(
            boolean forwardHeld,
            boolean reverseHeld,
            boolean spaceHeld,
            boolean locked,
            int maxPower,
            Vector3d ctrlFwdWorld
    ) {
    }

    @Nullable
    private ResolvedInput resolveActiveInput(TrainConsistSnapshot consist) {
        SyntheticInput syn = syntheticOverrides.get(consist.consistId());
        if (syn != null) {
            Vector3d fwd = syn.worldForwardOverride() != null
                    ? new Vector3d(syn.worldForwardOverride())
                    : resolveLeadRailTangent(consist);
            if (fwd == null || fwd.lengthSquared() <= 1.0e-9) {
                fwd = new Vector3d(1.0, 0.0, 0.0);
            } else {
                fwd.y = 0.0;
                if (fwd.lengthSquared() > 1.0e-9) {
                    fwd.normalize();
                } else {
                    fwd.set(1.0, 0.0, 0.0);
                }
            }
            return new ResolvedInput(
                    syn.forwardHeld(),
                    syn.reverseHeld(),
                    syn.spaceHeld(),
                    syn.locked(),
                    syn.maxPower() > 0 ? syn.maxPower() : 15,
                    fwd
            );
        }

        AnalogControllerBlockEntity chosen = null;
        ServerSubLevel chosenSub = null;
        for (TrainConsistSnapshot.CarSnapshot car : consist.cars()) {
            ServerSubLevel sub = car.subLevel();
            if (sub == null || sub.isRemoved()) {
                continue;
            }
            BoundingBox3ic bb = sub.getPlot().getBoundingBox();
            for (AnalogControllerBlockEntity ctrl : SubLevelBlocks.findAll(sub, AnalogControllerBlockEntity.class)) {
                if (ctrl == null || ctrl.isRemoved() || ctrl.isScheduleControlled()) {
                    continue;
                }
                BlockPos bp = ctrl.getBlockPos();
                if (bp.getX() < bb.minX() || bp.getX() > bb.maxX()
                        || bp.getY() < bb.minY() || bp.getY() > bb.maxY()
                        || bp.getZ() < bb.minZ() || bp.getZ() > bb.maxZ()) {
                    continue;
                }
                if (!ctrl.hasUser() && !ctrl.isLocked()) {
                    continue;
                }
                if (chosen == null || (ctrl.hasUser() && !chosen.hasUser())) {
                    chosen = ctrl;
                    chosenSub = sub;
                    if (ctrl.hasUser()) {
                        break;
                    }
                }
            }
            if (chosen != null && chosen.hasUser()) {
                break;
            }
        }

        if (chosen == null || chosenSub == null) {
            return null;
        }

        Direction facing = chosen.getBlockState().hasProperty(AnalogControllerBlock.FACING)
                ? chosen.getBlockState().getValue(AnalogControllerBlock.FACING).getOpposite()
                : Direction.NORTH;
        Vector3d ctrlFwdWorld = new Vector3d(facing.getStepX(), 0.0, facing.getStepZ());
        chosenSub.logicalPose().transformNormal(ctrlFwdWorld, ctrlFwdWorld);
        ctrlFwdWorld.y = 0.0;
        if (ctrlFwdWorld.lengthSquared() <= 1.0e-9) {
            return null;
        }
        ctrlFwdWorld.normalize();

        return new ResolvedInput(
                chosen.isForwardHeld(),
                chosen.isReverseHeld(),
                chosen.isSpaceHeld(),
                chosen.isLocked(),
                Math.max(1, chosen.getMaxPower()),
                ctrlFwdWorld
        );
    }

    @Nullable
    private static Vector3d resolveLeadRailTangent(TrainConsistSnapshot consist) {
        TrainConsistSnapshot.CarSnapshot lead = consist.leadCar();
        if (TrainPhysicsBridge.hasLiveCarriage(lead.train())) {
            Vector3d tan = SableTrainDriver.railTangent(lead.train().car());
            if (tan != null && tan.lengthSquared() > 1.0e-9) {
                return new Vector3d(tan).normalize();
            }
        }
        return null;
    }
}
