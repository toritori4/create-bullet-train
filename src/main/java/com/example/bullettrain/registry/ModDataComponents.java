package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.item.CatenaryStringerState;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * NeoForge 1.21.1 {@link DataComponentType} registrations for Phase 3 Stage 3B.
 */
public final class ModDataComponents {
    public static final DeferredRegister.DataComponents DATA_COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, CreateBulletTrain.MODID);

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<CatenaryStringerState>> CATENARY_STRINGER_STATE =
            DATA_COMPONENTS.registerComponentType(
                    "catenary_stringer_state",
                    builder -> builder
                            .persistent(CatenaryStringerState.CODEC)
                            .networkSynchronized(CatenaryStringerState.STREAM_CODEC)
            );

    private ModDataComponents() {
    }

    public static void register(IEventBus modEventBus) {
        DATA_COMPONENTS.register(modEventBus);
    }
}
