package com.example.bullettrain.track;

import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated {@link TrackBlockEntity} subclass for {@link HighSpeedTrackBlock}.
 *
 * <p>Allows registering our own Flywheel {@code HighSpeedTrackVisual} and fallback {@code HighSpeedTrackRenderer}
 * without any Mixin into Create's {@code TrackVisual} / {@code TrackRenderer}, and notifies
 * {@link HighSpeedTrackSavedData} for 1-hop cant boundary recalculation whenever curve connections are added
 * or removed.
 */
public class HighSpeedTrackBlockEntity extends TrackBlockEntity {

    public HighSpeedTrackBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void addConnection(BezierConnection connection) {
        super.addConnection(connection);
        scheduleOneHopRecalc();
    }

    @Override
    public void removeConnection(BlockPos target) {
        super.removeConnection(target);
        scheduleOneHopRecalc();
    }

    private void scheduleOneHopRecalc() {
        if (this.level instanceof ServerLevel serverLevel) {
            BlockPos pos = this.worldPosition;
            serverLevel.getServer().execute(() -> {
                if (serverLevel.isLoaded(pos)) {
                    HighSpeedTrackSavedData.get(serverLevel).recalculateAroundPos(serverLevel, pos);
                }
            });
        }
    }
}
