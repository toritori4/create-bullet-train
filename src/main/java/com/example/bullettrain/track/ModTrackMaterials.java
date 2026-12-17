package com.example.bullettrain.track;

import com.example.bullettrain.CreateBulletTrain;
import com.example.bullettrain.client.visual.ModPartialModels;
import com.example.bullettrain.registry.ModBlocks;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.content.trains.track.TrackMaterialFactory;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;

/**
 * Registers the {@code bullet_train:high_speed_slab} {@link TrackMaterial} using Create 6.0's public
 * {@link TrackMaterialFactory} with {@link TrackMaterial.TrackType#STANDARD} so all standard, high-speed,
 * and tilting bogeys seamlessly interoperate across both standard tracks and high-speed slab tracks.
 */
public final class ModTrackMaterials {
    public static final ResourceLocation HIGH_SPEED_SLAB_ID =
            ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "high_speed_slab");

    public static final TrackMaterial HIGH_SPEED_SLAB = TrackMaterialFactory.make(HIGH_SPEED_SLAB_ID)
            .lang("High-Speed Slab")
            .block(() -> ModBlocks.HIGH_SPEED_TRACK::get)
            .particle(ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "block/concrete_slab"))
            .sleeper(Blocks.SMOOTH_STONE_SLAB)
            .trackType(TrackMaterial.TrackType.STANDARD)
            .customModels(
                    () -> () -> ModPartialModels.HIGH_SPEED_TRACK_TIE,
                    () -> () -> ModPartialModels.HIGH_SPEED_TRACK_SEGMENT_LEFT,
                    () -> () -> ModPartialModels.HIGH_SPEED_TRACK_SEGMENT_RIGHT
            )
            .noRecipeGen()
            .build();

    private ModTrackMaterials() {
    }

    public static void init() {
        // Forces static initialization & registration into TrackMaterial.ALL before block registration.
    }

    public static boolean isHighSpeedSlab(@javax.annotation.Nullable TrackMaterial material) {
        return material != null && HIGH_SPEED_SLAB_ID.equals(material.id);
    }

    public static boolean isHighSpeedSlabEdge(@javax.annotation.Nullable TrackEdge edge) {
        return edge != null && isHighSpeedSlab(edge.getTrackMaterial());
    }
}
