package com.example.bullettrain.client.visual;

import com.example.bullettrain.api.CantMath;
import com.example.bullettrain.track.HighSpeedTrackBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackMaterial;
import net.minecraft.world.level.block.state.BlockState;
import com.simibubi.create.foundation.render.SpecialModels;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.material.CardinalLightingMode;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.BlockEntityVisual;
import dev.engine_room.flywheel.api.visual.SectionTrackedVisual;
import dev.engine_room.flywheel.api.visual.ShaderLightVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.material.LightShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.ModelUtil;
import dev.engine_room.flywheel.lib.model.baked.BlockModelBuilder;
import dev.engine_room.flywheel.lib.model.baked.SinglePosVirtualBlockGetter;
import dev.engine_room.flywheel.lib.transform.TransformStack;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import dev.engine_room.flywheel.lib.visual.AbstractVisual;
import it.unimi.dsi.fastutil.longs.LongArraySet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/**
 * Flywheel 1.0.6 {@link BlockEntityVisual} for {@link HighSpeedTrackBlockEntity} (Spec v1.2 §4.2,
 * Phase 1 Probe Report §3.1).
 *
 * <p>Renders continuous canted curves (inner-rail pivot lift + tie/rail roll + smooth-stone wedge foundation
 * skirt) AND the junction {@code HighSpeedTrackBlock} tilted at its boundary cant angle — rebuilt purely via
 * {@code VisualizationHelper.queueUpdate(be)} with ZERO {@code BlockState} mutations and ZERO Create Mixins.
 */
