package com.example.bullettrain.registry;

import com.example.bullettrain.CreateBulletTrain;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers client-side VVVF 4-layer loop {@link SoundEvent}s (Phase 2 Stage 2B §4.1(3)).
 */
public final class ModSounds {
    public static final DeferredRegister<SoundEvent> SOUND_EVENTS =
            DeferredRegister.create(Registries.SOUND_EVENT, CreateBulletTrain.MODID);

    public static final DeferredHolder<SoundEvent, SoundEvent> VVVF_ASYNC = register("vvvf.async");
    public static final DeferredHolder<SoundEvent, SoundEvent> VVVF_SYNC = register("vvvf.sync");
    public static final DeferredHolder<SoundEvent, SoundEvent> VVVF_ONEPULSE = register("vvvf.onepulse");
    public static final DeferredHolder<SoundEvent, SoundEvent> GEAR_LOW = register("vvvf.gear_low");
    public static final DeferredHolder<SoundEvent, SoundEvent> GEAR_HIGH = register("vvvf.gear_high");
    public static final DeferredHolder<SoundEvent, SoundEvent> BLOWER_AERO = register("vvvf.blower_aero");
    public static final DeferredHolder<SoundEvent, SoundEvent> BLOWER = register("vvvf.blower");
    public static final DeferredHolder<SoundEvent, SoundEvent> AERO_WIND = register("vvvf.aero_wind");
    public static final DeferredHolder<SoundEvent, SoundEvent> TUNNEL_RUMBLE = register("vvvf.tunnel_rumble");

    private ModSounds() {
    }

    private static DeferredHolder<SoundEvent, SoundEvent> register(String name) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, name);
        return SOUND_EVENTS.register(name, () -> SoundEvent.createVariableRangeEvent(id));
    }

    public static void register(IEventBus modEventBus) {
        SOUND_EVENTS.register(modEventBus);
    }
}
