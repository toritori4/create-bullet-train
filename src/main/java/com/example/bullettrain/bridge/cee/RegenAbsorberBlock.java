package com.example.bullettrain.bridge.cee;

import com.example.bullettrain.registry.ModCeeDevices;
import com.george_vi.electroenergetics.devices.device.SimulatedDeviceType;
import com.george_vi.electroenergetics.foundation.base.SimpleElectricalDeviceBlock;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Trackside / substation {@code 1×1×1} Regenerative Energy Absorber block ({@code bullet_train:regen_absorber}).
 *
 * <p>Exposes 2 standard CEE wire terminals:
 * <ul>
 *   <li>Terminal {@code 0} (HV Bus / Catenary feeder connection): top-west insulator post</li>
 *   <li>Terminal {@code 1} (Ground / Return connection): top-east insulator post</li>
 * </ul>
 * Never mutates {@link BlockState} during electrical operation.
 */
public class RegenAbsorberBlock extends SimpleElectricalDeviceBlock<RegenAbsorberDevice> {

    private static final Vec3 NODE_0_HV = new Vec3(0.25, 0.95, 0.5);
    private static final Vec3 NODE_1_GND = new Vec3(0.75, 0.95, 0.5);
    private static final Map<Integer, Vec3> NODE_POSITIONS = Map.of(
            0, NODE_0_HV,
            1, NODE_1_GND
    );

    public RegenAbsorberBlock(Properties properties) {
        super(properties);
    }

    @Override
    public SimulatedDeviceType<RegenAbsorberDevice> getDevice() {
        return ModCeeDevices.REGEN_ABSORBER.get();
    }

    @Override
    public Map<Integer, Vec3> getNodePositions(Level level, BlockPos pos, BlockState state) {
        return NODE_POSITIONS;
    }

    @Override
    public Vec3 getNodePosition(Level level, BlockPos pos, BlockState state, int id) {
        return id == 1 ? NODE_1_GND : NODE_0_HV;
    }

    @Override
    public MutableComponent getNodeLabel(Level level, BlockPos pos, BlockState state, int id) {
        return Component.literal(id == 0 ? "HV Bus (+)" : "Ground (GND)");
    }
}
