package com.example.bullettrain.rollingstock;

import com.example.bullettrain.control.TrainConsistSnapshot;
import com.lycoris.loconautics.content.bearingaxle.BogeyFacing;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared adjacency rules between {@code bullet_train:traction_motor} and supported train bogeys
 * (Stage 3D-2 Pre-Polish Spec §1.1, Option A: strict Loconautics {@code BearingAxleValidity} parity).
 *
 * <p>A {@code traction_motor} is valid iff it sits at the same {@code Y}, distance {@code 1} block,
 * directly adjacent along the bogey's longitudinal axis ({@code dir.getAxis() == bogeyAxis}).
 * Strictly read-only during motion (zero {@link BlockState} writes).
 */
public final class TractionMotorAdjacency {
    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };

    private TractionMotorAdjacency() {
    }

    public static boolean isSupportedBogey(@Nullable BlockState state) {
        if (state == null) {
            return false;
        }
        return state.getBlock() instanceof BulletTrainBogeyBlock
                || state.getBlock() instanceof AbstractBogeyBlock<?>
                || BogeyFacing.axisOf(state) != null;
    }

    @Nullable
    public static Direction.Axis bogeyAxis(@Nullable BlockState state) {
        if (state == null) {
            return null;
        }
        Direction.Axis axis = BogeyFacing.axisOf(state);
        if (axis != null) {
            return axis;
        }
        if (state.hasProperty(AbstractBogeyBlock.AXIS)) {
            return state.getValue(AbstractBogeyBlock.AXIS);
        }
        return null;
    }

    /**
     * Returns the {@link BlockPos} of the bogey longitudinally adjacent to {@code motorPos},
     * or {@code null} if {@code motorPos} is not directly adjacent along a bogey's longitudinal axis.
     */
    @Nullable
    public static BlockPos findAdjacentBogey(@Nullable BlockGetter level, @Nullable BlockPos motorPos) {
        if (level == null || motorPos == null) {
            return null;
        }
        for (Direction dir : HORIZONTAL) {
            BlockPos neighborPos = motorPos.relative(dir);
            BlockState neighborState = level.getBlockState(neighborPos);
            if (!isSupportedBogey(neighborState)) {
                continue;
            }
            Direction.Axis axis = bogeyAxis(neighborState);
            if (axis != null && axis == dir.getAxis()) {
                return neighborPos;
            }
        }
        return null;
    }

    public static boolean isAdjacentMotorValid(@Nullable BlockGetter level, @Nullable BlockPos motorPos) {
        return findAdjacentBogey(level, motorPos) != null;
    }

    /**
     * Returns {@code true} iff the bogey at {@code bogeyPos} has at least one {@code traction_motor}
     * directly adjacent along its longitudinal axis (O(1): strictly 2 neighbor checks).
     */
    public static boolean isBogeyMotorized(
            @Nullable BlockGetter level,
            @Nullable BlockPos bogeyPos,
            @Nullable BlockState bogeyState
    ) {
        if (level == null || bogeyPos == null || !isSupportedBogey(bogeyState)) {
            return false;
        }
        Direction.Axis axis = bogeyAxis(bogeyState);
        if (axis == null) {
            return false;
        }
        Direction d1 = (axis == Direction.Axis.X) ? Direction.EAST : Direction.SOUTH;
        Direction d2 = d1.getOpposite();
        return isTractionMotorAt(level, bogeyPos.relative(d1))
                || isTractionMotorAt(level, bogeyPos.relative(d2));
    }

    public static boolean isTractionMotorAt(@Nullable BlockGetter level, @Nullable BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof TractionMotorBlock) {
            return true;
        }
        return level.getBlockEntity(pos) instanceof TractionMotorBlockEntity;
    }

    /**
     * Called strictly during static placement/removal of {@link TractionMotorBlock} or {@link BulletTrainBogeyBlock}
     * (never during motion) to refresh client bogey baked-model data and invalidate server equipment caches.
     */
    public static void notifyStaticTopologyChanged(@Nullable Level level, @Nullable BlockPos changedPos) {
        if (level == null || changedPos == null) {
            return;
        }
        if (level.isClientSide) {
            refreshClientBogeyAt(level, changedPos);
            for (Direction dir : HORIZONTAL) {
                refreshClientBogeyAt(level, changedPos.relative(dir));
            }
            return;
        }
        SubLevel containing = Sable.HELPER.getContaining(level, changedPos);
        if (containing instanceof ServerSubLevel serverSub) {
            TrainConsistSnapshot.invalidateCarEquipmentCache(serverSub.getUniqueId());
        }
    }

    private static void refreshClientBogeyAt(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!isSupportedBogey(state)) {
            return;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be != null) {
            be.requestModelDataUpdate();
        }
        // Matches Loconautics BearingAxleBlockEntity#refreshBogeyModel (rebuilds chunk mesh on both Overworld & ClientSubLevel)
        level.setBlocksDirty(pos, state, state);
        level.sendBlockUpdated(pos, state, state, 8);
    }
}
