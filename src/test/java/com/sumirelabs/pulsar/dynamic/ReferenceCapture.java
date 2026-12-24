package com.sumirelabs.pulsar.dynamic;

import java.util.Arrays;

import com.sumirelabs.pulsar.api.RgbStateProperties;
import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.engine.LightInfo;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** {@link DynamicLightGeometry#capture} one cell at a time, asking the chunk for every block: slow, but plainly right. */
final class ReferenceCapture {

    private ReferenceCapture() {}

    static DynamicLightGeometry.Snapshot capture(World world, BlockPos source, int emission, boolean rgb) {
        int radius = DynamicLightField.CAPTURE_RADIUS;
        int side = radius * 2 + 1, size = DynamicLightField.cube(radius);
        short[] costs = new short[size * 6];
        Arrays.fill(costs, (short) 0xFFFF);
        byte[] exits = new byte[size];
        Arrays.fill(exits, (byte) 63);
        var height = WorldUtil.getHeightContext(world);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int index = 0; index < size; index++) {
            int dx = index % side - radius, dz = index / side % side - radius, dy = index / (side * side) - radius;
            if (dx * dx + dy * dy + dz * dz > DynamicLightField.VISUAL_RANGE * DynamicLightField.VISUAL_RANGE)
                continue;
            int x = source.getX() + dx, y = source.getY() + dy, z = source.getZ() + dz;
            var chunk = world.getChunkProvider().getLoadedChunk(x >> 4, z >> 4);
            if (chunk == null || !height.containsBlockY(y))
                continue;
            pos.setPos(x, y, z);
            IBlockState state = chunk.getBlockState(pos), fluid = FluidLightBridge.stateAt(chunk, x, y, z);
            int info = LightInfo.sampleContextual(LightInfo.of(state), state, world, pos, x, y, z);
            int fluidInfo = fluid == null
                ? 0
                : LightInfo.sampleContextual(LightInfo.of(fluid), fluid, world, pos, x, y, z);
            int filter = rgb ? RgbStateProperties.filter(DynamicLightGeometry.properties(world, pos, state)) : 0;
            if (rgb && fluid != null)
                filter = DynamicLightField.merge(filter,
                    RgbStateProperties.filter(DynamicLightGeometry.properties(world, pos, fluid)));
            exits[index] = 0;
            for (int dir = 0; dir < 6; dir++) {
                int scalar = LightInfo.absorption(info, state, dir);
                if (fluid != null)
                    scalar = Math.max(scalar, LightInfo.absorption(fluidInfo, fluid, dir));
                if (scalar >= 15)
                    exits[index] |= (byte) (1 << dir);
                costs[index * 6 + dir] = (short) DynamicLightField.merge(scalar * 0x1111, filter);
            }
        }
        return new DynamicLightGeometry.Snapshot(source.getX(), source.getY(), source.getZ(), radius, emission, costs,
            exits, 0);
    }
    static boolean same(DynamicLightGeometry.Snapshot a, DynamicLightGeometry.Snapshot b) {
        return a.x() == b.x() && a.y() == b.y() && a.z() == b.z() && a.radius() == b.radius()
            && a.emission() == b.emission() && Arrays.equals(a.absorption(), b.absorption())
            && Arrays.equals(a.exits(), b.exits());
    }

}
