package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.bridge.cee.RegenAbsorberDevice;
import com.george_vi.electroenergetics.CEERegistries;
import com.george_vi.electroenergetics.devices.device.SimulatedDeviceType;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers custom CEE 1.1.4 {@link SimulatedDeviceType} entries under {@code CEERegistries.SIMULATED_DEVICE_TYPE}.
 */
public final class ModCeeDevices {
    public static final DeferredRegister<SimulatedDeviceType<?>> CEE_DEVICES =
            DeferredRegister.create(CEERegistries.SIMULATED_DEVICE_TYPE, CreateBulletTrain.MODID);

    public static final DeferredHolder<SimulatedDeviceType<?>, SimulatedDeviceType<RegenAbsorberDevice>> REGEN_ABSORBER =
            CEE_DEVICES.register(
                    "regen_absorber",
                    () -> new SimulatedDeviceType<>(
                            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "regen_absorber"),
                            (type, level, pos, sd) -> new RegenAbsorberDevice(level, pos, sd, type)
                    )
            );

    private ModCeeDevices() {
    }

    public static void register(IEventBus modEventBus) {
        CEE_DEVICES.register(modEventBus);
    }
}
