/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Random;

import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.api.BlockLightFilters;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.rgb.PackedRgbLight;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/** Random block replacements in one chunk: packed RGB sky after each batch against a from-scratch solve. */
public final class RgbSkyChurnProbe {

    private static final int SECTIONS = 4, TOP = SECTIONS * 16;

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        var mods = net.minecraftforge.fml.common.Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(net.minecraftforge.fml.common.Loader.instance()) == null)
            mods.set(net.minecraftforge.fml.common.Loader.instance(), new HashMap<>());
        BlockLightColors.defaults();
        BlockLightFilters.defaults();
        BlockLightColors.freeze();
        int seeds = Integer.parseInt(args[0]), batches = Integer.parseInt(args[1]);
        for (int seed = 0; seed < seeds; seed++)
            for (boolean lag : new boolean[]{false, true})
                run(seed, batches, lag, false);
        // Terrain with cliffs, overhangs and floating blocks: the initial pass skips seeds between open columns.
        for (int seed = 0; seed < seeds * 10; seed++)
            run(seed, 0, false, true);
        System.out.println("SKY_CHURN_PASS seeds=" + seeds + " batches=" + batches);
    }

    private static void run(int seed, int batches, boolean lag, boolean terrain) throws Exception {
        var height = WorldHeightContext.contiguous(0, SECTIONS - 1);
        var engine = new RgbPackedSkyChannelEngine(unsafe(WorldServer.class), height, new HashSet<>());
        engine.setupEncodeOffset(7, TOP / 2, 7);
        ExtendedBlockStorage[] sections = new ExtendedBlockStorage[16];
        Chunk chunk = unsafe(Chunk.class);
        var storage = Chunk.class.getDeclaredField("storageArrays");
        storage.setAccessible(true);
        storage.set(chunk, sections);
        engine.setChunkInCache(0, 0, chunk);
        IBlockState stone = Blocks.STONE.getDefaultState();
        for (int sy = 0; sy < SECTIONS; sy++) {
            sections[sy] = new ExtendedBlockStorage(sy << 4, true);
            engine.setChunkSectionInCache(0, sy, 0, sections[sy]);
            sections[sy].set(0, 0, 0, stone); // Sections never become empty.
        }
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                sections[0].set(x, 0, z, stone);
        if (terrain) {
            Random shape = new Random(seed * 31L + 7);
            IBlockState[] solid = {stone, stone, stone, Blocks.GLASS.getDefaultState(),
                Blocks.LEAVES.getDefaultState()};
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++) {
                    // Neighbouring columns differ by up to a whole cliff, some columns are pits.
                    int top = shape.nextInt(8) == 0 ? 1 : 2 + shape.nextInt(TOP - 12);
                    for (int y = 1; y <= top; y++)
                        sections[y >> 4].set(x, y & 15, z, stone);
                }
            for (int n = 0; n < 120; n++) {
                int x = shape.nextInt(16), y = 2 + shape.nextInt(TOP - 3), z = shape.nextInt(16);
                sections[y >> 4].set(x, y & 15, z, n % 3 == 0
                    ? Blocks.AIR.getDefaultState()
                    : solid[shape.nextInt(solid.length)]);
            }
        }
        for (int sy = -1; sy <= SECTIONS; sy++)
            for (int c = 0; c < 3; c++)
                engine.rgb.replacePlane(c, 25 * sy + engine.chunkSectionIndexOffset, new SWMRNibbleArray());
        engine.resetTaskState();
        engine.lightChunk(chunk, false);
        compare(engine, sections, seed, -1, null);
        IBlockState[] palette = {Blocks.GLOWSTONE.getDefaultState(), stone, Blocks.TORCH.getDefaultState(),
            Blocks.AIR.getDefaultState()};
        Random random = new Random(seed);
        // The engine reads live block states, so a queued task can already see replacements whose
        // own notification arrives one task later.
        IntOpenHashSet late = null;
        for (int batch = 0; batch < batches; batch++) {
            var positions = new IntOpenHashSet();
            for (int n = 1 + random.nextInt(6); n > 0; n--) {
                int x = 1 + random.nextInt(15), y = 2 + random.nextInt(TOP - 4), z = 1 + random.nextInt(15);
                sections[y >> 4].set(x, y & 15, z, palette[random.nextInt(palette.length)]);
                positions.add(y << 8 | z << 4 | x);
            }
            if (lag) {
                var seen = late;
                late = positions;
                if (seen != null) {
                    engine.resetTaskState();
                    engine.processBlockPositionChanges(chunk, 0, 0, seen);
                }
                if (batch % 8 != 7)
                    continue;
                late = null;
            }
            engine.resetTaskState();
            engine.processBlockPositionChanges(chunk, 0, 0, positions);
            compare(engine, sections, seed, batch, positions);
        }
    }

    private static void compare(RgbPackedSkyChannelEngine engine, ExtendedBlockStorage[] sections, int seed,
        int batch, IntOpenHashSet positions) {
        byte[] expected = solve(sections);
        int wrong = 0;
        StringBuilder first = new StringBuilder();
        for (int y = 1; y < TOP; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    int want = expected[y << 8 | z << 4 | x];
                    int got = PackedRgbLight.toCompact(engine.getLightLevel(x, y, z));
                    if (got != want * 0x111 && wrong++ < 8)
                        first.append(String.format(" (%d,%d,%d %s got=%03X want=%X)", x, y, z,
                            sections[y >> 4].get(x, y & 15, z).getBlock().getRegistryName().getPath(), got, want));
                }
        if (wrong != 0) {
            StringBuilder changed = new StringBuilder();
            if (positions != null)
                for (int p : positions)
                    changed.append(String.format(" (%d,%d,%d %s)", p & 15, p >> 8, p >> 4 & 15,
                        sections[p >> 12].get(p & 15, p >> 8 & 15, p >> 4 & 15).getBlock().getRegistryName()
                            .getPath()));
            System.out.printf("SKY_CHURN_FAIL seed=%d batch=%d wrong=%d changed=%s cells=%s%n", seed, batch, wrong,
                changed, first);
            System.exit(1);
        }
    }

    /** Vanilla sky: 15 straight down through transparent cells, then one less per step sideways. */
    private static byte[] solve(ExtendedBlockStorage[] sections) {
        byte[] light = new byte[TOP << 8];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++)
                for (int y = TOP - 1; y >= 0 && opacity(sections, x, y, z) == 0; y--) {
                    light[y << 8 | z << 4 | x] = 15;
                    queue.add(y << 8 | z << 4 | x);
                }
        int[][] steps = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!queue.isEmpty()) {
            int p = queue.poll(), level = light[p];
            for (int[] step : steps) {
                int x = (p & 15) + step[0], y = (p >> 8) + step[1], z = (p >> 4 & 15) + step[2];
                if ((x | z) < 0 || x > 15 || z > 15 || y < 0 || y >= TOP)
                    continue;
                int next = level - Math.max(1, opacity(sections, x, y, z));
                if (next > light[y << 8 | z << 4 | x]) {
                    light[y << 8 | z << 4 | x] = (byte) next;
                    queue.add(y << 8 | z << 4 | x);
                }
            }
        }
        return light;
    }

    private static int opacity(ExtendedBlockStorage[] sections, int x, int y, int z) {
        return sections[y >> 4].get(x, y & 15, z).getLightOpacity();
    }

    @SuppressWarnings("unchecked")
    private static <T> T unsafe(Class<T> type) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        var field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (T) unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
    }

}
