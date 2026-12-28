/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.*;

import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.engine.ReferenceLightSolver.Kind;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Lights 3x3 chunks one after another in random order, then changes blocks in several of them at once, and compares every
 * cell with an independent flood over all chunks. Every task sees only the chunks next to its own. A seed that is
 * missing at a border, or light that stops there because the next chunk was not in reach, leaves a dark seam. A task
 * also meets changed blocks whose own chunk has not handled them yet, and must not leave old light behind them.
 */
public final class ChunkBorderLightProbe {

    private static final int SECTIONS = 4, TOP = SECTIONS * 16, SPAN = 48, LAYERS = TOP + 16;
    private static final int[][] STEPS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    private static final Set<Kind> SKY_PASSES = EnumSet.of(Kind.AIR, Kind.GLASS, Kind.RED_GLASS, Kind.TINTED,
        Kind.DIRECTIONAL);

    /** What a lit chunk keeps between tasks: one nibble column per colour, and which sections are empty. */
    private static final class ChunkLight {

        final SWMRNibbleArray[][] planes;
        boolean[] empty;
        ChunkLight(PulsarEngine engine, int colours) {
            planes = new SWMRNibbleArray[colours][];
            for (int c = 0; c < colours; c++)
                planes[c] = engine.getFilledEmptyLight();
        }

    }
    private final Kind[] cells = new Kind[SPAN * SPAN * LAYERS];
    private final List<Chunk> chunks = new ArrayList<>();
    private final Map<Chunk, ChunkLight> lit = new LinkedHashMap<>();
    private final PulsarEngine engine;
    private final boolean sky, packed;

    private ChunkBorderLightProbe(boolean sky, boolean packed, Random random) throws Exception {
        this.sky = sky;
        this.packed = packed;
        var height = WorldHeightContext.contiguous(0, SECTIONS - 1);
        World world = world();
        engine = sky
            ? packed
                ? new RgbPackedSkyChannelEngine(world, height, new HashSet<>())
                : new ScalarSkyEngine(world, height)
            : packed
                ? new RgbPackedBlockChannelEngine(world, height, new HashSet<>())
                : new ScalarBlockEngine(world, height);
        terrain(random);
        for (int cz = -1; cz <= 1; cz++)
            for (int cx = -1; cx <= 1; cx++)
                chunks.add(chunk(cx, cz));
    }

    public static void main(String[] args) throws Exception {
        ReferenceLightProbe.registerKinds();
        int first = Integer.parseInt(args[0]), seeds = Integer.parseInt(args[1]), edits = Integer.parseInt(args[2]);
        for (int seed = first; seed < first + seeds; seed++)
            for (int kind = 0; kind < 4; kind++) {
                Random random = new Random(seed * 31L + kind);
                var probe = new ChunkBorderLightProbe(kind >= 2, (kind & 1) != 0, random);
                Collections.shuffle(probe.chunks, random);
                String phase = "seed=" + seed + " engine=" + probe.engine.getClass().getSimpleName();
                boolean edges = (seed & 1) != 0;
                for (Chunk chunk : probe.chunks)
                    probe.light(chunk, edges);
                probe.compare(phase + " all lit");
                // Only light that comes back across the borders can fill a chunk that is lit once more.
                probe.light(probe.chunks.get(random.nextInt(9)), edges);
                probe.compare(phase + " one lit again");
                for (int edit = 0; edit < edits; edit++) {
                    probe.edit(random);
                    probe.compare(phase + " edit " + edit);
                }
            }
        System.out.println("CHUNK_BORDER_PASS seeds=" + seeds);
    }

