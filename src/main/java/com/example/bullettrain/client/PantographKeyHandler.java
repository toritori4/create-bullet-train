package com.example.bullettrain.client;

import com.example.bullettrain.network.ModNetworking;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/**
 * Client-side keybind handler for consist-wide pantograph raising/lowering (default {@code P}).
 *
 * <p>Sends {@code TogglePantographPayload} (C2S) to the server when pressed while no GUI screen is open;
 * the server verifies whether the player is seated/aboard a train and toggles {@code AUTO_RAISE <-> FORCE_LOWER}.
 */
public final class PantographKeyHandler {

    public static final KeyMapping TOGGLE_PANTOGRAPH = new KeyMapping(
            "key.bullet_train.toggle_pantograph",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_P,
            "key.categories.bullet_train"
    );

    private static boolean registered;

    private PantographKeyHandler() {
    }

    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(TOGGLE_PANTOGRAPH);
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        NeoForge.EVENT_BUS.addListener(PantographKeyHandler::onClientTickPost);
    }

    private static void onClientTickPost(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return;
        }
        while (TOGGLE_PANTOGRAPH.consumeClick()) {
            ModNetworking.sendTogglePantographToServer();
        }
    }
}
