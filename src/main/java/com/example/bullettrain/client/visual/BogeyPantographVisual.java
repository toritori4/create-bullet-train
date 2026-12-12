package com.example.bullettrain.client.visual;

import com.example.bullettrain.network.ClientCarriageVisualCache;
import com.example.bullettrain.rollingstock.BogeyPantographBlock;
import com.example.bullettrain.rollingstock.BogeyPantographBlockEntity;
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
import net.minecraft.world.level.block.Blocks;
import org.joml.Quaterniond;
import org.joml.Quaternionf;

/**
 * Flywheel {@link SimpleDynamicVisual} for {@link BogeyPantographBlockEntity} (Spec v1.2 §4.3, Probe Report §3.2).
 *
 * <p>Applies the exact inverse of the parent {@link ClientSubLevel}'s visual cant+tilt roll so the pantograph
 * collector pan stays strictly horizontal and centered over the catenary wire even while the carbody tilts.
 */
public final class BogeyPantographVisual extends AbstractBlockEntityVisual<BogeyPantographBlockEntity>
        implements SimpleDynamicVisual {

    private final TransformedInstance baseFrame;
    private final TransformedInstance lowerArm;
    private final TransformedInstance upperArm;
    private final TransformedInstance collectorPan;

    public BogeyPantographVisual(VisualizationContext ctx, BogeyPantographBlockEntity blockEntity, float partialTick) {
        super(ctx, blockEntity, partialTick);
        this.baseFrame = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.block(Blocks.IRON_TRAPDOOR.defaultBlockState()))
                .createInstance();
        this.lowerArm = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.block(Blocks.LIGHTNING_ROD.defaultBlockState()))
                .createInstance();
        this.upperArm = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.block(Blocks.LIGHTNING_ROD.defaultBlockState()))
                .createInstance();
        this.collectorPan = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.block(Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE.defaultBlockState()))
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
                // Guarantees q_render * q_counter = (q_roll * q_base) * (q_base^-1 * q_roll^-1 * q_base) = q_base (horizontal!)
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

        Direction facing = blockState.hasProperty(BogeyPantographBlock.FACING)
                ? blockState.getValue(BogeyPantographBlock.FACING)
                : Direction.NORTH;
        float yawRad = (float) Math.toRadians(-facing.toYRot());
        float panHeight = raised ? 1.45f : 0.35f;

        float bx = getVisualPosition().getX();
        float by = getVisualPosition().getY();
        float bz = getVisualPosition().getZ();

        // Roof insulator base rotates with carbody roof
        baseFrame.setIdentityTransform()
                .translate(bx, by, bz)
                .center()
                .rotateY(yawRad)
                .scale(0.85f, 0.25f, 0.85f)
                .uncenter()
                .setChanged();

        // Lower & upper articulated arms + collector pan counter-rotate to stay strictly horizontal & centered
        lowerArm.setIdentityTransform()
                .translate(bx + lateralCenterFixX * 0.4f, by + liftCompY * 0.4f, bz + lateralCenterFixZ * 0.4f)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, panHeight * 0.28f - 0.35f, -0.15f)
                .rotateX(raised ? 0.55f : 1.25f)
                .scale(0.35f, raised ? 0.85f : 0.45f, 0.35f)
                .uncenter()
                .setChanged();

        upperArm.setIdentityTransform()
                .translate(bx + lateralCenterFixX * 0.75f, by + liftCompY * 0.75f, bz + lateralCenterFixZ * 0.75f)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, panHeight * 0.68f - 0.25f, 0.12f)
                .rotateX(raised ? -0.55f : -1.25f)
                .scale(0.32f, raised ? 0.85f : 0.45f, 0.32f)
                .uncenter()
                .setChanged();

        collectorPan.setIdentityTransform()
                .translate(bx + lateralCenterFixX, by + panHeight + liftCompY, bz + lateralCenterFixZ)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .scale(1.65f, 0.22f, 0.42f)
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
