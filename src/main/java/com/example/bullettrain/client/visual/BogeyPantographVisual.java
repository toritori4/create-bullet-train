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
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;

/**
 * Flywheel {@link SimpleDynamicVisual} for {@link PantographBlockEntity} / {@link BogeyPantographBlockEntity}
 * (Spec v1.2 §4.3; Stage 3D-1 single-arm articulated 2-link IK, smooth folding, catenary height tracking,
 * and carbody counter-roll horizontal stabilization).
 *
 * <p>Respects BOTH consist-wide extension (from {@link ClientCarriageVisualCache}) AND each individual
 * {@link PantographBlockEntity#isManualRaised()} flag so right-clicking a single pantograph on a multi-panto
 * car or in the Overworld smoothly folds/unfolds only that individual block without any {@code BlockState} writes.
 */
public final class BogeyPantographVisual<T extends PantographBlockEntity> extends AbstractBlockEntityVisual<T>
        implements SimpleDynamicVisual {

    private static final float EXTENSION_RATE_PER_SEC = 0.85f;      // ~1.18s full stroke (matches server 24t = 1.2s)
    private static final float WIRE_HEIGHT_TRACK_RATE = 4.5f;       // blocks/sec smooth wire height tracking
    private static final float WIRE_HOLD_BEFORE_DRIFT_SEC = 1.0f;   // hold height across air sections

    private final TransformedInstance baseFrame;
    private final TransformedInstance lowerArm;
    private final TransformedInstance upperArm;
    private final TransformedInstance collectorPan;

    private float localExtension;
    private float smoothedContactTopY = PantographKinematics.DEFAULT_RAISED_CONTACT_TOP_Y;
    private float lastValidContactTopY = PantographKinematics.DEFAULT_RAISED_CONTACT_TOP_Y;
    private float noWireHoldSec;
    private long lastFrameNanos;

    public BogeyPantographVisual(VisualizationContext ctx, T blockEntity, float partialTick) {
        super(ctx, blockEntity, partialTick);
        this.localExtension = blockEntity.isManualRaised() ? 1.0f : 0.0f;
        this.lastFrameNanos = System.nanoTime();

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
        long nowNanos = System.nanoTime();
        float dtSec = Mth.clamp((nowNanos - lastFrameNanos) * 1.0e-9f, 0.0f, 0.1f);
        lastFrameNanos = nowNanos;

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

        boolean individualRaised = this.blockEntity.isManualRaised();
        float targetExtension;

        if (clientSub != null) {
            ClientCarriageVisualCache.CarriageVisualState vis = ClientCarriageVisualCache.get(clientSub.getUniqueId());
            if (!individualRaised) {
                targetExtension = 0.0f;
            } else if (vis != null) {
                targetExtension = vis.interpolatedPantoExtension(partialTick);
            } else {
                targetExtension = 1.0f;
            }

            // Smooth catenary wire height tracking per individual pantograph block position
            if (vis != null) {
                float wireWorldY = vis.interpolatedPantoWireWorldY(partialTick);
                if (Float.isFinite(wireWorldY)) {
                    Vec3 baseWorld = clientSub.logicalPose().transformPosition(
                            new Vec3(this.pos.getX() + 0.5, this.pos.getY(), this.pos.getZ() + 0.5)
                    );
                    float measuredTopY = Mth.clamp(
                            wireWorldY - (float) baseWorld.y,
                            PantographKinematics.MIN_CONTACT_TOP_Y,
                            PantographKinematics.MAX_CONTACT_TOP_Y
                    );
                    lastValidContactTopY = measuredTopY;
                    noWireHoldSec = 0.0f;
                    smoothedContactTopY = moveToward(smoothedContactTopY, measuredTopY, WIRE_HEIGHT_TRACK_RATE * dtSec);
                } else {
                    noWireHoldSec += dtSec;
                    if (noWireHoldSec > WIRE_HOLD_BEFORE_DRIFT_SEC) {
                        smoothedContactTopY = moveToward(
                                smoothedContactTopY,
                                PantographKinematics.DEFAULT_RAISED_CONTACT_TOP_Y,
                                1.5f * dtSec
                        );
                    } else {
                        smoothedContactTopY = moveToward(
                                smoothedContactTopY,
                                lastValidContactTopY,
                                WIRE_HEIGHT_TRACK_RATE * dtSec
                        );
                    }
                }
            }

            ClientVisualRollTracker.AppliedRoll applied = ClientVisualRollTracker.get(clientSub.getUniqueId());
            if (applied != null && Math.abs(applied.totalRollRad) > 1.0e-5f) {
                // Local counter-rotation: q_counter = q_base^-1 * q_roll^-1 * q_base
                // Guarantees q_render * q_counter = q_base (strictly horizontal!)
                Quaterniond qBaseInv = new Quaterniond(applied.baseOrientation).conjugate();
                Quaterniond qRollInv = new Quaterniond(applied.worldRoll).conjugate();
                Quaterniond qCounter = new Quaterniond(qBaseInv).mul(qRollInv).mul(applied.baseOrientation);
                counterRoll.set((float) qCounter.x, (float) qCounter.y, (float) qCounter.z, (float) qCounter.w);

                // Keep collector head aligned horizontally with track centerline using exact height above rail-head pivot
                double roofHeight = applied.hasPivotLocal
                        ? Math.max(0.5, (this.pos.getY() + 0.5) - applied.pivotLocal.y)
                        : 3.2;
                double worldRightX = -applied.worldFwdZ;
                double worldRightZ = applied.worldFwdX;
                double shiftMag = -roofHeight * Math.sin(applied.totalRollRad);
                double worldDy = roofHeight * (1.0 - Math.cos(applied.totalRollRad)) - applied.innerRailLift;
                var localShift = new org.joml.Vector3d(worldRightX * shiftMag, worldDy, worldRightZ * shiftMag);
                // Convert world displacement into the currently rolled sublevel local frame (q_render^-1 = q_base^-1 * q_roll^-1)
                qRollInv.transform(localShift);
                qBaseInv.transform(localShift);
                lateralCenterFixX = (float) localShift.x;
                liftCompY = (float) localShift.y;
                lateralCenterFixZ = (float) localShift.z;
            }
        } else {
            // Standalone Overworld placement: individual right-click smoothly animates fold/unfold
            targetExtension = individualRaised ? 1.0f : 0.0f;
            smoothedContactTopY = PantographKinematics.DEFAULT_RAISED_CONTACT_TOP_Y;
        }

        localExtension = moveToward(localExtension, targetExtension, EXTENSION_RATE_PER_SEC * dtSec);

        PantographKinematics.Pose ik = PantographKinematics.solve(localExtension, smoothedContactTopY);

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

        // Shared counter-rolled linkage origin so P0, P1, and P2 remain watertight (0 px gap) even at 15° roll
        float lx = bx + lateralCenterFixX;
        float ly = by + liftCompY;
        float lz = bz + lateralCenterFixZ;

        // 2. Lower single-arm strut (scaled to L1 = 1.45 b around bottom hinge)
        lowerArm.setIdentityTransform()
                .translate(lx, ly, lz)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, ik.p0Y() - 0.5f, ik.p0Z() - 0.5f)
                .rotateX(ik.lowerRotX())
                .scale(1.0f, PantographKinematics.LOWER_SCALE_Y, 1.0f)
                .translate(-0.5f, -PantographKinematics.LOWER_HINGE_Y, -0.5f)
                .setChanged();

        // 3. Upper twin-tube arm (scaled to L2 = 1.45 b around elbow hinge P1)
        upperArm.setIdentityTransform()
                .translate(lx, ly, lz)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, ik.p1Y() - 0.5f, ik.p1Z() - 0.5f)
                .rotateX(ik.upperRotX())
                .scale(1.0f, PantographKinematics.UPPER_SCALE_Y, 1.0f)
                .translate(-0.5f, -PantographKinematics.UPPER_HINGE_Y, -0.5f)
                .setChanged();

        // 4. Wide twin-strip graphite+copper collector head with swept horns (strictly horizontal at P2!)
        collectorPan.setIdentityTransform()
                .translate(lx, ly, lz)
                .center()
                .rotate(counterRoll)
                .rotateY(yawRad)
                .translate(0.0f, ik.p2Y() - 0.5f, ik.p2Z() - 0.5f)
                .translate(-0.5f, -PantographKinematics.COLLECTOR_WRIST_Y, -0.5f)
                .setChanged();
    }

    private static float moveToward(float current, float target, float maxDelta) {
        float diff = target - current;
        if (Math.abs(diff) <= maxDelta) {
            return target;
        }
        return current + Math.signum(diff) * maxDelta;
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
