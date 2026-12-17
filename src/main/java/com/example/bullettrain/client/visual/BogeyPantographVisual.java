package com.example.bullettrain.client.visual;

import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
import com.example.bullettrain.rollingstock.PantographBlockEntity;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.model.Models;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import java.util.function.Consumer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import org.joml.Quaterniond;
import org.joml.Quaternionf;

/**
 * Flywheel {@link SimpleDynamicVisual} for {@link PantographBlockEntity} / {@link BogeyPantographBlockEntity}
 * (Spec v1.2 §4.3; Phase 3 Stage 3D-1 single-arm pantograph overhaul).
 *
 * <p>Uses custom Create/CEE-aligned {@link ModPartialModels} for the single-arm pantograph assembly and applies
 * the exact inverse of the parent {@link ClientSubLevel}'s visual cant+tilt roll so the collector pan stays
 * strictly horizontal and centered over the catenary wire even while the carbody tilts.
 */
public final class BogeyPantographVisual<T extends PantographBlockEntity> extends AbstractBlockEntityVisual<T>
        implements SimpleDynamicVisual {

    private final TransformedInstance baseFrame;
    private final TransformedInstance lowerArm;
    private final TransformedInstance upperArm;
    private final TransformedInstance collectorPan;

    public BogeyPantographVisual(VisualizationContext ctx, T blockEntity, float partialTick) {
        super(ctx, blockEntity, partialTick);
        boolean isBogeyDirect = blockEntity instanceof BogeyPantographBlockEntity;
        this.baseFrame = instancerProvider()
                .instancer(
                        InstanceTypes.TRANSFORMED,
                        Models.partial(isBogeyDirect ? ModPartialModels.BOGEY_PANTOGRAPH_BASE : ModPartialModels.PANTOGRAPH_BASE)
                )
                .createInstance();
        this.lowerArm = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModPartialModels.PANTOGRAPH_LOWER_ARM))
                .createInstance();
        this.upperArm = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModPartialModels.PANTOGRAPH_UPPER_ARM))
                .createInstance();
        this.collectorPan = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModPartialModels.PANTOGRAPH_COLLECTOR))
                .createInstance();
        updateInstances(partialTick);
    }

    @Override
    public void beginFrame(DynamicVisual.Context ctx) {
        updateInstances(ctx.partialTick());
    }

    private void updateInstances(float partialTick) {
        boolean raised = true;
        Quaternionf counterRoll = new Quaternionf();
        float lateralCenterFixX = 0.0f;
        float lateralCenterFixZ = 0.0f;
        float liftCompY = 0.0f;

        ClientSubLevel clientSub = null;
        if (this.level != null) {
            SubLevelContainer container = SubLevelContainer.getContainer(this.level);
            if (container != null && container.inBounds(this.pos)) {
                LevelPlot plot = container.getPlot(new ChunkPos(this.pos));
                if (plot != null && plot.getSubLevel() instanceof ClientSubLevel cs) {
                    clientSub = cs;
                }
            }
        }
        if (clientSub != null) {
            ClientCarriageVisualCache.CarriageVisualState vis = ClientCarriageVisualCache.get(clientSub.getUniqueId());
            if (vis != null) {
                raised = vis.pantoRaised;
            }
            ClientVisualRollTracker.AppliedRoll applied = ClientVisualRollTracker.get(clientSub.getUniqueId());
            if (applied != null && Math.abs(applied.totalRollRad) > 1.0e-5f) {
                // Local counter-rotation: q_counter = q_base^-1 * q_roll^-1 * q_base
                // Guarantees q_render * q_counter = q_base (strictly horizontal!)
                Quaterniond qBaseInv = new Quaterniond(applied.baseOrientation).conjugate();
                Quaterniond qRollInv = new Quaterniond(applied.worldRoll).conjugate();
                Quaterniond qCounter = new Quaterniond(qBaseInv).mul(qRollInv).mul(applied.baseOrientation);
                counterRoll.set((float) qCounter.x, (float) qCounter.y, (float) qCounter.z, (float) qCounter.w);

                // Keep collector head aligned horizontally with track centerline at roof height (~3.2 blocks above rail pivot)
                double roofHeight = 3.2;
                double worldRightX = -applied.worldFwdZ;
                double worldRightZ = applied.worldFwdX;
                double shiftMag = -roofHeight * Math.sin(applied.totalRollRad);
                var localShift = new org.joml.Vector3d(worldRightX * shiftMag, -applied.innerRailLift, worldRightZ * shiftMag);
                qBaseInv.transform(localShift);
                lateralCenterFixX = (float) localShift.x;
                liftCompY = (float) localShift.y;
                lateralCenterFixZ = (float) localShift.z;
            }
        }

        Direction facing = blockState.hasProperty(HorizontalDirectionalBlock.FACING)
                ? blockState.getValue(HorizontalDirectionalBlock.FACING)
                : Direction.NORTH;
        float yawRad = (float) Math.toRadians(-facing.toYRot());

        float bx = getVisualPosition().getX();
        float by = getVisualPosition().getY();
        float bz = getVisualPosition().getZ();

        // 1. Insulator mounting base rotates with carbody roof
        baseFrame.setIdentityTransform()
                .translate(bx, by, bz)
                .center()
                .rotateY(yawRad)
                .uncenter()
                .setChanged();

        // Single-arm articulated kinematics (in local block space where center = (0.5, 0.5, 0.5)):
        //   Raised:  base pivot (0, -0.10, +0.22) -> elbow (0, +0.49, -0.18) -> collector (0, +1.05, +0.02)
        //   Lowered: folded neatly above insulator frame at collector y = +0.16 (0.66 blocks above roof)
        float lowerMidY = raised ? 0.20f : 0.02f;
        float lowerMidZ = raised ? 0.02f : 0.00f;
        float lowerPitch = raised ? -0.58f : -1.32f;

        float upperMidY = raised ? 0.76f : 0.10f;
        float upperMidZ = raised ? -0.08f : -0.04f;
        float upperPitch = raised ? 0.42f : 1.32f;

        float collectorY = raised ? 1.05f : 0.18f;
        float collectorZ = raised ? 0.02f : 0.00f;

        // 2. Lower single-arm strut (counter-rolled)
        lowerArm.setIdentityTransform()
                .translate(bx + lateralCenterFixX * 0.4f, by + liftCompY * 0.4f, bz + lateralCenterFixZ * 0.4f)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, lowerMidY, lowerMidZ)
                .rotateX(lowerPitch)
                .uncenter()
                .setChanged();

        // 3. Upper twin-tube arm (counter-rolled)
        upperArm.setIdentityTransform()
                .translate(bx + lateralCenterFixX * 0.75f, by + liftCompY * 0.75f, bz + lateralCenterFixZ * 0.75f)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, upperMidY, upperMidZ)
                .rotateX(upperPitch)
                .uncenter()
                .setChanged();

        // 4. Wide twin-strip graphite+copper collector head with swept horns (strictly horizontal!)
        collectorPan.setIdentityTransform()
                .translate(bx + lateralCenterFixX, by + liftCompY, bz + lateralCenterFixZ)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, collectorY, collectorZ)
                .uncenter()
                .setChanged();
    }

    @Override
    public void updateLight(float partialTick) {
        relight(baseFrame, lowerArm, upperArm, collectorPan);
    }

    @Override
    protected void _delete() {
        baseFrame.delete();
        lowerArm.delete();
        upperArm.delete();
        collectorPan.delete();
    }

    @Override
    public void collectCrumblingInstances(Consumer<Instance> consumer) {
        consumer.accept(baseFrame);
        consumer.accept(collectorPan);
    }
}
