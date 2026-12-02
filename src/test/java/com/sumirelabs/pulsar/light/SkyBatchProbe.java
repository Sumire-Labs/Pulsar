/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.*;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.fml.common.Loader;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/**
 * Incremental skylight after game-like edit batches (falling sand, flowing
 * water, digging) must equal a from-scratch relight of the same blocks.
 */
public final class SkyBatchProbe {

    private static final WorldHeightContext HEIGHT = WorldHeightContext.VANILLA;
    private static final int RADIUS = 2, EDIT_RADIUS = 1, MAX_EDIT_Y = 79;
    private static IBlockState AIR, STONE, DIRT, SAND, WATER;
    private static IBlockState[] WATERS;

    private static final class ProbeWorld extends WorldServer implements ExtendedWorld {

        Map<Long, Chunk> chunks;
        ProbeWorld() {
            super(null, null, null, 0, null);
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return chunks.get(CoordinateUtils.getChunkKey(x, z));
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return false;
        }
        public void pulsar$flushLightUpdates() {}

    }

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        var mods = Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(Loader.instance()) == null)
            mods.set(Loader.instance(), new HashMap<>());
        FaceOcclusion.registerDefaults();
        AIR = Blocks.AIR.getDefaultState();
        STONE = Blocks.STONE.getDefaultState();
        DIRT = Blocks.DIRT.getDefaultState();
        SAND = Blocks.SAND.getDefaultState();
        WATER = Blocks.WATER.getDefaultState();
        WATERS = new IBlockState[]{WATER, Blocks.FLOWING_WATER.getStateFromMeta(8),
            Blocks.FLOWING_WATER.getStateFromMeta(9),
            Blocks.FLOWING_WATER.getStateFromMeta(1), Blocks.WATER.getStateFromMeta(8)};
        int packetFailuresWithoutEdges = 0, packetFailures = 0;
        boolean tunnelStale = packetSeam(0, false) != null;
        for (int seed = 0; seed <= 60; seed++) {
            if (packetSeam(seed, false) != null)
                packetFailuresWithoutEdges++;
            String failure = packetSeam(seed, true);
            if (failure != null) {
                packetFailures++;
                System.out.println("SKY_PACKET_FAIL seed=" + seed + " " + failure);
            }
        }
        // The scenario must actually leave stale seams when the edge pass is skipped.
        System.out.println(packetFailures == 0 && tunnelStale
            ? "SKY_PACKET_PASS staleWithoutEdges=" + packetFailuresWithoutEdges
            : "SKY_PACKET_FAILURES=" + packetFailures + " staleWithoutEdges=" + packetFailuresWithoutEdges);
        int seeds = Integer.getInteger("pulsar.skyBatch.seeds", 40);
        int batches = Integer.getInteger("pulsar.skyBatch.batches", 30);
        int failures = 0;
        for (int seed = 1; seed <= seeds; seed++)
            for (int mode = 0; mode < 2; mode++) {
                String failure = run(seed, batches, mode == 1);
                if (failure != null) {
                    failures++;
                    System.out.println("SKY_BATCH_FAIL seed=" + seed + " batched=" + (mode == 1) + " " + failure);
                }
            }
        System.out.println(failures == 0 ? "SKY_BATCH_PASS seeds=" + seeds : "SKY_BATCH_FAILURES=" + failures);
    }

    private record Edit(int x, int y, int z, IBlockState state) {
    }

    /**
     * A client imports one chunk's light from a server packet whose blocks already include
     * edits, while neighbours keep the light they derived from the old blocks.
     */
    static String packetSeam(int seed, boolean edges) throws Exception {
        ProbeWorld world = world();
        Random random = new Random(seed * 104729L);
        for (int cz = -RADIUS; cz <= RADIUS; cz++)
            for (int cx = -RADIUS; cx <= RADIUS; cx++)
                addChunk(world, cx, cz);
        // Seed 0: a tunnel crossing the z=16 seam, lit only through a shaft the packet caps.
        List<int[]> shafts = seed == 0 ? tunnel(world) : terrain(world, random);
        ScalarSkyEngine engine = new ScalarSkyEngine(world, HEIGHT);
        relight(world, engine);
        int ax = seed == 0 ? 0 : random.nextInt(3) - 1, az = seed == 0 ? 0 : random.nextInt(3) - 1;
        Map<Long, SWMRNibbleArray[]> old = new HashMap<>();
        for (var entry : world.chunks.entrySet())
            old.put(entry.getKey(), copy(((PulsarChunk) entry.getValue()).pulsar$getSkyNibbles()));
        if (seed == 0)
            set(world, 8, 64, 12, STONE);
        int applied = 0;
        for (int round = 0; seed != 0 && round < 80 && applied < 60; round++)
            for (Edit edit : edits(world, random, shafts, 8))
                if (edit.x >> 4 == ax && edit.z >> 4 == az) {
                    set(world, edit.x, edit.y, edit.z, edit.state);
                    applied++;
                }
        relight(world, engine);
        int[] truth = snapshot(world);
        long packetKey = CoordinateUtils.getChunkKey(ax, az);
        for (var entry : world.chunks.entrySet())
            if (entry.getKey() != packetKey)
                ((PulsarChunk) entry.getValue()).pulsar$setSkyNibbles(old.get(entry.getKey()));
        Chunk packet = world.pulsar$getAnyChunkImmediately(ax, az);
        engine.loadInChunk(packet, com.sumirelabs.pulsar.light.engine.PulsarEngine.getEmptySectionsForChunk(packet));
        if (edges) {
            var sections = new IntOpenHashSet();
            for (int s = HEIGHT.getMinLightSection(); s <= HEIGHT.getMaxLightSection(); s++)
                sections.add(s);
            engine.checkChunkEdges(ax, az, sections);
        }
        return describe(world, snapshot(world), truth);
    }

    private static List<int[]> tunnel(ProbeWorld world) {
        int min = -RADIUS * 16, max = RADIUS * 16 + 15;
        for (int x = min; x <= max; x++)
            for (int z = min; z <= max; z++)
                for (int y = 0; y <= 64; y++)
                    set(world, x, y, z, STONE);
        for (int z = 4; z <= 27; z++)
            set(world, 8, 40, z, AIR);
        for (int y = 41; y <= 64; y++)
            set(world, 8, y, 12, AIR);
        return List.of();
    }

    private static SWMRNibbleArray[] copy(SWMRNibbleArray[] nibbles) {
        SWMRNibbleArray[] out = new SWMRNibbleArray[nibbles.length];
        for (int i = 0; i < nibbles.length; i++) {
            SWMRNibbleArray.SaveState state = nibbles[i] == null ? null : nibbles[i].getSaveState();
            out[i] = state == null
                ? new SWMRNibbleArray(null, true)
                : new SWMRNibbleArray(state.data == null ? null : state.data.clone(), state.state);
        }
        return out;
    }

    /** @return null when every batch matched a fresh relight, else a description of the first mismatch. */
    static String run(int seed, int batchCount, boolean batched) throws Exception {
        ProbeWorld world = world();
        Random random = new Random(seed * 7919L);
        for (int cz = -RADIUS; cz <= RADIUS; cz++)
            for (int cx = -RADIUS; cx <= RADIUS; cx++)
                addChunk(world, cx, cz);
        List<int[]> shafts = terrain(world, random);
        ScalarSkyEngine engine = new ScalarSkyEngine(world, HEIGHT);
        relight(world, engine);
        for (int batch = 0; batch < batchCount; batch++) {
            // Several game ticks of edits. Each tick some chunks' queued changes are processed and the
            // rest stay pending into later ticks while more blocks change, as with a budgeted queue.
            List<Edit> edits = new ArrayList<>();
            Map<Long, IntOpenHashSet> pending = new LinkedHashMap<>();
            int ticks = 1 + random.nextInt(6);
            for (int tick = 0; tick < ticks; tick++) {
                List<Edit> group = edits(world, random, shafts, 1 + random.nextInt(batched ? 24 : 3));
                edits.addAll(group);
                for (Edit edit : group) {
                    set(world, edit.x, edit.y, edit.z, edit.state);
                    pending.computeIfAbsent(CoordinateUtils.getChunkKey(edit.x >> 4, edit.z >> 4),
                        k -> new IntOpenHashSet()).add((edit.x & 15) | ((edit.z & 15) << 4) | (edit.y << 8));
                }
                boolean last = tick == ticks - 1;
                List<Long> order = new ArrayList<>(pending.keySet());
                Collections.shuffle(order, random);
                for (long key : order) {
                    if (!last && batched && random.nextBoolean())
                        continue;
                    engine.blocksChangedInChunk(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key),
                        pending.remove(key), null);
                    if (engine.wasQueueOverflowed())
                        return "overflow";
                }
            }
            int[] incremental = snapshot(world);
            relight(world, engine);
            int[] fresh = snapshot(world);
            String diff = describe(world, incremental, fresh);
            if (diff != null)
                return "batch=" + batch + " edits=" + edits + " " + diff;
        }
        return null;
    }

    private static List<int[]> terrain(ProbeWorld world, Random random) {
        int min = -RADIUS * 16, max = RADIUS * 16 + 15;
        int[][] top = new int[max - min + 1][max - min + 1];
        for (int x = min; x <= max; x++)
            for (int z = min; z <= max; z++) {
                int h = 62 + (int) (2 * Math.sin(x * 0.3) + 2 * Math.cos(z * 0.25));
                top[x - min][z - min] = h;
                for (int y = 0; y <= h; y++)
                    set(world, x, y, z, y == h ? SAND : y >= h - 2 ? DIRT : STONE);
            }
        // Caves under the surface, reachable from the sky through narrow shafts.
        int caves = 3 + random.nextInt(4);
        for (int i = 0; i < caves; i++) {
            int cx = -20 + random.nextInt(40), cy = 44 + random.nextInt(12), cz = -20 + random.nextInt(40);
            int r = 2 + random.nextInt(3);
            for (int x = cx - r - 3; x <= cx + r + 3; x++)
                for (int y = cy - r; y <= cy + r; y++)
                    for (int z = cz - r; z <= cz + r; z++)
                        if ((x - cx) * (x - cx) / 2 + (y - cy) * (y - cy) + (z - cz) * (z - cz) <= r * r)
                            set(world, x, y, z, AIR);
        }
        List<int[]> shafts = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int x = -18 + random.nextInt(36), z = -18 + random.nextInt(36);
            int bottom = 40 + random.nextInt(14);
            for (int y = bottom; y <= top[x - min][z - min] + 1; y++)
                set(world, x, y, z, AIR);
            shafts.add(new int[]{x, z, bottom});
        }
        return shafts;
    }

    private static List<Edit> edits(ProbeWorld world, Random random, List<int[]> shafts, int count) {
        List<Edit> edits = new ArrayList<>();
        Set<Long> used = new HashSet<>();
        int limit = EDIT_RADIUS * 16 + 15, low = -EDIT_RADIUS * 16;
        for (int attempt = 0; edits.size() < count && attempt < count * 20; attempt++) {
            int[] shaft = shafts.get(random.nextInt(shafts.size()));
            int x = shaft[0] + random.nextInt(5) - 2, z = shaft[1] + random.nextInt(5) - 2;
            if (x < low || x > limit || z < low || z > limit)
                continue;
            int y = shaft[2] - 4 + random.nextInt(MAX_EDIT_Y - shaft[2] + 4);
            if (y < 1 || y > MAX_EDIT_Y || !used.add(((long) x << 40) ^ ((long) z << 20) ^ y))
                continue;
            IBlockState current = state(world, x, y, z);
            IBlockState next = switch (random.nextInt(5)) {
                case 0, 1 -> current == AIR ? SAND : AIR; // a block falls in or is removed
                case 2 -> current == AIR ? WATERS[random.nextInt(WATERS.length)] : current; // water flows in
                case 3 -> current.getMaterial() == net.minecraft.block.material.Material.WATER
                    ? (random.nextBoolean() ? AIR : WATERS[random.nextInt(WATERS.length)])
                    : current; // water drains or changes level
                default -> current == AIR ? STONE : AIR;
            };
            if (next != current)
                edits.add(new Edit(x, y, z, next));
        }
        return edits;
    }

    private static void relight(ProbeWorld world, ScalarSkyEngine engine) {
        Map<Long, Chunk> all = new LinkedHashMap<>(world.chunks);
        engine.relightChunks(all, all, key -> true);
        if (engine.wasQueueOverflowed())
            throw new AssertionError("relight overflow");
    }

    private static int[] snapshot(ProbeWorld world) {
        int size = (2 * RADIUS + 1) * 16;
        int[] out = new int[size * size * (MAX_EDIT_Y + 1)];
        int i = 0;
        for (int x = -RADIUS * 16; x < -RADIUS * 16 + size; x++)
            for (int z = -RADIUS * 16; z < -RADIUS * 16 + size; z++) {
                PulsarChunk chunk = (PulsarChunk) world.pulsar$getAnyChunkImmediately(x >> 4, z >> 4);
                for (int y = 0; y <= MAX_EDIT_Y; y++)
                    out[i++] = ChunkLightHelper.getSkyLight(HEIGHT, chunk.pulsar$getSkyNibbles(), x, y, z);
            }
        return out;
    }

    private static String describe(ProbeWorld world, int[] incremental, int[] fresh) {
        int size = (2 * RADIUS + 1) * 16, count = 0;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (int x = -RADIUS * 16; x < -RADIUS * 16 + size; x++)
            for (int z = -RADIUS * 16; z < -RADIUS * 16 + size; z++)
                for (int y = 0; y <= MAX_EDIT_Y; y++, i++)
                    if (incremental[i] != fresh[i] && ++count <= 12)
                        sb.append(' ').append(x).append(',').append(y).append(',').append(z).append(" inc=")
                            .append(incremental[i]).append(" fresh=").append(fresh[i]).append(' ')
                            .append(state(world, x, y, z).getBlock().getRegistryName().getPath());
        return count == 0 ? null : "mismatched=" + count + sb;
    }

    private static IBlockState state(ProbeWorld world, int x, int y, int z) {
        Chunk chunk = world.pulsar$getAnyChunkImmediately(x >> 4, z >> 4);
        ExtendedBlockStorage storage = chunk.getBlockStorageArray()[HEIGHT.getStorageIndex(y >> 4)];
        return storage == null ? AIR : storage.get(x & 15, y & 15, z & 15);
    }

    private static void set(ProbeWorld world, int x, int y, int z, IBlockState state) {
        Chunk chunk = world.pulsar$getAnyChunkImmediately(x >> 4, z >> 4);
        if (chunk == null)
            return;
        int index = HEIGHT.getStorageIndex(y >> 4);
        ExtendedBlockStorage storage = chunk.getBlockStorageArray()[index];
        if (storage == null)
            chunk.getBlockStorageArray()[index] = storage = new ExtendedBlockStorage((y >> 4) << 4, true);
        storage.set(x & 15, y & 15, z & 15, state);
    }

    private static void addChunk(ProbeWorld world, int x, int z) throws Exception {
        Chunk chunk = new Chunk(world, x, z);
        world.chunks.put(CoordinateUtils.getChunkKey(x, z), chunk);
        var storageField = Chunk.class.getDeclaredField("storageArrays");
        storageField.setAccessible(true);
        storageField.set(chunk, new ExtendedBlockStorage[HEIGHT.getTotalSections()]);
        PulsarChunk light = (PulsarChunk) chunk;
        boolean[] empty = new boolean[HEIGHT.getTotalSections()];
        Arrays.fill(empty, true);
        light.pulsar$setBlockEmptinessMap(empty.clone());
        light.pulsar$setSkyEmptinessMap(empty.clone());
        light.pulsar$setLightUsable(true);
        light.pulsar$setLightReady(true);
    }

    private static ProbeWorld world() throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        var world = (ProbeWorld) unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null),
            ProbeWorld.class);
        world.chunks = new LinkedHashMap<>();
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProvider() {

            public DimensionType getDimensionType() {
                return DimensionType.OVERWORLD;
            }
            public boolean hasSkyLight() {
                return true;
            }

        });
        var info = World.class.getDeclaredField("worldInfo");
        info.setAccessible(true);
        info.set(world,
            new WorldInfo(new WorldSettings(1L, GameType.CREATIVE, false, false, WorldType.FLAT), "sky-batch-probe"));
        return world;
    }

}
