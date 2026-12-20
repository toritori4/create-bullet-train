package com.example.bullettrain.client.ponder;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.registry.ModBlocks;
import com.example.bullettrain.registry.ModItems;
import net.createmod.ponder.api.registration.PonderPlugin;
import net.createmod.ponder.api.registration.PonderSceneRegistrationHelper;
import net.createmod.ponder.api.registration.PonderTagRegistrationHelper;
import net.minecraft.resources.ResourceLocation;

/**
 * Client-only Ponder plugin registering the 4 core Create : Bullet Train tutorial scenes
 * and Ponder index tag across all 12 survival blocks and items.
 */
public final class BulletTrainPonderPlugin implements PonderPlugin {

    public static final ResourceLocation TAG_HIGH_SPEED_RAIL =
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "high_speed_rail");

    @Override
    public String getModId() {
        return CreateBulletTrain.MODID;
    }

    @Override
    public void registerScenes(PonderSceneRegistrationHelper<ResourceLocation> helper) {
        // Scene 1: High-Speed Slab Track & Cant Curves
        helper.forComponents(ModBlocks.HIGH_SPEED_TRACK.getId())
                .addStoryBoard("high_speed_track", BulletTrainPonderScenes::highSpeedTrack);

        // Scene 2: M-Bogey Traction Motor, Roof Pantographs & Regenerative Absorber
        helper.forComponents(
                        ModBlocks.TRACTION_MOTOR.getId(),
                        ModBlocks.PANTOGRAPH.getId(),
                        ModBlocks.BOGEY_PANTOGRAPH.getId(),
                        ModBlocks.REGEN_ABSORBER.getId())
                .addStoryBoard("traction_and_pantograph", BulletTrainPonderScenes::tractionAndPantograph);

        // Scene 3: High-Speed / Tilting Bogeys & Train Computer (128 RPM + Backup)
        helper.forComponents(
                        ModBlocks.HIGH_SPEED_BOGEY.getId(),
                        ModBlocks.PASSIVE_TILTING_BOGEY.getId(),
                        ModBlocks.ACTIVE_TILTING_BOGEY.getId(),
                        ModBlocks.TRAIN_COMPUTER.getId(),
                        ModBlocks.COMPACT_UPS.getId())
                .addStoryBoard("tilting_and_computer", BulletTrainPonderScenes::tiltingAndComputer);

        // Scene 4: Bidirectional ATC Transponder & Catenary Stringer (12-step height)
        helper.forComponents(
                        ModBlocks.TRANSPONDER.getId(),
                        ModItems.CATENARY_STRINGER.getId())
                .addStoryBoard("transponder_and_stringer", BulletTrainPonderScenes::transponderAndStringer);
    }

    @Override
    public void registerTags(PonderTagRegistrationHelper<ResourceLocation> helper) {
        helper.registerTag(TAG_HIGH_SPEED_RAIL)
                .addToIndex()
                .item(ModBlocks.HIGH_SPEED_TRACK.get(), true, false)
                .title("High-Speed Rail")
                .description("Components for building and operating high-speed bullet trains")
                .register();

        helper.addToTag(TAG_HIGH_SPEED_RAIL)
                .add(ModBlocks.HIGH_SPEED_TRACK.getId())
                .add(ModBlocks.HIGH_SPEED_BOGEY.getId())
                .add(ModBlocks.PASSIVE_TILTING_BOGEY.getId())
                .add(ModBlocks.ACTIVE_TILTING_BOGEY.getId())
                .add(ModBlocks.TRACTION_MOTOR.getId())
                .add(ModBlocks.PANTOGRAPH.getId())
                .add(ModBlocks.BOGEY_PANTOGRAPH.getId())
                .add(ModBlocks.TRAIN_COMPUTER.getId())
                .add(ModBlocks.COMPACT_UPS.getId())
                .add(ModBlocks.TRANSPONDER.getId())
                .add(ModBlocks.REGEN_ABSORBER.getId())
                .add(ModItems.CATENARY_STRINGER.getId());
    }
}
