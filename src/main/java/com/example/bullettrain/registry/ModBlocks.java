package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.RegenAbsorberBlock;
import com.example.bullettrain.rollingstock.BogeyPantographBlock;
import com.example.bullettrain.rollingstock.BogeyTier;
import com.example.bullettrain.rollingstock.BulletTrainBogeyBlock;
import com.example.bullettrain.rollingstock.CompactUpsBlock;
import com.example.bullettrain.rollingstock.PantographBlock;
import com.example.bullettrain.rollingstock.TractionMotorBlock;
import com.example.bullettrain.rollingstock.TrainComputerBlock;
import com.example.bullettrain.track.HighSpeedTrackBlock;
import com.example.bullettrain.track.ModTrackMaterials;
import com.example.bullettrain.track.TransponderBlock;
import com.example.bullettrain.track.TransponderEdgePoint;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Deferred block registrations for Phase 1 Stage 1B ({@code bullet_train}).
 */
public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(CreateBulletTrain.MODID);

    public static final DeferredBlock<HighSpeedTrackBlock> HIGH_SPEED_TRACK = BLOCKS.register(
            "high_speed_track",
            () -> new HighSpeedTrackBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.STONE)
                    .strength(1.5f, 6.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion()
                    .noCollission())
    );

    public static final DeferredBlock<BulletTrainBogeyBlock> HIGH_SPEED_BOGEY = BLOCKS.register(
            "high_speed_bogey",
            () -> new BulletTrainBogeyBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.PODZOL)
                    .strength(2.0f, 6.0f)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .noOcclusion(),
                    BogeyTier.HIGH_SPEED)
    );

    public static final DeferredBlock<BulletTrainBogeyBlock> PASSIVE_TILTING_BOGEY = BLOCKS.register(
            "passive_tilting_bogey",
            () -> new BulletTrainBogeyBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLUE)
                    .strength(2.0f, 6.0f)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .noOcclusion(),
                    BogeyTier.PASSIVE_TILTING)
    );

    public static final DeferredBlock<BulletTrainBogeyBlock> ACTIVE_TILTING_BOGEY = BLOCKS.register(
            "active_tilting_bogey",
            () -> new BulletTrainBogeyBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    .strength(2.0f, 6.0f)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .noOcclusion(),
                    BogeyTier.ACTIVE_TILTING)
    );

    public static final DeferredBlock<BogeyPantographBlock> BOGEY_PANTOGRAPH = BLOCKS.register(
            "bogey_pantograph",
            () -> new BogeyPantographBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(1.5f, 4.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<PantographBlock> PANTOGRAPH = BLOCKS.register(
            "pantograph",
            () -> new PantographBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(1.5f, 4.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<TractionMotorBlock> TRACTION_MOTOR = BLOCKS.register(
            "traction_motor",
            () -> new TractionMotorBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_LIGHT_GRAY)
                    .strength(2.5f, 6.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<TrainComputerBlock> TRAIN_COMPUTER = BLOCKS.register(
            "train_computer",
            () -> new TrainComputerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_GRAY)
                    .strength(2.0f, 6.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<CompactUpsBlock> COMPACT_UPS = BLOCKS.register(
            "compact_ups",
            () -> new CompactUpsBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_GREEN)
                    .strength(1.5f, 5.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<TransponderBlock> TRANSPONDER = BLOCKS.register(
            "transponder",
            () -> new TransponderBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_YELLOW)
                    .strength(1.5f, 5.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<RegenAbsorberBlock> REGEN_ABSORBER = BLOCKS.register(
            "regen_absorber",
            () -> new RegenAbsorberBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_ORANGE)
                    .strength(2.5f, 8.0f)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    private ModBlocks() {
    }

    public static void register(IEventBus modEventBus) {
        ModTrackMaterials.init();
        TransponderEdgePoint.init();
        BLOCKS.register(modEventBus);
    }
}
