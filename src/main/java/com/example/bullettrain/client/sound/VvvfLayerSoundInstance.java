package com.example.bullettrain.client.sound;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import org.joml.Vector3d;

/**
 * Single looping OpenAL layer bound to a {@link ClientSubLevel} via {@code sub.renderPose()}
 * (Phase 2 Probe Report §3.3; Phase 3 Stage 3A §1.4 3D {@code motorLocalOffset} spatial tracking).
 *
 * <p>Always returns {@code true} from {@link #canStartSilent()} so {@code SoundEngine#play} never discards
 * quiet layers during coasting, CEE disconnect, or standstill; volume, pitch, and 3D coordinates update
 * dynamically every client tick without restarting OpenAL channels.
 */
public final class VvvfLayerSoundInstance extends AbstractTickableSoundInstance {

    private final UUID subLevelId;
    private final boolean useLocalOffset;
    private float localOffsetX;
    private float localOffsetY;
    private float localOffsetZ;
    private float targetVolume;
    private float targetPitch = 1.0f;
    private boolean shutdownRequested;

    public VvvfLayerSoundInstance(SoundEvent soundEvent, UUID subLevelId, double initX, double initY, double initZ) {
        this(soundEvent, subLevelId, initX, initY, initZ, false, 0.0f, 0.0f, 0.0f);
    }

    public VvvfLayerSoundInstance(
            SoundEvent soundEvent,
            UUID subLevelId,
            double initX,
            double initY,
            double initZ,
            boolean useLocalOffset,
            float localOffsetX,
            float localOffsetY,
            float localOffsetZ
    ) {
        super(soundEvent, SoundSource.NEUTRAL, SoundInstance.createUnseededRandom());
        this.subLevelId = subLevelId;
        this.useLocalOffset = useLocalOffset;
        this.localOffsetX = localOffsetX;
        this.localOffsetY = localOffsetY;
        this.localOffsetZ = localOffsetZ;
        this.looping = true;
        this.delay = 0;
        this.attenuation = Attenuation.LINEAR;
        this.volume = 0.0f;
        this.pitch = 1.0f;
        this.x = initX;
        this.y = initY;
        this.z = initZ;
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }

    public void updateLocalOffset(float ox, float oy, float oz) {
        this.localOffsetX = ox;
        this.localOffsetY = oy;
        this.localOffsetZ = oz;
    }

    public void updateTargets(float volume, float pitch) {
        this.targetVolume = Mth.clamp(volume, 0.0f, 1.0f);
        this.targetPitch = Mth.clamp(pitch, 0.55f, 1.95f);
    }

    public void requestStop() {
        this.shutdownRequested = true;
        this.stop();
    }

    @Override
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (shutdownRequested || mc.level == null) {
            stop();
            return;
        }
        SubLevelContainer container = SubLevelContainer.getContainer(mc.level);
        SubLevel sub = container != null ? container.getSubLevel(subLevelId) : null;
        if (!(sub instanceof ClientSubLevel csl) || csl.isRemoved()) {
            stop();
            return;
        }
        var pose = csl.renderPose();
        var pos = pose.position();
        if (useLocalOffset) {
            Vector3d worldOff = pose.orientation().transform(new Vector3d(localOffsetX, localOffsetY, localOffsetZ));
            this.x = pos.x() + worldOff.x;
            this.y = pos.y() + worldOff.y;
            this.z = pos.z() + worldOff.z;
        } else {
            this.x = pos.x();
            this.y = pos.y();
            this.z = pos.z();
        }
        this.volume = this.targetVolume;
        this.pitch = this.targetPitch;
    }
}
