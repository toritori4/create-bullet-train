package com.example.bullettrain;

import com.example.bullettrain.config.Phase0aConfig;
import com.example.bullettrain.config.Phase0bConfig;
import com.example.bullettrain.config.Phase1Config;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.example.bullettrain.debug.Phase0aCommands;
import com.example.bullettrain.debug.Phase0bCommands;
import com.example.bullettrain.debug.Phase1aCommands;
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
 * <p>Phase 0A + Phase 0B + Phase 1 Stage 1A scope (ZERO Mixins): safety stopping envelope,
 * multi-car consist management &amp; 3-point chunk compression with Sticky Permit, Sable/Loconautics
 * synchronous multi-car physics boundary bridge, non-blocking CEE 1.1.4 async circuit bridge with
 * 2-pantograph + {@code HvBusCoupler} 2-stage BBM, telemetry loggers, and debug commands.
 */
@Mod(CreateBulletTrain.MODID)
public class CreateBulletTrain {
    public static final String MODID = "bullet_train";
    public static final Logger LOGGER = LogUtils.getLogger();

    private final Phase0aOrchestrator phase0aOrchestrator;
    private final Phase0aCommands phase0aCommands;
    private final Phase0bCommands phase0bCommands;
    private final Phase1aCommands phase1aCommands;

    public CreateBulletTrain(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase0aConfig.SPEC, "bullet_train-phase0a.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase0bConfig.SPEC, "bullet_train-phase0b.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, Phase1Config.SPEC, "bullet_train-phase1.toml");

        this.phase0aOrchestrator = new Phase0aOrchestrator();
        this.phase0aCommands = new Phase0aCommands(this.phase0aOrchestrator);
        this.phase0bCommands = new Phase0bCommands(this.phase0aOrchestrator);
        this.phase1aCommands = new Phase1aCommands(this.phase0aOrchestrator);

        modEventBus.addListener(this::onCommonSetup);

        this.phase0aOrchestrator.registerEvents();
        NeoForge.EVENT_BUS.addListener(this.phase0aCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase0bCommands::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this.phase1aCommands::onRegisterCommands);

        LOGGER.info("[Phase1A] Initialized Create : Bullet Train ({})", MODID);
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(this.phase0aOrchestrator::onCommonSetup);
    }

    public Phase0aOrchestrator phase0aOrchestrator() {
        return phase0aOrchestrator;
    }
}
