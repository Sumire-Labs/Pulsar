package com.sumirelabs.pulsar.dynamic;

import java.util.Arrays;

import com.sumirelabs.pulsar.api.*;
import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.StoredBlockStates;
import com.sumirelabs.pulsar.light.engine.LightInfo;
import com.sumirelabs.pulsar.rgb.RgbLightAccess;
import com.sumirelabs.pulsar.rgb.RgbPaletteOverrides;
import com.sumirelabs.pulsar.rgb.RgbSettings;
import com.sumirelabs.pulsar.util.LoadedChunks;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Samples mod callbacks on the world thread; workers receive only primitive arrays. */
final class DynamicLightGeometry {

    private static final net.minecraft.util.ResourceLocation ARCHITECTURE_SHAPE = new net.minecraft.util.ResourceLocation(
        "architecturecraft", "shape");

    /** {@code sample} is the {@link Sampler#sample} the arrays belong to. */
    record Snapshot(int x, int y, int z, int radius, int emission, short[] absorption, byte[] exits, long sample) {

        DynamicLightField propagate() {
            return DynamicLightField.propagate(x, y, z, radius, emission, absorption, exits);
        }
        /** {@link #propagate} for a light some client will receive: its packet is compressed here too. */
        DynamicLightField propagateForClients() {
            var field = propagate();
            field.compressed();
            return field;
        }

    }
    static int properties(World world, BlockPos pos, IBlockState state) {
        int properties = RgbStateProperties.of(state);
        if ((properties & RgbStateProperties.DYNAMIC_SOURCE) != 0) {
            int color = ((PositionalColoredLightSource) state.getBlock()).getColoredLightEmission(world, pos, state);
            if (color < 0 || color > 0xFFF)
                throw new IllegalArgumentException("Invalid contextual emission");
            properties = properties & ~0xFFF | color & 0xFFF;
        }
        if ((properties & RgbStateProperties.DYNAMIC_FILTER) != 0) {
            int transmittance = ((PositionalColoredTranslucency) state.getBlock()).getColoredTransmittance(world, pos,
                state);
            if (transmittance < 0 || transmittance > 0xFFF)
                throw new IllegalArgumentException("Invalid contextual transmittance");
            properties = properties & ~(0xFFF << 12) | (0xFFF ^ (transmittance & 0xFFF)) << 12;
        }
        return properties;
    }
    static int itemEmission(World world, BlockPos pos, ItemStack stack, boolean rgb) {
        try {
            return heldState(world, pos, stack, rgb);
        } catch (RuntimeException unsupported) {
            return 0;
        }
    }
    /** Whether an item has a light at all to look up: only blocks and lava buckets do. */
    static boolean mayEmit(ItemStack stack) {
        return !stack.isEmpty()
            && (stack.getItem() instanceof ItemBlock || stack.getItem() == net.minecraft.init.Items.LAVA_BUCKET);
    }
    private static int heldState(World world, BlockPos pos, ItemStack stack, boolean rgb) {
        if (!mayEmit(stack))
            return 0;
        IBlockState state = stack.getItem() instanceof ItemBlock item
            ? item.getBlock().getStateFromMeta(item.getMetadata(stack.getMetadata()))
            : Blocks.LAVA.getDefaultState();
        var options = com.sumirelabs.pulsar.config.PulsarConfig.dynamicLights;
        if (options.extinguishTorchesInWater && (state.getBlock() instanceof net.minecraft.block.BlockTorch
            || options.waterSensitiveItems.length > 0 && java.util.Arrays.asList(options.waterSensitiveItems)
                .contains(String.valueOf(stack.getItem().getRegistryName())))
            && world.getBlockState(pos).getMaterial() == net.minecraft.block.material.Material.WATER)
            return 0;
        if (rgb && ARCHITECTURE_SHAPE.equals(state.getBlock().getRegistryName())
            && (RgbStateProperties.of(state) & RgbStateProperties.DYNAMIC_SOURCE) != 0)
            return shapeItemEmission(stack, state);
        return stateEmission(world, pos, state, rgb);
    }

