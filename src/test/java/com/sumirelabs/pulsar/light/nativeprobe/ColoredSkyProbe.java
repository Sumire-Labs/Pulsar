/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.util.*;

import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.api.BlockLightFilters;
import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.ChunkTasks;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;
import com.sumirelabs.pulsar.light.engine.RgbSkyEngine;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.rgb.RgbChunk;
import com.sumirelabs.pulsar.rgb.RgbSettings;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.BlockSlab;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.fml.common.Loader;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Puts up and takes down buildings near stained glass, also while earlier changes still wait for their light. In the
 * end, the sky light has to be the same in every color as if all of it was new.
 */
public final class ColoredSkyProbe {

    static {
        Bootstrap.register();
    }
    private static final WorldHeightContext HEIGHT = WorldHeightContext.VANILLA;
    /** The chunks with buildings, and those around them: glass two chunks away still colors the light of a chunk. */
    private static final int CHUNKS = 3, RING = 2, SPAN = CHUNKS * 16, TOP = 176;
    private static final IBlockState AIR = Blocks.AIR.getDefaultState(), STONE = Blocks.STONE.getDefaultState();
    private static final IBlockState[] KINDS = {STONE, STONE, STONE, STONE, Blocks.GLASS.getDefaultState(),
        Blocks.WATER.getDefaultState(), Blocks.LEAVES.getDefaultState(),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.BOTTOM)};

    private static final class ColoredWorld extends WorldServer implements ExtendedWorld {

        private Map<Long, Chunk> chunks;
        private ColoredWorld() {
            super(null, null, null, 0, null);
        }
        @Override
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return chunks.get(CoordinateUtils.getChunkKey(x, z));
        }
        @Override
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return false;
        }
        @Override
        public void pulsar$flushLightUpdates() {}

    }
    /** Whether there is only the light without color, as in SCALAR mode. */
    private static boolean scalar;
    private final Random random;
    private final ColoredWorld world = world(), fresh = world();
    private final RgbSkyEngine engine = new RgbSkyEngine(world, HEIGHT);
    /** Changed blocks by chunk whose light has not been updated yet. */
    private final Map<Long, IntSet> changes = new LinkedHashMap<>();
    private final List<int[]> built = new ArrayList<>();
    /** Light below the world is not kept up to date, so nothing is built near it unless there is ground. */
    private final int lowest;

    /** @param glass whether some red glass is there all the time, or only comes and goes with the buildings */
    private ColoredSkyProbe(long seed, boolean glass) throws Exception {
        random = new Random(seed * 0x9E3779B97F4A7C15L);
        boolean ground = random.nextInt(4) != 0;
        lowest = ground ? 1 : 32;
        for (int z = -RING; z < CHUNKS + RING; z++)
            for (int x = -RING; x < CHUNKS + RING; x++) {
                addChunk(world, x, z);
                addChunk(fresh, x, z);
                if (ground)
                    fill(x * 16, 0, z * 16, x * 16 + 15, random.nextInt(24), z * 16 + 15, STONE);
            }
        if (glass)
            set(SPAN / 2, 200, SPAN / 2, Blocks.STAINED_GLASS.getStateFromMeta(14));
        for (int n = random.nextInt(6); n > 0; n--)
            build();
        changes.clear();
        lightAll(world);
    }

    public static void main(String[] args) throws Exception {
        var mods = Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(Loader.instance()) == null)
            mods.set(Loader.instance(), new HashMap<>());
        FaceOcclusion.registerDefaults();
        BlockLightFilters.defaults();
        BlockLightColors.freeze();
        PacketLightProbe.setField(null, RgbMixinSelection.class, "enabled", true);
        int failures = 0;
        for (String name : System.getProperty("pulsar.coloredSky.worlds").split(",")) {
            // <mode>/openRoof or <mode>/<whether the glass stays>/<first seed>[-<last seed>]
            String[] parts = name.split("[/-]");
            scalar = parts[0].equals("SCALAR");
            if (!scalar)
                PacketLightProbe.setField(null, RgbSettings.class, "gameplay",
                    RgbSettings.GameplayLight.valueOf(parts[0]));
            if (parts[1].equals("openRoof")) {
                failures += report(name, new ColoredSkyProbe(0, true).openRoof());
                continue;
            }
            for (int seed = Integer.parseInt(parts[2]); seed <= Integer.parseInt(parts[parts.length - 1]); seed++)
                failures += report(parts[0] + "/" + parts[1] + "/" + seed,
                    new ColoredSkyProbe(seed, Boolean.parseBoolean(parts[1])).run());
        }
        if (failures != 0)
            throw new AssertionError("COLORED_SKY_FAILURES " + failures);
        System.out.println("COLORED_SKY_PASS");
    }

    private static int report(String name, String failure) {
        if (failure == null)
            return 0;
        System.out.println("COLORED_SKY_FAIL " + name + failure);
        return 1;
    }

    private String run() {
        String failure = null;
        for (int round = 0; round < 12 && failure == null; round++) {
            for (int ticks = random.nextInt(3); ticks >= 0; ticks--) {
                for (int n = random.nextInt(3); n >= 0; n--)
                    build();
                light(ticks == 0, true);
            }
            light(true, false);
            failure = compare();
            if (failure != null)
                failure = " round=" + round + failure;
        }
        return failure == null ? takeAllDown() : failure;
    }

    private String takeAllDown() {
        fill(0, lowest, 0, SPAN - 1, TOP, SPAN - 1, AIR);
        light(true, false);
        int kept = kept();
        String failure = compare();
        return failure == null && kept != 0 ? " kept=" + kept : failure;
    }

    /**
     * Makes a hole in a roof under gray glass and closes the roof beside it. The chunk beside it has its light updated
     * first, and must leave the light from the hole to the task that also takes it to the chunks further away.
     */
    private String openRoof() {
        takeAllDown();
        fill(0, 150, 0, SPAN - 1, 150, SPAN - 1, Blocks.STAINED_GLASS.getStateFromMeta(8));
        fill(16, 120, 0, SPAN - 1, 120, SPAN - 1, STONE);
        light(true, false);
        set(24, 120, 24, AIR);
        fill(0, 120, 0, 15, 120, SPAN - 1, STONE);
        long beside = CoordinateUtils.getChunkKey(0, 1);
        light(beside, changes.remove(beside));
        light(true, false);
        return compare();
    }

    private void build() {
        if (!built.isEmpty() && random.nextBoolean()) {
            int[] old = built.remove(random.nextInt(built.size()));
            fill(old[0], old[1], old[2], old[3], old[4], old[5], AIR);
            return;
        }
        int x = random.nextInt(SPAN), y = lowest + random.nextInt(TOP - 39 - lowest), z = random.nextInt(SPAN);
        if (random.nextInt(4) == 0)
            y = Math.max(lowest, y & ~15);
        int x1 = Math.min(SPAN - 1, x + 2 + random.nextInt(30)), y1 = y + random.nextInt(24);
        int z1 = Math.min(SPAN - 1, z + 2 + random.nextInt(30));
        IBlockState kind = kind();
        switch (random.nextInt(8)) {
            case 0, 1 -> fill(x, y, z, x1, y1 = y, z1, kind);
            case 2 -> fill(x, y, z, x1, y1, z1 = z, kind);
            case 3 -> fill(x, y, z, x1, y1, z1, AIR);
            case 4 -> {
                fill(x, y, z, x1, y1, z1, kind);
                fill(x + 1, y + 1, z + 1, x1 - 1, y1 - 1, z1 - 1, AIR);
            }
            case 5 -> {
                for (int n = random.nextInt(400); n >= 0; n--)
                    set(x + random.nextInt(x1 - x + 1), y + random.nextInt(y1 - y + 1), z + random.nextInt(z1 - z + 1),
                        random.nextBoolean() ? AIR : kind());
            }
            default -> {
                // Floors above each other, to be taken out one by one.
                for (int floors = 1 + random.nextInt(4); floors > 0 && y < TOP; floors--) {
                    x = random.nextInt(SPAN / 2);
                    z = random.nextInt(SPAN / 2);
                    floor(x, y, z, x + SPAN / 2 - 1, z + SPAN / 2 - 1);
                    y += 8 + random.nextInt(24);
                    if (random.nextBoolean())
                        y &= ~15;
                }
                return;
            }
        }
        built.add(new int[]{x, y, z, x1, y1, z1});
    }

    private void floor(int x, int y, int z, int x1, int z1) {
        fill(x, y, z, x1, y, z1, kind());
        built.add(new int[]{x, y, z, x1, y, z1});
    }

    private IBlockState kind() {
        int kind = random.nextInt(KINDS.length * 3 / 2);
        return kind < KINDS.length ? KINDS[kind] : Blocks.STAINED_GLASS.getStateFromMeta(random.nextInt(16));
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, IBlockState state) {
        for (int y = y0; y <= y1; y++)
            for (int z = z0; z <= z1; z++)
                for (int x = x0; x <= x1; x++)
                    set(x, y, z, state);
    }

    private void set(int x, int y, int z, IBlockState state) {
        long key = CoordinateUtils.getChunkKey(x >> 4, z >> 4);
        var sections = world.chunks.get(key).getBlockStorageArray();
        if (sections[y >> 4] == null) {
            if (state == AIR)
                return;
            sections[y >> 4] = new ExtendedBlockStorage(y & ~15, true);
        }
        if (sections[y >> 4].get(x & 15, y & 15, z & 15) == state)
            return;
        sections[y >> 4].set(x & 15, y & 15, z & 15, state);
        changes.computeIfAbsent(key, k -> new IntOpenHashSet()).add(x & 15 | (z & 15) << 4 | y << 8);
    }

    /**
     * Lights changed chunks one by one as a worker does, in any order.
     *
     * @param all      whether to light every changed chunk, or to leave some for later
     * @param building whether more is built meanwhile, as the world does not wait for the worker
     */
    private void light(boolean all, boolean building) {
        List<Long> order = new ArrayList<>(changes.keySet());
        Collections.shuffle(order, random);
        for (long key : order) {
            if (!all && random.nextInt(3) == 0)
                continue;
            IntSet positions = changes.remove(key);
            if (building && random.nextInt(8) == 0)
                build();
            light(key, positions);
        }
    }

    private void light(long key, IntSet positions) {
        ChunkTasks task = new ChunkTasks(key);
        task.changedPositions = positions;
        if (!scalar)
            engine.processColors(task);
        if (scalar || engine.requiresScalarLighting())
            engine.blocksChangedInChunk(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key), positions,
                null);
        if (engine.wasQueueOverflowed())
            throw new AssertionError("Too much light at once");
        if (!scalar)
            engine.publishColors();
    }

    private static void lightAll(ColoredWorld world) {
        Map<Long, Chunk> chunks = new LinkedHashMap<>(world.chunks);
        var engine = new RgbSkyEngine(world, HEIGHT);
        if (!scalar)
            engine.relightColors(chunks, chunks, key -> true);
        if (scalar || engine.requiresScalarLighting())
            new ScalarSkyEngine(world, HEIGHT).relightChunks(chunks, chunks, key -> true);
        if (!scalar)
            engine.publishColors();
    }

    /** Describes the cells with other light than in a new world with the same blocks, or null if there are none. */
    private String compare() {
        world.chunks.forEach((key, chunk) -> System.arraycopy(chunk.getBlockStorageArray(), 0,
            fresh.chunks.get(key).getBlockStorageArray(), 0, chunk.getBlockStorageArray().length));
        lightAll(fresh);
        int wrong = 0;
        StringBuilder first = new StringBuilder();
        for (Chunk chunk : world.chunks.values()) {
            Chunk other = fresh.pulsar$getAnyChunkImmediately(chunk.x, chunk.z);
            for (int y = 0; y < 256; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        int level = level(chunk, x, y, z), right = level(other, x, y, z);
                        if (level != right && wrong++ < 6)
                            first.append(String.format(" (%d,%d,%d is=%x right=%x)", chunk.x << 4 | x, y, chunk.z << 4 | z,
                                level, right));
                    }
        }
        return wrong == 0 ? null : " wrong=" + wrong + first;
    }

    /** The sky light without color, then red, green and blue. */
    private static int level(Chunk chunk, int x, int y, int z) {
        int level = ChunkLightHelper.getSkyLight(HEIGHT, ((PulsarChunk) chunk).pulsar$getSkyNibbles(), x, y, z);
        return scalar ? level : level << 12 | ((RgbChunk) chunk).pulsar$getRgbSkySnapshot().get(x, y, z);
    }

    /**
     * How many sections have light of their own without a block around them, or how many chunks still count as colored
     * without glass. Both make later changes slower.
     */
    private int kept() {
        int kept = 0;
        for (int z = 0; z < CHUNKS; z++)
            for (int x = 0; x < CHUNKS; x++) {
                Chunk chunk = world.pulsar$getAnyChunkImmediately(x, z);
                var colors = ((RgbChunk) chunk).pulsar$getRgbSkyStorage();
                if (colors != null && colors.filter >> 8 >= lowest && colors.filter >> 8 <= TOP)
                    kept++;
                SWMRNibbleArray[][] planes = colors != null
                    ? colors.channels
                    : new SWMRNibbleArray[][]{((PulsarChunk) chunk).pulsar$getSkyNibbles()};
                for (int y = 3; y <= 10; y++)
                    for (var plane : planes)
                        if (!plane[HEIGHT.getLightSectionIndex(y)].isNullNibbleVisible())
                            kept++;
            }
        return kept;
    }

    private static void addChunk(ColoredWorld world, int x, int z) {
        Chunk chunk = new Chunk(world, x, z);
        ((PulsarChunk) chunk).pulsar$setLightUsable(true);
        world.chunks.put(CoordinateUtils.getChunkKey(x, z), chunk);
    }

    private static ColoredWorld world() throws Exception {
        ColoredWorld world = PacketLightProbe.world(true, ColoredWorld.class);
        world.chunks = new LinkedHashMap<>();
        return world;
    }

}
