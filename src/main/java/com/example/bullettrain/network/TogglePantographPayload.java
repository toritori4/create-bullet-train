package com.example.bullettrain.network;

import com.example.bullettrain.CreateBulletTrain;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client -&gt; Server payload sent when a seated/aboard player presses the Pantograph Toggle keybind
 * (default {@code P}, Stage 3D-1 Spec §2.2) to switch consist command between {@code AUTO_RAISE} and
 * {@code FORCE_LOWER}.
 */
public record TogglePantographPayload() implements CustomPacketPayload {

    public static final TogglePantographPayload INSTANCE = new TogglePantographPayload();

    public static final Type<TogglePantographPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "toggle_pantograph")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, TogglePantographPayload> STREAM_CODEC =
            StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
