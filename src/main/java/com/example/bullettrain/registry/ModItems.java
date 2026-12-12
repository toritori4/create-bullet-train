package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.simibubi.create.content.trains.track.TrackBlockItem;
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

    private ModItems() {
    }

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }
}
