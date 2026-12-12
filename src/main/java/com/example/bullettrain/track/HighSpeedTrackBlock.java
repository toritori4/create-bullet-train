package com.example.bullettrain.track;

import com.example.bullettrain.registry.ModBlockEntities;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * High-Speed Slab Track block extending Create's {@link TrackBlock} (Spec v1.2 §4.2, Phase 1 Stage 1B §4.1).
 *
 * <ul>
 *   <li>Uses {@link ModTrackMaterials#HIGH_SPEED_SLAB} (0.05 Ohm slab return resistance vs 0.85 Ohm standard).</li>
 *   <li>Wrench right-click ({@link #onWrenched}) opens {@code CantConfigScreen} on client without mutating
 *       {@link BlockState}; Shift+Wrench ({@link #onSneakWrenched}) delegates to Create's standard track removal.</li>
 *   <li>Uses {@link RenderShape#ENTITYBLOCK_ANIMATED} when {@code HAS_BE == true} (curve endpoints &amp; canted
 *       junctions) so Flywheel {@code HighSpeedTrackVisual} renders tilted junction ties, rails, and wedge
 *       foundation skirts cleanly with zero Z-fighting and zero BlockState writes during motion.</li>
 *   <li>Triggers 1-hop cant boundary recalculation on server placement/removal.</li>
 * </ul>
 */
public class HighSpeedTrackBlock extends TrackBlock {

    public HighSpeedTrackBlock(Properties properties) {
        super(properties, ModTrackMaterials.HIGH_SPEED_SLAB);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        if (!state.getValue(HAS_BE)) {
            return null;
        }
        return ModBlockEntities.HIGH_SPEED_TRACK.get().create(pos, state);
    }

    @Override
    public BlockEntityType<? extends TrackBlockEntity> getBlockEntityType() {
        return ModBlockEntities.HIGH_SPEED_TRACK.get();
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return state.getValue(HAS_BE) ? RenderShape.ENTITYBLOCK_ANIMATED : RenderShape.MODEL;
    }

    @Override
    public InteractionResult onWrenched(BlockState state, UseOnContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        if (level.isClientSide) {
            ClientTrackUiHook.openCantConfig(level, pos, null);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResult onSneakWrenched(BlockState state, UseOnContext context) {
        return super.onSneakWrenched(state, context);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (level instanceof ServerLevel serverLevel && !oldState.is(this)) {
            // Defer 1-hop recalculation to next tick after TrackPropagator finishes updating TrackGraph
            serverLevel.getServer().execute(() -> {
                if (serverLevel.isLoaded(pos)) {
                    HighSpeedTrackSavedData.get(serverLevel).recalculateAroundPos(serverLevel, pos);
                }
            });
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        super.onRemove(state, level, pos, newState, isMoving);
        if (level instanceof ServerLevel serverLevel && !newState.is(this)) {
            serverLevel.getServer().execute(() -> {
                if (serverLevel.isLoaded(pos)) {
                    HighSpeedTrackSavedData.get(serverLevel).recalculateAroundPos(serverLevel, pos);
                }
            });
        }
    }
}
