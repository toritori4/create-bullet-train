package com.example.bullettrain.client.visual;

import com.example.bullettrain.CreateBulletTrain;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import net.minecraft.resources.ResourceLocation;

/**
 * Client-only Flywheel 1.0.6 {@link PartialModel} registry (Phase 3 Stage 3D-1).
 *
 * <p>Loaded strictly on {@code Dist.CLIENT} so Dedicated Server never references client model classes.
 */
public final class ModPartialModels {

    // Single-arm pantograph articulated components (shared by pantograph & bogey_pantograph visuals)
    public static final PartialModel PANTOGRAPH_BASE = block("pantograph/base");
    public static final PartialModel BOGEY_PANTOGRAPH_BASE = block("pantograph/bogey_base");
    public static final PartialModel PANTOGRAPH_LOWER_ARM = block("pantograph/lower_arm");
    public static final PartialModel PANTOGRAPH_UPPER_ARM = block("pantograph/upper_arm");
    public static final PartialModel PANTOGRAPH_COLLECTOR = block("pantograph/collector");

    // High-Speed Concrete Slab Track curved Bezier segments
    public static final PartialModel HIGH_SPEED_TRACK_TIE = block("high_speed_track/tie");
    public static final PartialModel HIGH_SPEED_TRACK_SEGMENT_LEFT = block("high_speed_track/segment_left");
    public static final PartialModel HIGH_SPEED_TRACK_SEGMENT_RIGHT = block("high_speed_track/segment_right");

    // Persistent on-track ATC Transponder directional / bidirectional overlay plates
    public static final PartialModel TRANSPONDER_OVERLAY_SINGLE = block("transponder/overlay_single");
    public static final PartialModel TRANSPONDER_OVERLAY_DUAL = block("transponder/overlay_dual");

    // Motorized M-Bogey visual overlays (static BakedModelWrapper top + dynamic Flywheel/BER motor housing)
    public static final PartialModel BOGEY_MOTORIZED_TOP = block("bogey/motorized_top");
    public static final PartialModel BOGEY_MOTORIZED_HOUSING = block("bogey/motorized_housing");

    private ModPartialModels() {
    }

    private static PartialModel block(String path) {
        return PartialModel.of(ResourceLocation.fromNamespaceAndPath(CreateBulletTrain.MODID, "block/" + path));
    }

    public static void init() {
        // Forces static initialization during client mod construction before model baking
    }
}
