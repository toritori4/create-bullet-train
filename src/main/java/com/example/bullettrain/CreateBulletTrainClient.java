package com.example.bullettrain;

import com.example.bullettrain.client.CatenaryStringerPreviewRenderer;
import com.example.bullettrain.client.ClientTrackInteractionHandler;
import com.example.bullettrain.client.gui.CatenaryStringerConfigScreen;
import com.example.bullettrain.client.sound.ClientVvvfSoundManager;
import com.example.bullettrain.client.sound.VvvfSoundProfile;
import com.example.bullettrain.client.visual.BogeyPantographRenderer;
import com.example.bullettrain.client.visual.BogeyPantographVisual;
import com.example.bullettrain.client.visual.HighSpeedTrackRenderer;
import com.example.bullettrain.client.visual.HighSpeedTrackVisual;
import com.example.bullettrain.client.visual.ModPartialModels;
import com.example.bullettrain.client.visual.TransponderRenderer;
import com.example.bullettrain.item.CatenaryStringerUiHook;
import com.example.bullettrain.registry.ModBlockEntities;
import com.example.bullettrain.track.ClientTrackUiHook;
import com.simibubi.create.content.trains.bogey.BogeyBlockEntityRenderer;
import dev.engine_room.flywheel.lib.visualization.SimpleBlockEntityVisualizer;
import net.createmod.catnip.gui.ScreenOpener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only entry point for Create : Bullet Train (never loaded on Dedicated Server).
 *
 * <p>Registers Flywheel 1.0.6 visualizers ({@link HighSpeedTrackVisual}, {@link BogeyPantographVisual}),
 * fallback {@code BlockEntityRenderer}s, Create's {@link BogeyBlockEntityRenderer} for custom bogey tiers,
 * and {@link ClientTrackInteractionHandler} for curved-track wrench GUI editing.
 */
@Mod(value = CreateBulletTrain.MODID, dist = Dist.CLIENT)
public class CreateBulletTrainClient {

    public CreateBulletTrainClient(IEventBus modEventBus, ModContainer container) {
        ModPartialModels.init();
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modEventBus.addListener(this::onClientSetup);
        modEventBus.addListener(this::onRegisterRenderers);
        modEventBus.addListener(this::onRegisterReloadListeners);
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            SimpleBlockEntityVisualizer.builder(ModBlockEntities.HIGH_SPEED_TRACK.get())
                    .factory(HighSpeedTrackVisual::new)
                    .skipVanillaRender(be -> true)
                    .apply();

            SimpleBlockEntityVisualizer.builder(ModBlockEntities.BOGEY_PANTOGRAPH.get())
                    .factory(BogeyPantographVisual::new)
                    .skipVanillaRender(be -> true)
                    .apply();

            SimpleBlockEntityVisualizer.builder(ModBlockEntities.PANTOGRAPH.get())
                    .factory(BogeyPantographVisual::new)
                    .skipVanillaRender(be -> true)
                    .apply();

            ClientTrackUiHook.registerOpener(ClientTrackInteractionHandler::openCantConfig);
            CatenaryStringerUiHook.registerOpener(stack -> ScreenOpener.open(new CatenaryStringerConfigScreen(stack)));
            ClientTrackInteractionHandler.register();
            CatenaryStringerPreviewRenderer.register();
            ClientVvvfSoundManager.register();
            CreateBulletTrain.LOGGER.info("[Phase3B] Registered Flywheel visuals, CantConfigScreen, CatenaryStringerPreviewRenderer, and 4-layer VVVF client sound manager");
        });
    }

    private void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new VvvfSoundProfile.ReloadListener());
    }

    private void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlockEntities.HIGH_SPEED_TRACK.get(), HighSpeedTrackRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.BULLET_TRAIN_BOGEY.get(), BogeyBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.BOGEY_PANTOGRAPH.get(), BogeyPantographRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.PANTOGRAPH.get(), BogeyPantographRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.TRANSPONDER.get(), TransponderRenderer::new);
    }
}
