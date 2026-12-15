package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
import com.example.bullettrain.rollingstock.BulletTrainBogeyBlockEntity;
import com.example.bullettrain.rollingstock.CompactUpsBlockEntity;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import com.example.bullettrain.rollingstock.TractionMotorBlockEntity;
import com.example.bullettrain.rollingstock.TrainComputerBlockEntity;
import com.example.bullettrain.track.HighSpeedTrackBlockEntity;
import com.example.bullettrain.track.TransponderBlockEntity;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Deferred BlockEntityType registrations for Phase 1 Stage 1B.
 */
public final class ModBlockEntities {
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, CreateBulletTrain.MODID);

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<HighSpeedTrackBlockEntity>> HIGH_SPEED_TRACK =
            BLOCK_ENTITIES.register(
                    "high_speed_track",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new HighSpeedTrackBlockEntity(ModBlockEntities.HIGH_SPEED_TRACK.get(), pos, state),
                            ModBlocks.HIGH_SPEED_TRACK.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<BulletTrainBogeyBlockEntity>> BULLET_TRAIN_BOGEY =
            BLOCK_ENTITIES.register(
                    "bullet_train_bogey",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new BulletTrainBogeyBlockEntity(ModBlockEntities.BULLET_TRAIN_BOGEY.get(), pos, state),
                            ModBlocks.HIGH_SPEED_BOGEY.get(),
                            ModBlocks.PASSIVE_TILTING_BOGEY.get(),
                            ModBlocks.ACTIVE_TILTING_BOGEY.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<BogeyPantographBlockEntity>> BOGEY_PANTOGRAPH =
            BLOCK_ENTITIES.register(
                    "bogey_pantograph",
                    () -> BlockEntityType.Builder.of(
                            BogeyPantographBlockEntity::new,
                            ModBlocks.BOGEY_PANTOGRAPH.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<PantographBlockEntity>> PANTOGRAPH =
            BLOCK_ENTITIES.register(
                    "pantograph",
                    () -> BlockEntityType.Builder.of(
                            PantographBlockEntity::new,
                            ModBlocks.PANTOGRAPH.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<TractionMotorBlockEntity>> TRACTION_MOTOR =
            BLOCK_ENTITIES.register(
                    "traction_motor",
                    () -> BlockEntityType.Builder.of(
                            TractionMotorBlockEntity::new,
                            ModBlocks.TRACTION_MOTOR.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<TrainComputerBlockEntity>> TRAIN_COMPUTER =
            BLOCK_ENTITIES.register(
                    "train_computer",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new TrainComputerBlockEntity(ModBlockEntities.TRAIN_COMPUTER.get(), pos, state),
                            ModBlocks.TRAIN_COMPUTER.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<CompactUpsBlockEntity>> COMPACT_UPS =
            BLOCK_ENTITIES.register(
                    "compact_ups",
                    () -> BlockEntityType.Builder.of(
                            CompactUpsBlockEntity::new,
                            ModBlocks.COMPACT_UPS.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final Supplier<BlockEntityType<TransponderBlockEntity>> TRANSPONDER =
            BLOCK_ENTITIES.register(
                    "transponder",
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new TransponderBlockEntity(ModBlockEntities.TRANSPONDER.get(), pos, state),
                            ModBlocks.TRANSPONDER.get()
                    ).build(null)
            );

    private ModBlockEntities() {
    }

    public static void register(IEventBus modEventBus) {
        BLOCK_ENTITIES.register(modEventBus);
    }
}
