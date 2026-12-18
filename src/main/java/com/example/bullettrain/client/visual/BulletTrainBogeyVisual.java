package com.example.bullettrain.client.visual;

import com.example.bullettrain.rollingstock.BulletTrainBogeyBlockEntity;
import com.example.bullettrain.rollingstock.TractionMotorAdjacency;
import com.lycoris.loconautics.common.BogeyGroundDrop;
import com.lycoris.loconautics.config.BogeyRenderConfig;
import com.lycoris.loconautics.trainphysics.state.SableTrainClientRegistry;
import com.lycoris.loconautics.trainphysics.visual.BogeyRenderFrame;
import com.lycoris.loconautics.trainphysics.visual.BogeyWheelAnimator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.content.trains.bogey.BogeySizes;
import com.simibubi.create.content.trains.bogey.BogeyStyle;
import com.simibubi.create.content.trains.bogey.BogeyVisual;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.model.Models;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import org.joml.Quaterniond;
import org.joml.Quaternionf;

/**
 * Flywheel 1.0.6 {@link SimpleDynamicVisual} for {@link BulletTrainBogeyBlockEntity}
 * ({@code high_speed_bogey}, {@code passive_tilting_bogey}, {@code active_tilting_bogey}) with ZERO extra Mixins.
 *
 * <p>Uses Loconautics' public {@link BogeyRenderFrame#of} + {@link BogeyWheelAnimator#frame} APIs and applies exact
 * {@code -tiltRad} anti-tilt roll compensation (when {@code BogeyRenderConfig.rolling() == true}, or {@code +cantRad}
 * when {@code false}) around the wheel-tread rail-head pivot ({@code y = -1.3125} relative to bogey block center),
 * keeping bogey wheels strictly flush on canted rails while the tilting carbody leans further inward.
 */
