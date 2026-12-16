package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Creative mode tab exposing all Phase 1 Stage 1B blocks and items.
 */
public final class ModCreativeTabs {
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, CreateBulletTrain.MODID);

    public static final Supplier<CreativeModeTab> MAIN_TAB = TABS.register(
            "main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.bullet_train.main"))
                    .icon(() -> new ItemStack(ModItems.HIGH_SPEED_TRACK.get()))
                    .displayItems((params, output) -> {
                        output.accept(ModItems.HIGH_SPEED_TRACK.get());
                        output.accept(ModItems.HIGH_SPEED_BOGEY.get());
                        output.accept(ModItems.PASSIVE_TILTING_BOGEY.get());
                        output.accept(ModItems.ACTIVE_TILTING_BOGEY.get());
                        output.accept(ModItems.PANTOGRAPH.get());
                        output.accept(ModItems.TRACTION_MOTOR.get());
                        output.accept(ModItems.BOGEY_PANTOGRAPH.get());
                        output.accept(ModItems.TRAIN_COMPUTER.get());
                        output.accept(ModItems.COMPACT_UPS.get());
                        output.accept(ModItems.TRANSPONDER.get());
                        output.accept(ModItems.REGEN_ABSORBER.get());
                        output.accept(ModItems.CATENARY_STRINGER.get());
                    })
                    .build()
    );

    private ModCreativeTabs() {
    }

    public static void register(IEventBus modEventBus) {
        TABS.register(modEventBus);
    }
}
