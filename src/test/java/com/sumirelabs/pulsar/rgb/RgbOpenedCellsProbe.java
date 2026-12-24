/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.Block;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * Opens blocks in lit random worlds and compares the light a client draws ahead of the server with what the server's
 * real engines then give the same blocks.
 */
public final class RgbOpenedCellsProbe {

    private static final int MIN = -16, MAX = 31, BOTTOM = 48, TOP = 79;

    private static final class ProbeWorld extends WorldServer implements PulsarWorld, ExtendedWorld {

        WorldLightManager manager;
        Map<Long, Chunk> chunks;
        List<BlockPos> redrawn;
        ProbeWorld() {
            super(null, null, null, 0, null);
        }
        public WorldLightManager pulsar$getLightManager() {
            return manager;
        }
        public void pulsar$shutdown() {}
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return chunks.get(CoordinateUtils.getChunkKey(x, z));
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return manager.hasChunkPendingLight(x, z);
        }
        public void pulsar$flushLightUpdates() {}
        @Override
        public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {
            redrawn.add(new BlockPos(x1, y1, z1));
        }

    }
    /** Lets light through once its block entity has its data, as some machines do. */
    private static final class Machine extends Block {

        boolean hasData;
        Machine() {
            super(Material.IRON);
        }
        @Override
        public int getLightOpacity(IBlockState state, IBlockAccess access, BlockPos pos) {
            return hasData ? 0 : 15;
        }

    }

    private final ProbeWorld world;
    private final Random random;
    private final Map<Chunk, RgbClient.View> drawn = new HashMap<>();
    private final RgbOpenedCells opened = new RgbOpenedCells();
    private int cells, equal, lit, dark;

    private RgbOpenedCellsProbe(long seed) throws Exception {
        this.random = new Random(seed);
        this.world = world();
    }

    public static void verify() throws Exception {
        FaceOcclusion.registerDefaults();
        // Light that comes around through a dark cell that was open before is not followed, so only worlds without
        // such pockets show how close the cells get.
        run(true);
        int[] sums = run(false);
        int cells = sums[0], equal = sums[1], lit = sums[2], dark = sums[3];
        check(cells > 1000 && lit > cells / 3, "Too few lit cells were opened");
        check(dark <= lit * 0.002 && cells - equal <= lit * 0.05, "Too many cells differ from the engines");
        var probe = new RgbOpenedCellsProbe(1);
        try {
            probe.build(false);
            probe.redraw();
        } finally {
            probe.world.manager.shutdown();
        }
        System.out.println("RGB_OPENED_CELLS_PASS");
    }

    private static int[] run(boolean pockets) throws Exception {
        int[] sums = new int[4];
        for (int seed = 1; seed <= 8; seed++) {
            var probe = new RgbOpenedCellsProbe(seed * 7919L);
            try {
                probe.build(pockets);
                for (int round = 0; round < 10; round++) {
                    if (!pockets)
                        probe.fillPockets();
                    probe.round("pockets=" + pockets + " seed=" + seed + " round=" + round);
                }
            } finally {
                probe.world.manager.shutdown();
            }
            sums[0] += probe.cells;
            sums[1] += probe.equal;
            sums[2] += probe.lit;
            sums[3] += probe.dark;
        }
        System.out.println("RGB_OPENED_CELLS pockets=" + pockets + " cells=" + sums[0] + " equal=" + sums[1] + " lit="
            + sums[2] + " dark=" + sums[3]);
        return sums;
    }

    /** The server's light came with the block, so nothing but the light check of its late data draws it again. */
    private void redraw() {
        var machine = new Machine();
        BlockPos pos = new BlockPos(8, 75, 8);
        set(pos, machine.getDefaultState());
        snapshots().forEach((chunk, lanes) -> drawn.put(chunk,
            new RgbClient.View(chunk, lanes[0], lanes[1], new byte[0][])));
        check(sent(pos) == 0x0F0F0F0F, "The machine does not stand in the open");
        world.redrawn.clear();
        opened.add(pos, 0);
        draw(1);
        opened.add(pos, 2);
        draw(3);
        check(world.redrawn.size() == 1, "A machine without news was drawn again: " + world.redrawn);
        machine.hasData = true;
        opened.add(pos, 4);
        draw(5);
        opened.add(pos, 6);
        draw(7);
        check(world.redrawn.equals(List.of(pos, pos)), "Late data did not draw its machine once: " + world.redrawn);
        check(sent(pos) == 0x0F0F0F0F, "The server's light was replaced");
        opened.clear();
    }

    private int sent(BlockPos pos) {
        return levels(drawn.get(chunk(pos.getX(), pos.getZ())).skyRgb(), pos);
    }

    private void round(String name) {
        Map<Chunk, RgbSnapshot[]> before = snapshots();
        before.forEach((chunk, lanes) -> drawn.put(chunk, new RgbClient.View(chunk, lanes[0], lanes[1], new byte[0][])));
        List<BlockPos> changed = open();
        long now = random.nextLong();
        for (BlockPos pos : changed)
            opened.add(pos, now);
        check(draw(now + 1), name + ": nothing was drawn");
        Map<Chunk, RgbSnapshot[]> ahead = drawn();

        // An older snapshot lands on top: the cells stay lit.
        Chunk chunk = chunk(changed.get(0).getX(), changed.get(0).getZ());
        RgbSnapshot[] sent = before.get(chunk);
        drawn.put(chunk, new RgbClient.View(chunk, copy(sent[0]), copy(sent[1]), new byte[0][]));
        opened.received(chunk.x, chunk.z);
        draw(now + 2);
        compare(drawn(), ahead, null, name + ": after an older snapshot");
        // The server never answers: its own light is back when the time is over.
        draw(now + 3);
        check(draw(now + RgbOpenedCells.LIFETIME_NANOS), name + ": nothing expired");
        drawn().forEach((at, lanes) -> {
            for (int lane = 0; lane < 2; lane++)
                check(lanes[lane] == lanes[lane].fromServer(), name + ": an expired cell is still drawn");
        });
        compare(drawn(), before, null, name + ": after the time is over");
        check(!draw(now + 3 * RgbOpenedCells.LIFETIME_NANOS), name + ": expired cells were kept");

        for (BlockPos pos : changed) {
            opened.add(pos, now);
            world.manager.queueBlockChange(pos.getX(), pos.getY(), pos.getZ());
        }
        draw(now + 1);
        drain();
        Map<Chunk, RgbSnapshot[]> after = snapshots();
        for (BlockPos pos : changed) {
            Chunk at = chunk(pos.getX(), pos.getZ());
            int seen = 0, real = 0;
            boolean same = true;
            for (int lane = 0; lane < 2; lane++) {
                int first = levels(ahead.get(at)[lane], pos), last = levels(after.get(at)[lane], pos);
                check(notBrighter(first, last), String.format("%s: lane %d at %s %s is %08X, the engine gives %08X",
                    name, lane, pos, at.getBlockState(pos), first, last));
                same &= first == last;
                seen |= first;
                real |= last;
            }
            cells++;
            if (same)
                equal++;
            if (real != 0)
                lit++;
            if (real != 0 && seen == 0)
                dark++;
        }
        compare(ahead, before, changed, name + ": outside the opened cells");
        // The server's light replaces everything drawn ahead of it.
        after.forEach((at, lanes) -> {
            drawn.put(at, new RgbClient.View(at, lanes[0], lanes[1], new byte[0][]));
            opened.received(at.x, at.z);
        });
        draw(now + 2);
        compare(drawn(), after, null, name + ": after the server's light");
        opened.clear();
    }

    /** Breaks blocks, alone or side by side, and leaves something in some places that light passes. */
    private List<BlockPos> open() {
        List<BlockPos> changed = new ArrayList<>();
        int wanted = 1 + random.nextInt(random.nextBoolean() ? 4 : 60);
        int x = 0, y = 0, z = 0;
        for (int attempt = 0; attempt < 4000 && changed.size() < wanted; attempt++) {
            if (attempt % 40 == 0) {
                x = random.nextInt(16);
                y = BOTTOM + 1 + random.nextInt(20);
                z = random.nextInt(16);
            }
            BlockPos pos = new BlockPos(x + random.nextInt(4), y + random.nextInt(4), z + random.nextInt(4));
            IBlockState old = state(pos);
            if (old.getBlock() != Blocks.STONE)
                continue;
            IBlockState[] left = {Blocks.AIR.getDefaultState(), Blocks.AIR.getDefaultState(),
                Blocks.AIR.getDefaultState(), Blocks.GLASS.getDefaultState(), glass(EnumDyeColor.RED),
                Blocks.WATER.getDefaultState(), slab(BlockSlab.EnumBlockHalf.TOP), slab(BlockSlab.EnumBlockHalf.BOTTOM),
                Blocks.STONE_STAIRS.getStateFromMeta(random.nextInt(8)), Blocks.LEAVES.getDefaultState()};
            set(pos, left[random.nextInt(left.length)]);
            changed.add(pos);
        }
        return changed;
    }

    private boolean draw(long now) {
        return opened.light(world, (x, z) -> drawn.get(world.pulsar$getAnyChunkImmediately(x, z)),
            (chunk, next, sky) -> {
                RgbClient.View view = drawn.get(chunk);
                drawn.put(chunk, new RgbClient.View(chunk, sky ? view.rgb() : next, sky ? next : view.skyRgb(),
                    new byte[0][]));
            }, now);
    }

    private Map<Chunk, RgbSnapshot[]> drawn() {
        Map<Chunk, RgbSnapshot[]> result = new HashMap<>();
        drawn.forEach((chunk, view) -> result.put(chunk, new RgbSnapshot[]{view.rgb(), view.skyRgb()}));
        return result;
    }

    private Map<Chunk, RgbSnapshot[]> snapshots() {
        Map<Chunk, RgbSnapshot[]> result = new HashMap<>();
        for (Chunk chunk : world.chunks.values()) {
            var rgb = (RgbChunk) chunk;
            check(rgb.pulsar$getRgbSnapshot() != null && rgb.pulsar$getRgbSkySnapshot() != null, "Missing colors");
            result.put(chunk, new RgbSnapshot[]{rgb.pulsar$getRgbSnapshot(), rgb.pulsar$getRgbSkySnapshot()});
        }
        return result;
    }

    /** What a client decodes: the same light in other objects. */
    private static RgbSnapshot copy(RgbSnapshot snapshot) {
        byte[][][] data = new byte[3][snapshot.sectionCount()][];
        byte[][] canonical = new byte[snapshot.sectionCount()][];
        for (int s = 0; s < canonical.length; s++) {
            for (int c = 0; c < 3; c++)
                data[c][s] = snapshot.section(c, s);
            canonical[s] = snapshot.canonicalSection(s);
        }
        return new RgbSnapshot(snapshot.minSection, snapshot.revision, data, canonical);
    }

    private void compare(Map<Chunk, RgbSnapshot[]> actual, Map<Chunk, RgbSnapshot[]> expected, List<BlockPos> except,
        String name) {
        expected.forEach((chunk, lanes) -> {
            for (int lane = 0; lane < 2; lane++)
                for (int y = BOTTOM - 16; y <= TOP + 16; y++)
                    for (int i = 0; i < 256; i++) {
                        BlockPos pos = new BlockPos(chunk.x * 16 + (i & 15), y, chunk.z * 16 + (i >> 4));
                        int a = levels(actual.get(chunk)[lane], pos), b = levels(lanes[lane], pos);
                        if (a != b && (except == null || !except.contains(pos)))
                            throw new AssertionError(String.format("%s: lane %d at %s is %08X, expected %08X", name, lane,
                                pos, a, b));
                    }
        });
    }

    private static int levels(RgbSnapshot snapshot, BlockPos pos) {
        return snapshot.levels(pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean notBrighter(int first, int last) {
        for (int shift = 0; shift < 32; shift += 8)
            if ((first >>> shift & 15) > (last >>> shift & 15))
                return false;
        return true;
    }

    // ---- World ---------------------------------------------------------------------------------------------------

    private void build(boolean pockets) {
        IBlockState[] scatter = {Blocks.GLASS.getDefaultState(), glass(EnumDyeColor.BLUE), Blocks.WATER.getDefaultState(),
            slab(BlockSlab.EnumBlockHalf.TOP), slab(BlockSlab.EnumBlockHalf.BOTTOM), Blocks.TORCH.getDefaultState(),
            Blocks.GLOWSTONE.getDefaultState(), Blocks.REDSTONE_TORCH.getDefaultState()};
        for (int cz = -1; cz <= 1; cz++)
            for (int cx = -1; cx <= 1; cx++) {
                Chunk chunk = new Chunk(world, cx, cz);
                for (int s = BOTTOM >> 4; s <= TOP >> 4; s++)
                    chunk.getBlockStorageArray()[s] = new ExtendedBlockStorage(s << 4, true);
                world.chunks.put(CoordinateUtils.getChunkKey(cx, cz), chunk);
            }
        for (int x = MIN; x <= MAX; x++)
            for (int z = MIN; z <= MAX; z++) {
                int surface = 62 + (int) (3 * Math.sin(x * 0.4) + 3 * Math.cos(z * 0.3));
                for (int y = BOTTOM; y <= surface; y++)
                    set(new BlockPos(x, y, z), pockets && random.nextInt(5) == 0
                        ? random.nextInt(4) == 0 ? scatter[random.nextInt(scatter.length)] : Blocks.AIR.getDefaultState()
                        : Blocks.STONE.getDefaultState());
            }
        // Rooms, each lit by a lamp that reaches all of it.
        List<BlockPos> lamps = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            BlockPos corner = new BlockPos(random.nextInt(24) - 4, BOTTOM + 1 + random.nextInt(8), random.nextInt(24) - 4);
            int x = 1 + random.nextInt(4), y = 1 + random.nextInt(3), z = 1 + random.nextInt(4);
            for (BlockPos pos : BlockPos.getAllInBox(corner, corner.add(x, y, z)))
                set(pos, Blocks.AIR.getDefaultState());
            lamps.add(corner.add(random.nextInt(x + 1), random.nextInt(y + 1), random.nextInt(z + 1)));
        }
        for (BlockPos pos : lamps)
            set(pos, (random.nextBoolean() ? Blocks.TORCH : Blocks.SEA_LANTERN).getDefaultState());
        // Machines and houses above the ground.
        for (int i = 0; i < 12; i++) {
            BlockPos corner = new BlockPos(random.nextInt(16), 62 + random.nextInt(8), random.nextInt(16));
            for (BlockPos pos : BlockPos.getAllInBox(corner, corner.add(random.nextInt(4), random.nextInt(4),
                random.nextInt(4))))
                set(pos, Blocks.STONE.getDefaultState());
        }
        for (Chunk chunk : world.chunks.values())
            world.manager.registerChunk(chunk);
        for (Chunk chunk : world.chunks.values())
            world.manager.queueChunkLight(chunk.x, chunk.z, chunk);
        drain();
    }

    /** Closes what earlier rounds opened and no light reached. */
    private void fillPockets() {
        snapshots().forEach((chunk, lanes) -> {
            for (BlockPos pos : BlockPos.getAllInBox(chunk.x << 4, BOTTOM, chunk.z << 4, (chunk.x << 4) + 15, TOP,
                (chunk.z << 4) + 15))
                if ((levels(lanes[0], pos) | levels(lanes[1], pos)) == 0 && state(pos).getBlock() != Blocks.STONE) {
                    set(pos, Blocks.STONE.getDefaultState());
                    world.manager.queueBlockChange(pos.getX(), pos.getY(), pos.getZ());
                }
        });
        drain();
    }

    private void drain() {
        for (int i = 0; i < 2000 && world.manager.hasUpdates(); i++) {
            world.manager.releaseHeldEdits();
            world.manager.processClientRenderUpdates();
        }
        check(!world.manager.hasUpdates(), "The light did not finish");
    }

    private static IBlockState glass(EnumDyeColor color) {
        return Blocks.STAINED_GLASS.getStateFromMeta(color.getMetadata());
    }

    private static IBlockState slab(BlockSlab.EnumBlockHalf half) {
        return Blocks.STONE_SLAB.getDefaultState().withProperty(BlockSlab.HALF, half);
    }

    private Chunk chunk(int x, int z) {
        return world.pulsar$getAnyChunkImmediately(x >> 4, z >> 4);
    }

    private IBlockState state(BlockPos pos) {
        return chunk(pos.getX(), pos.getZ()).getBlockStorageArray()[pos.getY() >> 4].get(pos.getX() & 15,
            pos.getY() & 15, pos.getZ() & 15);
    }

    private void set(BlockPos pos, IBlockState state) {
        chunk(pos.getX(), pos.getZ()).getBlockStorageArray()[pos.getY() >> 4].set(pos.getX() & 15, pos.getY() & 15,
            pos.getZ() & 15, state);
    }

    private static ProbeWorld world() throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        ProbeWorld world = (ProbeWorld) unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null),
            ProbeWorld.class);
        world.chunks = new HashMap<>();
        world.redrawn = new ArrayList<>();
        set(world, "provider", new WorldProviderSurface());
        set(world, "worldInfo", new net.minecraft.world.storage.WorldInfo(new net.minecraft.nbt.NBTTagCompound()));
        // Its lanes run on this thread, as a client's do; the engines still work as on a server.
        set(world, "isRemote", true);
        world.manager = new WorldLightManager(world, true, true);
        set(world, "isRemote", false);
        var contextual = WorldLightManager.class.getDeclaredField("rgbContextualLight");
        contextual.setAccessible(true);
        contextual.set(world.manager, new RgbContextualLightManager(world, WorldHeightContext.VANILLA));
        return world;
    }

    private static void set(World world, String name, Object value) throws Exception {
        var field = World.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(world, value);
    }

    private static void check(boolean value, String message) {
        if (!value)
            throw new AssertionError(message);
    }

}