    /** Hills whose chunks end at different sections, with caves, roofs and loose blocks across the borders. */
    private void terrain(Random random) {
        Arrays.fill(cells, Kind.AIR);
        int[] tops = new int[9];
        // Some worlds are open space, where light reaches the next chunk but one. Others are full of nooks, which
        // light enters from one side only.
        int style = random.nextInt(3);
        boolean open = !sky && style == 0;
        for (int i = 0; i < tops.length; i++)
            tops[i] = open ? SECTIONS : 1 + random.nextInt(SECTIONS);
        for (int z = 0; z < SPAN; z++)
            for (int x = 0; x < SPAN; x++) {
                int top = tops[(z >> 4) * 3 + (x >> 4)] * 16 - 1;
                int ground = open ? 1 : Math.max(1, top - 12 + random.nextInt(4));
                for (int y = 0; y <= ground; y++)
                    cells[index(x, y, z)] = Kind.STONE;
            }
        for (int n = 0; n < 40; n++) {
            int x = random.nextInt(SPAN), y = 2 + random.nextInt(TOP - 4), z = random.nextInt(SPAN);
            int rx = 1 + random.nextInt(9), ry = random.nextInt(4), rz = 1 + random.nextInt(9);
            // Caves come first, so that the roofs after them stay closed.
            box(x - rx, y - ry, z - rz, x + rx, n < 25 ? y + ry : y, z + rz, tops, n < 25 ? Kind.AIR : Kind.STONE);
        }
        for (int n = 0; n < (open ? 60 : style == 1 ? 60_000 : 900); n++) {
            int x = random.nextInt(SPAN), y = 1 + random.nextInt(TOP - 1), z = random.nextInt(SPAN);
            box(x, y, z, x, y, z, tops, loose(random));
        }
        // Sections are empty only above a chunk's top, where direct sky is all there is.
        for (int i = 0; i < tops.length; i++)
            for (int section = 0; section < tops[i]; section++)
                cells[index(i % 3 << 4 | 8, section << 4 | 8, i / 3 << 4 | 8)] = Kind.STONE;
    }

    private Kind loose(Random random) {
        Kind[] kinds = {Kind.STONE, Kind.AIR, Kind.GLASS, Kind.WATER, Kind.RED_GLASS, Kind.TINTED, Kind.TOP_SLAB,
            Kind.BOTTOM_SLAB, Kind.DIRECTIONAL, Kind.TRAY, sky ? Kind.STONE : Kind.STRONG, sky ? Kind.AIR : Kind.WEAK,
            sky ? Kind.GLASS : Kind.GREEN};
        return kinds[random.nextInt(kinds.length)];
    }

    private void box(int x0, int y0, int z0, int x1, int y1, int z1, int[] tops, Kind kind) {
        for (int y = Math.max(1, y0); y <= Math.min(TOP - 1, y1); y++)
            for (int z = Math.max(0, z0); z <= Math.min(SPAN - 1, z1); z++)
                for (int x = Math.max(0, x0); x <= Math.min(SPAN - 1, x1); x++)
                    if (y < tops[(z >> 4) * 3 + (x >> 4)] * 16)
                        cells[index(x, y, z)] = kind;
    }

    private Chunk chunk(int cx, int cz) {
        Chunk chunk = new Chunk(null, cx, cz);
        for (int y = 0; y < TOP; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    Kind kind = cells[index((cx + 1) * 16 + x, y, (cz + 1) * 16 + z)];
                    if (kind == Kind.AIR)
                        continue;
                    var sections = chunk.getBlockStorageArray();
                    int storage = engine.heightContext.getStorageIndex(y >> 4);
                    if (sections[storage] == null)
                        sections[storage] = new ExtendedBlockStorage(y & ~15, true);
                    sections[storage].set(x, y & 15, z, ReferenceLightProbe.STATES.get(kind));
                }
        return chunk;
    }

    private void light(Chunk chunk, boolean edges) {
        lit.put(chunk, new ChunkLight(engine, packed ? 3 : 1));
        task(chunk, () -> {
            Boolean[] empty = new Boolean[SECTIONS];
            for (int y = 0; y < SECTIONS; y++) {
                var section = engine.getChunkSection(chunk.x, y, chunk.z);
                empty[y] = section == null || section.isEmpty();
            }
            lit.get(chunk).empty = engine.handleEmptySectionChanges(chunk, empty, true);
            engine.lightChunk(chunk, edges);
        });
    }