public final class BulletTrainBogeyVisual extends AbstractBlockEntityVisual<BulletTrainBogeyBlockEntity>
        implements SimpleDynamicVisual {

    /** Matches Create's {@code BogeyBlockEntityVisual} / Loconautics {@code BogeyYawVisualMixin} Y offset. */
    private static final float BOGEY_VISUAL_Y_OFFSET = -1.5078125f;

    /** Rail-head pivot relative to bogey block center {@code (0.5, 0.5, 0.5)}: {@code -0.8125 - 0.5 = -1.3125}. */
    static final float RAIL_HEAD_PIVOT_FROM_CENTER_Y = -1.3125f;

    /** Y placement of M-bogey copper/brass motor housing relative to bogey block center (sits snugly on wheelbase frame). */
    static final float MOTOR_HOUSING_LOCAL_Y = -1.0625f;

    private final PoseStack poseStack = new PoseStack();
    @Nullable
    private final BogeySizes.BogeySize bogeySize;
    private BogeyStyle lastStyle;
    @Nullable
    private BogeyVisual bogey;
    private final TransformedInstance motorizedHousing;

    public BulletTrainBogeyVisual(
            VisualizationContext ctx,
            BulletTrainBogeyBlockEntity blockEntity,
            float partialTick
    ) {
        super(ctx, blockEntity, partialTick);
        this.motorizedHousing = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModPartialModels.BOGEY_MOTORIZED_HOUSING))
                .createInstance();
        this.lastStyle = blockEntity.getStyle();
        if (this.blockState.getBlock() instanceof AbstractBogeyBlock<?> bogeyBlock) {
            this.bogeySize = bogeyBlock.getSize();
            this.bogey = this.lastStyle.createVisual(this.bogeySize, ctx, partialTick, false);
            updateLight(partialTick);
            updateBogey(partialTick);
        } else {
            this.bogeySize = null;
            this.motorizedHousing.setZeroTransform().setChanged();
        }
    }

    @Override
    public void beginFrame(DynamicVisual.Context ctx) {
        if (this.bogeySize == null) {
            return;
        }
        float partialTick = ctx.partialTick();
        BogeyStyle currentStyle = this.blockEntity.getStyle();
        if (currentStyle != this.lastStyle || this.bogey == null) {
            if (this.bogey != null) {
                this.bogey.delete();
            }
            this.lastStyle = currentStyle;
            this.bogey = this.lastStyle.createVisual(this.bogeySize, this.visualizationContext, partialTick, false);
            updateLight(partialTick);
        }
        updateBogey(partialTick);
    }

    private void updateBogey(float partialTick) {
        if (this.bogey == null) {
            return;
        }
        BlockPos visPos = getVisualPosition();
        this.poseStack.last().pose().identity();
        this.poseStack.last().normal().identity();
        this.poseStack.translate(visPos.getX() + 0.5f, visPos.getY() + 0.5f, visPos.getZ() + 0.5f);

        ClientSubLevel clientSub = Sable.HELPER.getContainingClient(this.blockEntity);
        boolean isTrain = clientSub != null && SableTrainClientRegistry.isTrain(clientSub.getUniqueId());

        boolean motorized = TractionMotorAdjacency.isBogeyMotorized(
                this.blockEntity.getLevel(), this.blockEntity.getBlockPos(), this.blockState
        );

        if (!isTrain) {
            float groundDrop = BogeyGroundDrop.of(this.blockEntity);
            if (groundDrop > 0.0f) {
                this.poseStack.translate(0.0f, -groundDrop, 0.0f);
            }
            if (this.blockState.hasProperty(AbstractBogeyBlock.AXIS)
                    && this.blockState.getValue(AbstractBogeyBlock.AXIS) == Direction.Axis.X) {
                this.poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));
            }
            updateMotorizedHousingInstance(motorized);
            this.poseStack.translate(0.0f, BOGEY_VISUAL_Y_OFFSET, 0.0f);
        } else {
            BogeyRenderFrame.Frame frame = BogeyRenderFrame.of(this.blockEntity, clientSub, partialTick);
            this.poseStack.translate(frame.bodyCounter().x, frame.bodyCounter().y, frame.bodyCounter().z);
            applyAntiTiltAroundRailHead(this.poseStack, clientSub);
            this.poseStack.mulPose(frame.local());
            this.poseStack.translate(frame.sway().x, frame.sway().y, frame.sway().z);
            updateMotorizedHousingInstance(motorized);
            this.poseStack.translate(0.0f, BOGEY_VISUAL_Y_OFFSET, 0.0f);
            BogeyWheelAnimator.frame(this.blockEntity);
        }

        CompoundTag bogeyData = this.blockEntity.getBogeyData();
        float wheelAngle = this.blockEntity.getVirtualAngle(partialTick);
        this.bogey.update(bogeyData, wheelAngle, this.poseStack);
    }

    private void updateMotorizedHousingInstance(boolean motorized) {
        if (!motorized) {
            this.motorizedHousing.setZeroTransform().setChanged();
            return;
        }
        this.poseStack.pushPose();
        this.poseStack.translate(-0.5f, MOTOR_HOUSING_LOCAL_Y, -0.5f);
        this.motorizedHousing.setTransform(this.poseStack).setChanged();
        this.poseStack.popPose();
    }

    /**
     * Applies exact inverse-tilt compensation around the bogey's wheel-tread rail-head pivot so bogey wheels
     * match the canted track plane ({@code cantRad}) while the carbody leans further inward by {@code tiltRad}.
     *
     * <p>Works under both Loconautics {@code BogeyRenderConfig.Style.ROLLING} (cancels {@code -tiltRad}) and
     * {@code CLASSIC} (adds {@code +cantRad} to align flat bogeys with the canted rail).
     */
    static void applyAntiTiltAroundRailHead(PoseStack ms, ClientSubLevel clientSub) {
        ClientVisualRollTracker.AppliedRoll applied = ClientVisualRollTracker.get(clientSub.getUniqueId());
        if (applied == null) {
            return;
        }
        float deltaRollRad = BogeyRenderConfig.rolling() ? -applied.tiltRad : applied.cantRad;
        if (Math.abs(deltaRollRad) <= 1.0e-4f) {
            return;
        }
        // Current rolled sublevel orientation in world space: Q_sub = Q_roll * Q_base
        Quaterniond qSub = new Quaterniond(applied.worldRoll).mul(applied.baseOrientation);
        Quaterniond qDeltaWorld = new Quaterniond().fromAxisAngleRad(
                applied.worldFwdX, 0.0, applied.worldFwdZ, deltaRollRad
        );
        // Project world-space roll delta into sublevel-local frame: Q_delta_local = Q_sub^-1 * Q_delta_world * Q_sub
        Quaterniond qDeltaLocalD = new Quaterniond(qSub).conjugate().mul(qDeltaWorld).mul(qSub);
        Quaternionf qDeltaLocal = new Quaternionf(
                (float) qDeltaLocalD.x,
                (float) qDeltaLocalD.y,
                (float) qDeltaLocalD.z,
                (float) qDeltaLocalD.w
        );
        ms.translate(0.0f, RAIL_HEAD_PIVOT_FROM_CENTER_Y, 0.0f);
        ms.mulPose(qDeltaLocal);
        ms.translate(0.0f, -RAIL_HEAD_PIVOT_FROM_CENTER_Y, 0.0f);
    }

    @Override
    public void updateLight(float partialTick) {
        int light = computePackedLight();
        if (this.bogey != null) {
            this.bogey.updateLight(light);
        }
        this.motorizedHousing.light(light).setChanged();
    }

    @Override
    protected void _delete() {
        if (this.bogey != null) {
            this.bogey.delete();
            this.bogey = null;
        }
        this.motorizedHousing.delete();
    }

    @Override
    public void collectCrumblingInstances(Consumer<Instance> consumer) {
        if (this.bogey != null) {
            this.bogey.collectCrumblingInstances(consumer);
        }
        consumer.accept(this.motorizedHousing);
    }
}
