package com.example.bullettrain;

import com.example.bullettrain.client.CatenaryStringerPreviewRenderer;
import com.example.bullettrain.client.ClientTrackInteractionHandler;
import com.example.bullettrain.client.PantographKeyHandler;
import com.example.bullettrain.client.SeatedCameraRollHandler;
import com.example.bullettrain.client.gui.CatenaryStringerConfigScreen;
import com.example.bullettrain.client.ponder.BulletTrainPonderPlugin;
import com.example.bullettrain.client.sound.ClientVvvfSoundManager;
import com.example.bullettrain.client.sound.VvvfSoundProfile;
import com.example.bullettrain.client.visual.BogeyPantographRenderer;
import com.example.bullettrain.client.visual.BogeyPantographVisual;
import com.example.bullettrain.client.visual.BulletTrainBogeyRenderer;
import com.example.bullettrain.client.visual.BulletTrainBogeyVisual;
import com.example.bullettrain.client.visual.BulletTrainDrivenBogeyModel;
import com.example.bullettrain.client.visual.HighSpeedTrackRenderer;
import com.example.bullettrain.client.visual.HighSpeedTrackVisual;
import com.example.bullettrain.client.visual.ModPartialModels;
import com.example.bullettrain.client.visual.TransponderRenderer;
import com.example.bullettrain.config.BulletTrainClientConfig;
import com.example.bullettrain.item.CatenaryStringerUiHook;
import com.example.bullettrain.registry.ModBlockEntities;
import com.example.bullettrain.registry.ModItems;
import com.example.bullettrain.track.ClientTrackUiHook;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.foundation.item.ItemDescription;
import com.simibubi.create.foundation.item.KineticStats;
import com.simibubi.create.foundation.item.TooltipModifier;
import dev.engine_room.flywheel.lib.visualization.SimpleBlockEntityVisualizer;
import java.util.Map;
import net.createmod.catnip.gui.ScreenOpener;
import net.createmod.catnip.lang.FontHelper;
import net.createmod.ponder.foundation.PonderIndex;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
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
        container.registerConfig(ModConfig.Type.CLIENT, BulletTrainClientConfig.SPEC, "bullet_train-client.toml");
        ModPartialModels.init();
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modEventBus.addListener(this::onClientSetup);
        modEventBus.addListener(this::onRegisterRenderers);
        modEventBus.addListener(this::onRegisterReloadListeners);
        modEventBus.addListener(EventPriority.LOWEST, this::onModifyBakingResult);
        modEventBus.addListener(PantographKeyHandler::onRegisterKeyMappings);
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            SimpleBlockEntityVisualizer.builder(ModBlockEntities.HIGH_SPEED_TRACK.get())
                    .factory(HighSpeedTrackVisual::new)
                    .skipVanillaRender(be -> true)
                    .apply();

            SimpleBlockEntityVisualizer.builder(ModBlockEntities.BULLET_TRAIN_BOGEY.get())
                    .factory(BulletTrainBogeyVisual::new)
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
            SeatedCameraRollHandler.register();
            PantographKeyHandler.register();
            PonderIndex.addPlugin(new BulletTrainPonderPlugin());
            registerTooltips();
            CreateBulletTrain.LOGGER.info("[Phase3D] Registered Flywheel visuals, Ponder scenes, Shift tooltips, CantConfigScreen, CatenaryStringerPreviewRenderer, VVVF audio, SeatedCameraRollHandler, and PantographKeyHandler");
        });
    }

    private static void registerTooltips() {
        ModItems.ITEMS.getEntries().forEach(holder -> {
            Item item = holder.get();
            TooltipModifier modifier = new ItemDescription.Modifier(item, FontHelper.Palette.STANDARD_CREATE);
            TooltipModifier kinetic = KineticStats.create(item);
            if (kinetic != null) {
                modifier = modifier.andThen(kinetic);
            }
            TooltipModifier.REGISTRY.register(item, modifier);
        });
    }

    private void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new VvvfSoundProfile.ReloadListener());
    }

    /**
     * Runs at {@link EventPriority#LOWEST} so we wrap AFTER Create's {@code ModelSwapper} and Loconautics'
     * {@code DrivenBogeyModel}, covering both our 3 custom bogeys AND standard Create bogeys
     * ({@code create:track_bogey}, {@code create:large_track_bogey}, etc.) while preserving Loconautics
     * {@code Bearing Axle} support via {@code super} delegation.
     */
    private void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<ModelResourceLocation, BakedModel> models = event.getModels();
        int wrappedBlocks = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block instanceof AbstractBogeyBlock<?>) {
                wrapBogeyBakedModel(models, block);
                wrappedBlocks++;
            }
        }
        CreateBulletTrain.LOGGER.info("[Phase3D] Wrapped {} AbstractBogeyBlock model(s) with BulletTrainDrivenBogeyModel", wrappedBlocks);
    }

    private static void wrapBogeyBakedModel(Map<ModelResourceLocation, BakedModel> models, Block bogeyBlock) {
        for (BlockState state : bogeyBlock.getStateDefinition().getPossibleStates()) {
            ModelResourceLocation mrl = BlockModelShaper.stateToModelLocation(state);
            BakedModel existing = models.get(mrl);
            if (existing != null && !(existing instanceof BulletTrainDrivenBogeyModel)) {
                models.put(mrl, new BulletTrainDrivenBogeyModel(existing));
            }
        }
    }

    private void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlockEntities.HIGH_SPEED_TRACK.get(), HighSpeedTrackRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.BULLET_TRAIN_BOGEY.get(), BulletTrainBogeyRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.BOGEY_PANTOGRAPH.get(), BogeyPantographRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.PANTOGRAPH.get(), BogeyPantographRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.TRANSPONDER.get(), TransponderRenderer::new);
    }
}