    private static int shapeItemEmission(ItemStack stack, IBlockState state) {
        // Renovated stores LIGHT in damage and the base material in the stack.
        // Secondary glazing belongs to the placed tile, not the picked-up shape.
        int level = state.getLightValue();
        if (level == 0)
            return 0;
        int hue = 0xFFF;
        var tag = stack.getTagCompound();
        if (tag != null && tag.hasKey("BaseName", 8)) {
            Block material = Block.getBlockFromName(tag.getString("BaseName"));
            if (material != null && material != Blocks.AIR)
                hue = RgbStateProperties
                    .color(RgbStateProperties.of(material.getStateFromMeta(tag.getInteger("BaseData"))));
        }
        // Match Renovated's placed source, which rounds each channel down.
        return level << 12 | ((hue >> 8) * level / 15) << 8 | ((hue >> 4 & 15) * level / 15) << 4
            | (hue & 15) * level / 15;
    }
    static int fireEmission(World world, BlockPos pos, boolean rgb) {
        return stateEmission(world, pos, net.minecraft.init.Blocks.FIRE.getDefaultState(), rgb);
    }
    static int stateEmission(World world, BlockPos pos, IBlockState state, boolean rgb) {
        int scalar = Math.max(0, Math.min(15, state.getLightValue(world, pos)));
        int color = rgb
            ? RgbLightAccess.effectiveEmission(properties(world, pos, state), scalar,
                RgbSettings.projectsGameplayLight())
            : scalar * 0x111;
        return color | scalar << 12;
    }
    static Snapshot capture(World world, BlockPos source, int emission, boolean rgb) {
        return new Sampler().capture(world, source, emission, rgb);
    }

    /**
     * Reads the blocks around lights. Most lights stand still among blocks that do not change, which {@link #glance}
     * and {@link #sample} find out for less than a {@link #capture} takes. For one thread only.
     */
    static final class Sampler {

        private static final int RADIUS = DynamicLightField.CAPTURE_RADIUS, SIDE = RADIUS * 2 + 1;
        /** Cells along each axis that a light can reach; the outermost of the {@link #RADIUS} stay closed. */
        private static final int REACH = (int) DynamicLightField.VISUAL_RANGE;
        /** The same along x for every z and y; negative where the light reaches none. */
        private static final byte[] ROWS = new byte[SIDE * SIDE];
        static {
            for (int dy = -RADIUS; dy <= RADIUS; dy++)
                for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                    double rest = DynamicLightField.VISUAL_RANGE * DynamicLightField.VISUAL_RANGE - dy * dy - dz * dz;
                    ROWS[dz + RADIUS + SIDE * (dy + RADIUS)] = (byte) (rest < 0 ? -1 : Math.sqrt(rest));
                }
        }
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private World world;
        private boolean rgb;
        private int x, y, z;
        /** Filled while capturing; null while only the {@link #key} is wanted. */
        private short[] costs;
        private byte[] exits;
        // Losses of the cell looked up last. Neighboring blocks are mostly the same, so they go to whole runs of cells.
        private IBlockState state, fluid;
        private final short[] faces = new short[6];
        private byte closed;
        private boolean uniform, repeats, positional;
        private long losses, key;
        /** The run of cells written last: its losses, and the cell after it. */
        private long lastLosses;
        private int lastEnd;

