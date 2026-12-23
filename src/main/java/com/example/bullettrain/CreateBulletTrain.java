package com.example.bullettrain;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.config.Phase2Config;
import com.example.bullettrain.config.Phase3Config;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.debug.Phase0aCommands;
import com.example.bullettrain.debug.Phase0bCommands;
import com.example.bullettrain.debug.Phase1aCommands;
import com.example.bullettrain.debug.Phase1bCommands;
import com.example.bullettrain.debug.Phase2aCommands;
import com.example.bullettrain.debug.Phase2bCommands;
import com.example.bullettrain.catenary.CatenaryStringerManager;
import com.example.bullettrain.datapack.RollingStockProfileManager;
import com.example.bullettrain.debug.PantographCommands;
import com.example.bullettrain.debug.Phase3aCommands;
import com.example.bullettrain.debug.Phase3bCommands;
import com.example.bullettrain.debug.Phase3cCommands;
import com.example.bullettrain.debug.ShowcaseCommands;
import com.example.bullettrain.network.ModNetworking;
import com.example.bullettrain.registry.ModBlockEntities;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.registry.ModCeeDevices;
import com.example.bullettrain.registry.ModCreativeTabs;
import com.example.bullettrain.registry.ModDataComponents;
import com.example.bullettrain.registry.ModItems;
import com.example.bullettrain.registry.ModSounds;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Create : Bullet Train ({@code bullet_train}) entry point.
 *
 * <p>Phase 0A + Phase 0B + Phase 1 (Stage 1A &amp; Stage 1B): safety stopping envelope, multi-car consist
 * management &amp; 3-point chunk compression with Sticky Permit, Sable/Loconautics synchronous multi-car
 * physics boundary bridge, non-blocking CEE 1.1.4 async circuit bridge with 2-pantograph + {@code HvBusCoupler}
 * 2-stage BBM, High-Speed Slab Track with continuous 1-hop cant &amp; Flywheel visuals, Passive/Active tilting
 * bogeys &amp; hunting limit, telemetry loggers, and debug commands.
 */
@Mod(CreateBulletTrain.MODID)
public class CreateBulletTrain {
    public static final String MODID = "bullet_train";
    public static final Logger LOGGER = LogUtils.getLogger();

    private final Phase0aOrchestrator phase0aOrchestrator;
    private final Phase0aCommands phase0aCommands;
    private final Phase0bCommands phase0bCommands;
    private final Phase1aCommands phase1aCommands;
    private final Phase1bCommands phase1bCommands;
    private final Phase2aCommands phase2aCommands;
    private final Phase2bCommands phase2bCommands;
    private final Phase3aCommands phase3aCommands;
    private final Phase3bCommands phase3bCommands;
    private final Phase3cCommands phase3cCommands;
    private final ShowcaseCommands showcaseCommands;
    private final PantographCommands pantographCommands;

    public CreateBulletTrain(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase0aConfig.SPEC, "bullet_train-phase0a.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase0bConfig.SPEC, "bullet_train-phase0b.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase1Config.SPEC, "bullet_train-phase1.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase2Config.SPEC, "bullet_train-phase2.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase3Config.SPEC, "bullet_train-phase3.toml");

        ModBlocks.register(modEventBus);
        ModBlockEntities.register(modEventBus);
        ModCeeDevices.register(modEventBus);
        ModDataComponents.register(modEventBus);
        ModItems.register(modEventBus);
        ModCreativeTabs.register(modEventBus);
        ModSounds.register(modEventBus);

        this.phase0aOrchestrator = new Phase0aOrchestrator();
        this.phase0aCommands = new Phase0aCommands(this.phase0aOrchestrator);
        this.phase0bCommands = new Phase0bCommands(this.phase0aOrchestrator);
        this.phase1aCommands = new Phase1aCommands(this.phase0aOrchestrator);
        this.phase1bCommands = new Phase1bCommands(this.phase0aOrchestrator);
        this.phase2aCommands = new Phase2aCommands(this.phase0aOrchestrator);
        this.phase2bCommands = new Phase2bCommands(this.phase0aOrchestrator);
        this.phase3aCommands = new Phase3aCommands(this.phase0aOrchestrator);
        this.phase3bCommands = new Phase3bCommands(this.phase0aOrchestrator);
        this.phase3cCommands = new Phase3cCommands(this.phase0aOrchestrator);
        this.showcaseCommands = new ShowcaseCommands(this.phase0aOrchestrator);
        this.pantographCommands = new PantographCommands(this.phase0aOrchestrator);

        ModNetworking.setTogglePantographHandler(this.phase0aOrchestrator::handlePlayerTogglePantograph);
        com.example.bullettrain.rollingstock.TrainComputerBlock.setResetEbHandler(
                this.phase0aOrchestrator::handlePlayerResetComputerEb
        );
        modEventBus.addListener(this::onCommonSetup);
        modEventBus.addListener(ModNetworking::onRegisterPayloadHandlers);

        this.phase0aOrchestrator.registerEvents();
        NeoForge.EVENT_BUS.addListener(this.phase0aCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase0bCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase1aCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase1bCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase2aCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase2bCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase3aCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase3bCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase3cCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.showcaseCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.pantographCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(RollingStockProfileManager::onAddReloadListeners);
        NeoForge.EVENT_BUS.addListener(RollingStockProfileManager::onDatapackSync);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> CatenaryStringerManager.clearPlayer(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp) {
                CatenaryStringerManager.onPlayerChangedDimension(sp);
            }
        });

        LOGGER.info("[Phase3C] Initialized Create : Bullet Train ({})", MODID);
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(this.phase0aOrchestrator::onCommonSetup);
    }

    public Phase0aOrchestrator phase0aOrchestrator() {
        return phase0aOrchestrator;
    }
}