public final class HighSpeedTrackVisual extends AbstractVisual
        implements BlockEntityVisual<HighSpeedTrackBlockEntity>, ShaderLightVisual {

    /**
     * BlockState model cache using {@link LightShaders#FLAT} + {@link CardinalLightingMode#CHUNK} to match
     * Create's {@link SpecialModels#flatChunk} exactly under {@link ShaderLightVisual} (prevents pitch-black
     * {@code SMOOTH_WHEN_EMBEDDED} instances when {@code instance.light} is unset).
     */
    private static final RendererReloadCache<BlockState, Model> FLAT_CHUNK_BLOCKS =
            new RendererReloadCache<>(state -> new BlockModelBuilder(
                    SinglePosVirtualBlockGetter.createFullDark().blockState(state),
                    List.of(BlockPos.ZERO)
            ).materialFunc((renderType, shaded, ambientOcclusion) -> {
                Material base = ModelUtil.getMaterial(renderType, shaded, ambientOcclusion);
                if (base == null) {
                    return null;
                }
                return SimpleMaterial.builderOf(base)
                        .light(LightShaders.FLAT)
                        .cardinalLightingMode(shaded ? CardinalLightingMode.CHUNK : CardinalLightingMode.OFF)
                        .build();
            }).build());

    public static Model flatChunkBlock(BlockState state) {
        return FLAT_CHUNK_BLOCKS.get(state);
    }

    private final HighSpeedTrackBlockEntity blockEntity;
    private final BlockPos pos;
    private final BlockPos visualPos;
    private final List<TransformedInstance> allInstances = new ArrayList<>();
    @Nullable
    private SectionTrackedVisual.SectionCollector lightSections;

    public HighSpeedTrackVisual(VisualizationContext ctx, HighSpeedTrackBlockEntity blockEntity, float partialTick) {
        super(ctx, blockEntity.getLevel(), partialTick);
        this.blockEntity = blockEntity;
        this.pos = blockEntity.getBlockPos();
        this.visualPos = this.pos.subtract(ctx.renderOrigin());
        rebuildAll();
    }

    @Override
    public void setSectionCollector(SectionTrackedVisual.SectionCollector sectionCollector) {
        this.lightSections = sectionCollector;
        if (sectionCollector != null) {
            sectionCollector.sections(collectLightSections());
        }
    }

    @Override
    public void update(float partialTick) {
        _delete();
        rebuildAll();
        if (this.lightSections != null) {
            this.lightSections.sections(collectLightSections());
        }
    }

    private void rebuildAll() {
        if (this.level == null) {
            return;
        }

        // 1. Render junction block itself tilted at boundary cant angle (replaces vanilla chunk mesh when HAS_BE=true).
        //    Pass HAS_BE=false to Models.block so BakedModelBufferer sees RenderShape.MODEL (not ENTITYBLOCK_ANIMATED).
        BlockState state = this.blockEntity.getBlockState();
        BlockState renderModelState = state.hasProperty(TrackBlock.HAS_BE)
                ? state.setValue(TrackBlock.HAS_BE, false)
                : state;
        double boundaryCantRad = CantTrackGeometry.resolveJunctionBoundaryCantRad(this.level, this.blockEntity);
        double boundaryLift = CantMath.innerRailLiftBlocks(boundaryCantRad);
        float axisYaw = CantTrackGeometry.junctionAxisYawRad(state);

        int junctionLight = LevelRenderer.getLightColor(this.level, this.pos);
        TransformedInstance junctionInst = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, flatChunkBlock(renderModelState))
                .createInstance();
        junctionInst.setIdentityTransform()
                .translate(visualPos.getX(), visualPos.getY() + (float) boundaryLift, visualPos.getZ())
                .translate(0.5f, 0.125f, 0.5f)
                .rotateY(axisYaw)
                .rotateZ((float) boundaryCantRad)
                .rotateY(-axisYaw)
                .translate(-0.5f, -0.125f, -0.5f)
                .light(junctionLight)
                .setChanged();
        allInstances.add(junctionInst);

        if (Math.abs(boundaryCantRad) > 0.005) {
            float skirtH = (float) Math.max(0.14, CantMath.outerRailElevationBlocks(boundaryCantRad) + 0.14);
            TransformedInstance junctionSkirt = instancerProvider()
                    .instancer(InstanceTypes.TRANSFORMED, flatChunkBlock(Blocks.SMOOTH_STONE.defaultBlockState()))
                    .createInstance();
            junctionSkirt.setIdentityTransform()
                    .translate(visualPos.getX(), visualPos.getY() + (float) boundaryLift, visualPos.getZ())
                    .translate(0.5f, 0.05f, 0.5f)
                    .rotateY(axisYaw)
                    .rotateZ((float) boundaryCantRad)
                    .scale(2.15f, skirtH, 1.35f)
                    .translate(-0.5f, -1.0f, -0.5f)
                    .light(junctionLight)
                    .setChanged();
            allInstances.add(junctionSkirt);
        }

        // 2. Render all primary BezierConnections owned by this track BE with continuous cant + foundation skirts
        for (BezierConnection bc : this.blockEntity.getConnections().values()) {
            if (bc == null || !bc.isPrimary()) {
                continue;
            }
            buildBezierInstances(bc);
        }
    }

    private void buildBezierInstances(BezierConnection bc) {
        List<CantTrackGeometry.SegmentPose> segments = CantTrackGeometry.buildCantedSegments(
                this.level.dimension(),
                bc,
                null
        );
        if (segments.isEmpty()) {
            return;
        }

        TrackMaterial.TrackModelHolder holder = bc.getMaterial().getModelHolder();
        if (holder == null || holder.tie().get() == null || holder.leftSegment().get() == null || holder.rightSegment().get() == null) {
            return;
        }
        var tieInstancer = instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.tie()));
        var leftInstancer = instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.leftSegment()));
        var rightInstancer = instancerProvider().instancer(InstanceTypes.TRANSFORMED, SpecialModels.flatChunk(holder.rightSegment()));
        var skirtInstancer = instancerProvider().instancer(InstanceTypes.TRANSFORMED, flatChunkBlock(Blocks.SMOOTH_STONE.defaultBlockState()));

        PoseStack baseStack = new PoseStack();
        TransformStack.of(baseStack).translate(this.visualPos);

        for (CantTrackGeometry.SegmentPose seg : segments) {
            int segLight = LevelRenderer.getLightColor(this.level, seg.lightPos());
            TransformedInstance tie = tieInstancer.createInstance();
            tie.setTransform(baseStack).mul(seg.tiePose()).light(segLight).setChanged();
            allInstances.add(tie);

            TransformedInstance left = leftInstancer.createInstance();
            left.setTransform(baseStack).mul(seg.leftRailPose()).light(segLight).setChanged();
            allInstances.add(left);

            TransformedInstance right = rightInstancer.createInstance();
            right.setTransform(baseStack).mul(seg.rightRailPose()).light(segLight).setChanged();
            allInstances.add(right);

            if (seg.skirtPose() != null) {
                TransformedInstance skirt = skirtInstancer.createInstance();
                skirt.setTransform(baseStack).mul(seg.skirtPose()).light(segLight).setChanged();
                allInstances.add(skirt);
            }
        }
    }

    @Override
    protected void _delete() {
        for (TransformedInstance inst : allInstances) {
            inst.delete();
        }
        allInstances.clear();
    }

    public LongSet collectLightSections() {
        int minX = pos.getX() - 1;
        int minY = pos.getY() - 1;
        int minZ = pos.getZ() - 1;
        int maxX = pos.getX() + 1;
        int maxY = pos.getY() + 2;
        int maxZ = pos.getZ() + 1;

        for (BezierConnection bc : blockEntity.getConnections().values()) {
            if (bc == null || !bc.isPrimary()) {
                continue;
            }
            AABB bb = bc.getBounds();
            minX = Math.min(minX, Mth.floor(bb.minX) - 1);
            minY = Math.min(minY, Mth.floor(bb.minY) - 1);
            minZ = Math.min(minZ, Mth.floor(bb.minZ) - 1);
            maxX = Math.max(maxX, Mth.ceil(bb.maxX) + 1);
            maxY = Math.max(maxY, Mth.ceil(bb.maxY) + 2);
            maxZ = Math.max(maxZ, Mth.ceil(bb.maxZ) + 1);
        }

        LongSet sections = new LongArraySet();
        int sx0 = SectionPos.blockToSectionCoord(minX);
        int sy0 = SectionPos.blockToSectionCoord(minY);
        int sz0 = SectionPos.blockToSectionCoord(minZ);
        int sx1 = SectionPos.blockToSectionCoord(maxX);
        int sy1 = SectionPos.blockToSectionCoord(maxY);
        int sz1 = SectionPos.blockToSectionCoord(maxZ);
        for (int sx = sx0; sx <= sx1; sx++) {
            for (int sy = sy0; sy <= sy1; sy++) {
                for (int sz = sz0; sz <= sz1; sz++) {
                    sections.add(SectionPos.asLong(sx, sy, sz));
                }
            }
        }
        return sections;
    }

    @Override
    public void collectCrumblingInstances(Consumer<Instance> consumer) {
        for (TransformedInstance inst : allInstances) {
            consumer.accept(inst);
        }
    }
}