        /**
         * A hash of a light and the block data around it as the chunks store it. While it stays the same, so does the
         * {@link #sample}, unless that was {@link #positional}. 0 when the light may depend on more than this data.
         */
        long glance(World world, BlockPos source, int emission, boolean rgb) {
            var height = WorldUtil.getHeightContext(world);
            int minY = Math.max(source.getY() - REACH, height.getMinBlockY());
            int maxY = Math.min(source.getY() + REACH, height.getMaxBlockY());
            long hash = mix(start(source, emission), rgb ? RgbPaletteOverrides.current().generation : 0);
            for (int cz = (source.getZ() - REACH) >> 4; cz <= (source.getZ() + REACH) >> 4; cz++)
                for (int cx = (source.getX() - REACH) >> 4; cx <= (source.getX() + REACH) >> 4; cx++) {
                    var chunk = LoadedChunks.peek(world, cx, cz);
                    if (chunk == null) {
                        hash = mix(hash, 1);
                        continue;
                    }
                    if (FluidLightBridge.mayHaveFluidStates(FluidLightBridge.capabilityOf(chunk), minY >> 4,
                        maxY >> 4))
                        return 0;
                    var sections = chunk.getBlockStorageArray();
                    for (int y = minY, next; y <= maxY; y = next) {
                        next = Math.min(y | 15, maxY) + 1;
                        int storage = height.getStorageIndex(y >> 4);
                        ExtendedBlockStorage section = storage < sections.length ? sections[storage] : null;
                        if (section == null) {
                            hash = mix(hash, 2);
                            continue;
                        }
                        if (section.getClass() != ExtendedBlockStorage.class
                            || !(section.getData() instanceof StoredBlockStates stored))
                            return 0;
                        long[] words = stored.pulsar$words();
                        if (words == null)
                            return 0;
                        hash = mix(hash, System.identityHashCode(stored.pulsar$palette()));
                        int layer = words.length >> 4;
                        for (int i = (y & 15) * layer, end = (next - 1 & 15) * layer + layer; i < end; i++)
                            hash = mix(hash, words[i]);
                    }
                }
            return hash;
        }
        /** Whether a block in the last sample let light through depending on its position. */
        boolean positional() {
            return positional;
        }
        /** Reads the surroundings of a light into arrays for the worker. */
        Snapshot capture(World world, BlockPos source, int emission, boolean rgb) {
            int size = DynamicLightField.cube(RADIUS);
            var costs = this.costs = new short[size * 6];
            var exits = this.exits = new byte[size];
            Arrays.fill(costs, (short) 0xFFFF);
            Arrays.fill(exits, (byte) 63);
            try {
                long sample = sample(world, source, emission, rgb);
                return new Snapshot(x, y, z, RADIUS, emission, costs, exits, sample);
            } finally {
                this.costs = null;
                this.exits = null;
            }
        }
        /**
         * Reads the surroundings of a light. The result is a hash of everything its field is computed from, so two
         * samples with the same result have the same field. Blocks that light passes alike do not change it.
         */
        long sample(World world, BlockPos source, int emission, boolean rgb) {
            this.world = world;
            this.rgb = rgb;
            x = source.getX();
            y = source.getY();
            z = source.getZ();
            positional = false;
            repeats = false; // Palettes may have changed since the last light.
            lastEnd = -1;
            key = start(source, emission);
            var height = WorldUtil.getHeightContext(world);
            int minChunkX = (x - REACH) >> 4, minChunkZ = (z - REACH) >> 4;
            int width = ((x + REACH) >> 4) - minChunkX + 1, depth = ((z + REACH) >> 4) - minChunkZ + 1;
            int minSection = Math.max((y - REACH) >> 4, height.getMinSection());
            int maxSection = Math.min((y + REACH) >> 4, height.getMaxSection());
            var chunks = new Chunk[width * depth];
            var fluids = new boolean[chunks.length];
            for (int i = 0; i < chunks.length; i++) {
                var chunk = LoadedChunks.peek(world, minChunkX + i % width, minChunkZ + i / width);
                chunks[i] = chunk;
                fluids[i] = FluidLightBridge.mayHaveFluidStates(FluidLightBridge.capabilityOf(chunk), minSection,
                    maxSection);
            }
            int row = 0;
            for (int wy = y - RADIUS; wy <= y + RADIUS; wy++) {
                int storage = height.containsBlockY(wy) ? height.getStorageIndex(wy >> 4) : -1;
                for (int wz = z - RADIUS; wz <= z + RADIUS; wz++, row++) {
                    int reach = ROWS[row], offset = row * SIDE + RADIUS - x;
                    for (int wx = x - reach, end; wx <= x + reach; wx = end) {
                        end = Math.min(x + reach, wx | 15) + 1;
                        int at = (wx >> 4) - minChunkX + width * ((wz >> 4) - minChunkZ);
                        // Server providers return null for unloaded chunks. EmptyChunk is client-only.
                        if (storage >= 0 && chunks[at] != null)
                            read(chunks[at], storage, fluids[at], wx, end, wy, wz, offset);
                        else {
                            close();
                            write(offset + wx, offset + end);
                        }
                    }
                }
            }
            return key;
        }
        /** Samples the cells from {@code wx} up to {@code end}, all in one chunk section. */
        private void read(Chunk chunk, int storage, boolean fluids, int wx, int end, int wy, int wz, int offset) {
            var sections = chunk.getBlockStorageArray();
            ExtendedBlockStorage section = storage < sections.length ? sections[storage] : null;
            int from = wx;
            for (; wx < end; wx++) {
                IBlockState block = section == null
                    ? Blocks.AIR.getDefaultState()
                    : section.get(wx & 15, wy & 15, wz & 15);
                IBlockState stored = fluids ? FluidLightBridge.stateAt(chunk, wx, wy, wz) : null;
                if (repeats && block == state && stored == fluid)
                    continue;
                write(offset + from, offset + wx);
                from = wx;
                boolean unloading = chunk.unloadQueued;
                try {
                    look(block, stored, wx, wy, wz);
                } finally {
                    LoadedChunks.restoreUnload(chunk, unloading);
                }
            }
            write(offset + from, offset + end);
        }
        /** Works out the losses of one cell. */
        private void look(IBlockState state, IBlockState fluid, int wx, int wy, int wz) {
            this.state = state;
            this.fluid = fluid;
            int info = LightInfo.of(state), fluidInfo = fluid == null ? 0 : LightInfo.of(fluid);
            int properties = rgb ? RgbStateProperties.of(state) : 0;
            int fluidProperties = rgb && fluid != null ? RgbStateProperties.of(fluid) : 0;
            // Blocks whose light depends on their position answer for one cell only.
            repeats = !LightInfo.hasContextualValues(info | fluidInfo)
                && ((properties | fluidProperties) & RgbStateProperties.DYNAMIC) == 0;
            if (!repeats) {
                positional = true;
                pos.setPos(wx, wy, wz);
                info = LightInfo.sampleContextual(info, state, world, pos, wx, wy, wz);
                if (fluid != null)
                    fluidInfo = LightInfo.sampleContextual(fluidInfo, fluid, world, pos, wx, wy, wz);
                if (rgb) {
                    properties = properties(world, pos, state);
                    if (fluid != null)
                        fluidProperties = properties(world, pos, fluid);
                }
            }
            int filter = RgbStateProperties.filter(properties);
            if (fluidProperties != 0)
                filter = DynamicLightField.merge(filter, RgbStateProperties.filter(fluidProperties));
            closed = 0;
            uniform = true;
            long packed = 0;
            for (int dir = 0; dir < 6; dir++) {
                int scalar = LightInfo.absorption(info, state, dir);
                if (fluid != null)
                    scalar = Math.max(scalar, LightInfo.absorption(fluidInfo, fluid, dir));
                // Closed faces also stop outgoing light from a partially transparent cell.
                if (scalar >= 15)
                    closed |= (byte) (1 << dir);
                faces[dir] = (short) DynamicLightField.merge(scalar * 0x1111, filter);
                uniform &= faces[dir] == faces[0];
                packed = packed << 16 | faces[dir] & 0xFFFF;
                if (dir == 3)
                    losses = mix(0, packed);
            }
            losses = mix(losses, packed);
        }
        /** The losses of a cell outside the world or in an unloaded chunk. */
        private void close() {
            repeats = false;
            uniform = true;
            closed = 63;
            faces[0] = (short) 0xFFFF;
            losses = mix(mix(0, -1), -1);
        }
        /** Gives the cells from {@code from} up to {@code to} the losses worked out last. */
        private void write(int from, int to) {
            if (from == to)
                return;
            // Only where the losses change: which blocks cause them must not matter.
            if (from != lastEnd || losses != lastLosses)
                key = mix(mix(key, from), losses);
            lastLosses = losses;
            lastEnd = to;
            if (costs != null && uniform)
                Arrays.fill(costs, from * 6, to * 6, faces[0]);
            else if (costs != null)
                for (int cell = from; cell < to; cell++)
                    for (int dir = 0; dir < 6; dir++)
                        costs[cell * 6 + dir] = faces[dir];
            if (exits != null)
                Arrays.fill(exits, from, to, closed);
        }
        private static long start(BlockPos source, int emission) {
            return mix(mix(0, (long) source.getX() << 32 | source.getZ() & 0xFFFFFFFFL),
                (long) source.getY() << 32 | emission);
        }
        private static long mix(long hash, long value) {
            hash = (hash ^ value) * 0x9E3779B97F4A7C15L;
            return hash ^ hash >>> 32;
        }

    }

}
