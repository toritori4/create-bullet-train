package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.item.CatenaryStringerItem;
import com.example.bullettrain.track.TransponderEdgePoint;
import com.simibubi.create.content.trains.track.TrackBlockItem;
import com.simibubi.create.content.trains.track.TrackTargetingBlockItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Deferred item registrations for Phase 1 Stage 1B ({@link TrackBlockItem} for {@code HighSpeedTrackBlock}
 * so Create's curve placement works natively).
 */
public final class ModItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(CreateBulletTrain.MODID);

    public static final DeferredItem<TrackBlockItem> HIGH_SPEED_TRACK = ITEMS.register(
            "high_speed_track",
            () -> new TrackBlockItem(ModBlocks.HIGH_SPEED_TRACK.get(), new Item.Properties())
    );

    public static final DeferredItem<BlockItem> HIGH_SPEED_BOGEY = ITEMS.registerSimpleBlockItem(
            "high_speed_bogey",
            ModBlocks.HIGH_SPEED_BOGEY
    );

    public static final DeferredItem<BlockItem> PASSIVE_TILTING_BOGEY = ITEMS.registerSimpleBlockItem(
            "passive_tilting_bogey",
            ModBlocks.PASSIVE_TILTING_BOGEY
    );

    public static final DeferredItem<BlockItem> ACTIVE_TILTING_BOGEY = ITEMS.registerSimpleBlockItem(
            "active_tilting_bogey",
            ModBlocks.ACTIVE_TILTING_BOGEY
    );

    public static final DeferredItem<BlockItem> BOGEY_PANTOGRAPH = ITEMS.registerSimpleBlockItem(
            "bogey_pantograph",
            ModBlocks.BOGEY_PANTOGRAPH
    );

    public static final DeferredItem<BlockItem> PANTOGRAPH = ITEMS.registerSimpleBlockItem(
            "pantograph",
            ModBlocks.PANTOGRAPH
    );

    public static final DeferredItem<BlockItem> TRACTION_MOTOR = ITEMS.registerSimpleBlockItem(
            "traction_motor",
            ModBlocks.TRACTION_MOTOR
    );

    public static final DeferredItem<BlockItem> TRAIN_COMPUTER = ITEMS.registerSimpleBlockItem(
            "train_computer",
            ModBlocks.TRAIN_COMPUTER
    );

    public static final DeferredItem<BlockItem> COMPACT_UPS = ITEMS.registerSimpleBlockItem(
            "compact_ups",
            ModBlocks.COMPACT_UPS
    );

    public static final DeferredItem<TrackTargetingBlockItem> TRANSPONDER = ITEMS.register(
            "transponder",
            () -> new TrackTargetingBlockItem(ModBlocks.TRANSPONDER.get(), new Item.Properties(), TransponderEdgePoint.TYPE)
    );

    public static final DeferredItem<BlockItem> REGEN_ABSORBER = ITEMS.registerSimpleBlockItem(
            "regen_absorber",
            ModBlocks.REGEN_ABSORBER
    );

    public static final DeferredItem<CatenaryStringerItem> CATENARY_STRINGER = ITEMS.register(
            "catenary_stringer",
            () -> new CatenaryStringerItem(new Item.Properties())
    );

    private ModItems() {
    }

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }
}
