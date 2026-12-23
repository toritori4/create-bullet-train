package com.example.bullettrain.rollingstock;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.kinetics.base.KineticBlock;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * SU-driven onboard Train Computer (Spec v1.2 §3.3, §4.4; Phase 1 1B-T4; Phase 2 Stage 2A §3.1).
 *
 * <p>Accepts Create rotational shaft input from <b>all 6 faces</b> ({@link #hasShaftTowards} returns
 * {@code true} for every {@link Direction}), verified via {@code RotationPropagator#getRotationSpeedModifier}
 * bytecode (Phase 2 Probe Report §1.1), enabling inline {@code [ElectricMotor]─[Shaft]─[TrainComputer]}
 * installation inside compact {@code 3×3} outer-profile train bodies as well as {@code 5×5} equipment rooms.
 *
 * <p>Never mutates {@link BlockState} during motion; all operational/backup telemetry lives in
 * {@link TrainComputerBlockEntity}.
 */
public class TrainComputerBlock extends KineticBlock implements IBE<TrainComputerBlockEntity> {

    @FunctionalInterface
    public interface EbResetHandler {
        boolean handleReset(ServerPlayer player, Level level, BlockPos pos);
    }

    private static volatile EbResetHandler resetEbHandler;

    public static void setResetEbHandler(EbResetHandler handler) {
        resetEbHandler = handler;
    }

    public TrainComputerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        EbResetHandler handler = resetEbHandler;
        if (handler != null && player instanceof ServerPlayer sp && !sp.isSpectator()) {
            if (handler.handleReset(sp, level, pos)) {
                return InteractionResult.CONSUME;
            }
        }
        return InteractionResult.PASS;
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        return true;
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return Direction.Axis.Y;
    }

    @Override
    public SpeedLevel getMinimumRequiredSpeedLevel() {
        return SpeedLevel.SLOW;
    }

    @Override
    public Class<TrainComputerBlockEntity> getBlockEntityClass() {
        return TrainComputerBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends TrainComputerBlockEntity> getBlockEntityType() {
        return ModBlockEntities.TRAIN_COMPUTER.get();
    }
}
