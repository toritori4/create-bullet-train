package com.example.bullettrain.item;

import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.world.item.ItemStack;

/**
 * Server-safe client UI bridge allowing {@link CatenaryStringerItem} to open the client-only
 * {@code CatenaryStringerConfigScreen} without referencing client classes from common code.
 */
public final class CatenaryStringerUiHook {
    @Nullable
    private static volatile Consumer<ItemStack> opener;

    private CatenaryStringerUiHook() {
    }

    public static void registerOpener(Consumer<ItemStack> clientOpener) {
        opener = clientOpener;
    }

    public static void openConfigScreen(ItemStack stack) {
        Consumer<ItemStack> fn = opener;
        if (fn != null) {
            fn.accept(stack);
        }
    }
}