    /** Runs one task of the engine around a chunk, without a world that holds the chunks and their light. */
    private void task(Chunk chunk, Runnable work) {
        engine.resetTaskState();
        engine.setupEncodeOffset(chunk.x * 16 + 7, TOP / 2, chunk.z * 16 + 7);
        lit.forEach((near, light) -> {
            int distance = Math.max(Math.abs(near.x - chunk.x), Math.abs(near.z - chunk.z));
            engine.setChunkInCache(near.x, near.z, near);
            engine.setEmptinessMapCache(near.x, near.z, light.empty);
            if (distance > 1)
                return;
            engine.setBlocksForChunkInCache(near.x, near.z, near.getBlockStorageArray());
            for (int c = 0; c < light.planes.length; c++)
                for (int y = engine.minLightSection; y <= engine.maxLightSection; y++) {
                    SWMRNibbleArray nibble = light.planes[c][y - engine.minLightSection];
                    if (packed)
                        ((PackedRgbChannelEngine) engine).rgb.replacePlane(c, cacheIndex(near, y), nibble);
                    else
                        engine.setNibbleInCache(near.x, y, near.z, nibble);
                }
        });
        work.run();
        if (engine.wasQueueOverflowed())
            throw new AssertionError("Unexpected overflow");
        lit.forEach((near, light) -> {
            if (Math.max(Math.abs(near.x - chunk.x), Math.abs(near.z - chunk.z)) > 1)
                return;
            for (int c = 0; c < light.planes.length; c++)
                for (int y = engine.minLightSection; y <= engine.maxLightSection; y++) {
                    SWMRNibbleArray nibble = packed
                        ? ((PackedRgbChannelEngine) engine).rgb.plane(c, cacheIndex(near, y))
                        : engine.getNibbleFromCache(near.x, y, near.z);
                    if (nibble != null)
                        light.planes[c][y - engine.minLightSection] = nibble;
                }
        });
        engine.destroyCaches();
    }

    /** Blocks change around a place. Chunks handle their own changes in any order, some only after more blocks changed. */
    private void edit(Random random) {
        Map<Chunk, IntSet> changes = new LinkedHashMap<>();
        int size = 3 + random.nextInt(10), x0 = random.nextInt(SPAN - size), y0 = 1 + random.nextInt(TOP - size - 1),
            z0 = random.nextInt(SPAN - size);
        for (int round = random.nextInt(3); round >= 0; round--) {
            change(random, changes, size, x0, y0, z0);
            List<Chunk> order = new ArrayList<>(changes.keySet());
            Collections.shuffle(order, random);
            for (Chunk chunk : round == 0 ? order : order.subList(0, random.nextInt(order.size() + 1))) {
                IntSet own = changes.remove(chunk);
                task(chunk, () -> engine.processBlockPositionChanges(chunk, chunk.x, chunk.z, own));
            }
        }
    }

    /** Changes single blocks in a cube, or replaces all of them. */
    private void change(Random random, Map<Chunk, IntSet> changes, int size, int x0, int y0, int z0) {
        boolean all = random.nextBoolean();
        int air = random.nextInt(8), count = all ? size * size * size : 1 + random.nextInt(size * size);
        for (int n = 0; n < count; n++) {
            int x = x0 + (all ? n % size : random.nextInt(size)), y = y0 + (all ? n / size / size : random.nextInt(size)),
                z = z0 + (all ? n / size % size : random.nextInt(size));
            Kind kind = random.nextInt(10) <= air ? Kind.AIR : loose(random);
            // Every section keeps the block in its middle, so none becomes empty.
            if ((x & y & z & 15) != 8 && cells[index(x, y, z)] != kind && set(x, y, z, kind))
                changes.computeIfAbsent(chunkAt(x, z), key -> new IntOpenHashSet()).add(x & 15 | (z & 15) << 4 | y << 8);
        }
    }

    private Chunk chunkAt(int x, int z) {
        return chunks.stream().filter(c -> c.x == (x >> 4) - 1 && c.z == (z >> 4) - 1).findFirst().get();
    }

    private boolean set(int x, int y, int z, Kind kind) {
        var section = chunkAt(x, z).getBlockStorageArray()[engine.heightContext.getStorageIndex(y >> 4)];
        if (section == null)
            return false;
        cells[index(x, y, z)] = kind;
        section.set(x & 15, y & 15, z & 15, ReferenceLightProbe.STATES.get(kind));
        return true;
    }

    private int cacheIndex(Chunk chunk, int cy) {
        return chunk.x + 5 * chunk.z + 25 * cy + engine.chunkSectionIndexOffset;
    }

    private void compare(String phase) {
        int[][] expected = solve();
        int wrong = 0;
        StringBuilder first = new StringBuilder();
        for (Chunk chunk : lit.keySet())
            for (int c = 0; c < expected.length; c++)
                for (int y = 0; y < TOP; y++) {
                    SWMRNibbleArray nibble = lit.get(chunk).planes[c][(y >> 4) - engine.minLightSection];
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++) {
                            int p = index((chunk.x + 1) * 16 + x, y, (chunk.z + 1) * 16 + z);
                            // Uninitialised sections are plain open sky, or have no block light.
                            int got = nibble.isNullNibbleUpdating()
                                ? sky ? 15 : 0
                                : nibble.getUpdating(x | z << 4 | (y & 15) << 8);
                            if (got != expected[c][p] && wrong++ < 8)
                                first.append(String.format(" (%d,%d,%d %s colour=%d got=%d want=%d)", chunk.x * 16 + x, y,
                                    chunk.z * 16 + z, cells[p], c, got, expected[c][p]));
                        }
                }
        if (wrong != 0)
            throw new AssertionError("CHUNK_BORDER_FAIL " + phase + " wrong=" + wrong + first);
    }

    /** Lamps, or sky straight down through clear cells, then every step loses what it costs to enter the next cell. */
    private int[][] solve() {
        int[][] light = new int[packed ? 3 : 1][cells.length];
        for (int c = 0; c < light.length; c++) {
            // Brightest cells first, so that no cell has to spread its light twice.
            IntArrayList[] lit = new IntArrayList[16];
            Arrays.setAll(lit, level -> new IntArrayList());
            for (int p = cells.length - 1; p >= 0; p--) {
                light[c][p] = sky ? directSky(light[c], p, c) : ReferenceLightSolver.emission(cells[p], c, !packed, false);
                lit[light[c][p]].add(p);
            }
            for (int level = 15; level > 1; level--)
                for (int i = 0; i < lit[level].size(); i++) {
                    int p = lit[level].getInt(i), x = p % SPAN, z = p / SPAN % SPAN;
                    if (light[c][p] != level)
                        continue;
                    for (int[] step : STEPS) {
                        int next = p + index(step[0], step[1], step[2]);
                        if (next < 0 || next >= cells.length || light[c][next] >= level - 1
                            || (x + step[0] | z + step[2]) < 0 || x + step[0] >= SPAN || z + step[2] >= SPAN)
                            continue;
                        int reached = level
                            - ReferenceLightSolver.loss(cells[p], cells[next], step[0], step[1], step[2], c, !packed);
                        if (reached > light[c][next]) {
                            light[c][next] = reached;
                            lit[reached].add(next);
                        }
                    }
                }
        }
        return light;
    }

    /** Direct sky keeps its colour on the way down. Only filters take something away. */
    private int directSky(int[] light, int p, int channel) {
        if (!SKY_PASSES.contains(cells[p]))
            return 0;
        int above = p + SPAN * SPAN, loss = ReferenceLightSolver.absorption(cells[p], channel, !packed);
        return Math.max(0, (above < light.length ? light[above] : 15) - (loss == 1 ? 0 : loss));
    }

    private static int index(int x, int y, int z) {
        return x + SPAN * (z + SPAN * y);
    }

    private static World world() throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (World) unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), WorldServer.class);
    }

}
