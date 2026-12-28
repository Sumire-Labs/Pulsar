/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.*;

import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.api.BlockLightFilters;
import com.sumirelabs.pulsar.api.FaceLightOcclusion;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.Block;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import static com.sumirelabs.pulsar.light.engine.ReferenceLightSolver.*;

/** Real scalar, packed and component BFS kernels compared with a separate specification. */
public final class ReferenceLightProbe {

    static final Map<Kind, IBlockState> STATES = new EnumMap<>(Kind.class);
    private static final class DirectionalBlock extends Block implements FaceLightOcclusion {

        private final int top, bottom;
        DirectionalBlock(int scalarOpacity, int top, int bottom) {
            super(Material.GLASS);
            setLightOpacity(scalarOpacity);
            this.top = top;
            this.bottom = bottom;
        }
        @Override
        public int getDirectionalLightOpacity(IBlockState state, EnumFacing face) {
            if (face == EnumFacing.NORTH || face == EnumFacing.SOUTH)
                return 15;
            if (face == EnumFacing.UP)
                return top;
            if (face == EnumFacing.DOWN)
                return bottom;
            return face == EnumFacing.WEST ? 5 : 0;
        }

    }
    /** A partial block of low opacity whose bottom is solid. */
    private static final class TrayBlock extends Block {

        TrayBlock() {
            super(Material.GLASS);
            setLightOpacity(2);
            setRegistryName("pulsar_test", "tray");
        }
        @Override
        public boolean isFullCube(IBlockState state) {
            return false;
        }
        @Override
        public boolean isOpaqueCube(IBlockState state) {
            return false;
        }
        @Override
        public boolean isSideSolid(IBlockState state, IBlockAccess world, BlockPos pos, EnumFacing side) {
            return side == EnumFacing.DOWN;
        }

    }
    /** Registers one block of every kind. */
    static void registerKinds() throws Exception {
        Bootstrap.register();
        var mods = net.minecraftforge.fml.common.Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(net.minecraftforge.fml.common.Loader.instance()) == null)
            mods.set(net.minecraftforge.fml.common.Loader.instance(), new HashMap<>());
        Block tray = new TrayBlock();
        ForgeRegistries.BLOCKS.register(tray);
        FaceOcclusion.registerDefaults();
        BlockLightColors.defaults();
        BlockLightFilters.defaults();
        STATES.put(Kind.AIR, Blocks.AIR.getDefaultState());
        STATES.put(Kind.STONE, Blocks.STONE.getDefaultState());
        STATES.put(Kind.DIRECTIONAL, new DirectionalBlock(0, 0, 0).getDefaultState());
        STATES.put(Kind.TRAY, tray.getDefaultState());
        STATES.put(Kind.GLASS, Blocks.GLASS.getDefaultState());
        STATES.put(Kind.WATER, Blocks.WATER.getDefaultState());
        STATES.put(Kind.RED_GLASS, Blocks.STAINED_GLASS.getStateFromMeta(EnumDyeColor.RED.getMetadata()));
        STATES.put(Kind.BLUE_GLASS, Blocks.STAINED_GLASS.getStateFromMeta(EnumDyeColor.BLUE.getMetadata()));
        STATES.put(Kind.TINTED, new Block(Material.GLASS).setLightOpacity(0).getDefaultState());
        BlockLightFilters.register(STATES.get(Kind.TINTED), 0, 4, 4);
        STATES.put(Kind.TOP_SLAB,
            Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP));
        STATES.put(Kind.BOTTOM_SLAB,
            Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.BOTTOM));
        for (Kind kind : List.of(Kind.STRONG, Kind.WEAK, Kind.GREEN)) {
            int level = kind == Kind.STRONG ? 15 : kind == Kind.WEAK ? 6 : 10;
            var state = new Block(Material.ROCK).setLightOpacity(0).setLightLevel(level / 15f).getDefaultState();
            STATES.put(kind, state);
            BlockLightColors.registerEmission(state,
                kind == Kind.STRONG ? 0xF24 : kind == Kind.WEAK ? 0x161 : 0x0A0);
        }
        BlockLightColors.freeze();
    }
    public static void main(String[] args) throws Exception {
        registerKinds();
        if (args.length != 0) {
            randomEdits(Integer.parseInt(args[0]), Integer.parseInt(args[1]));
            return;
        }
        verifySkyColumnEdits();
        verifyPackedSkyNullChecks();
        int comparisons = 0;
        for (int minSection : new int[]{0, -2})
            for (int seed : new int[]{91, 48392})
                for (int kind = 0; kind < 10; kind++) {
                    Fixture f = new Fixture(kind, minSection, seed);
                    f.flood();
                    f.compare("initial");
                    comparisons++;
                    int[][] edits = {{15, 8, 15}, {16, 8, 15}, {14, 8, 15}, {18, 8, 15}, {16, 9, 15}, {15, 8, 15},
                        {16, 8, 15}, {14, 8, 15}, {15, 8, 15}, {15, 8, 15}};
                    Kind[] values = {Kind.STRONG, Kind.RED_GLASS, Kind.AIR, Kind.WEAK, Kind.STONE, Kind.AIR,
                        Kind.BLUE_GLASS, Kind.STRONG, Kind.DIRECTIONAL, Kind.AIR};
                    for (int i = 0; i < edits.length; i++) {
                        int[] pos = edits[i];
                        f.change(pos[0], pos[1], pos[2], values[i]);
                        f.compare("edit=" + i);
                        comparisons++;
                    }
                    // Walls set and broken beside the sources. Breaking one leaves a dark cell that only
                    // its lit neighbours can fill.
                    int[][] walls = {{13, 8, 15}, {14, 9, 15}, {19, 8, 15}};
                    for (int[] wall : walls)
                        for (Kind value : new Kind[]{Kind.STONE, Kind.AIR}) {
                            f.change(wall[0], wall[1], wall[2], value);
                            f.compare("wall " + value + " at=" + Arrays.toString(wall));
                            comparisons++;
                        }
                    // A strong source lights a weak one through the cell between them: 15 > 14 > 13 > 12.
                    for (int x = 20; x <= 23; x++)
                        f.change(x, 8, 25, x == 20 ? Kind.STRONG : x == 23 ? Kind.WEAK : Kind.AIR);
                    f.change(23, 9, 25, Kind.AIR);
                    f.compare("batch setup");
                    comparisons++;
                    // In one batch, the middle cell turns to water and a second strong source lands on the weak
                    // one. The decrease clears the weak source, whose light must not overwrite the new 14.
                    f.change(new int[][]{{22, 8, 25}, {23, 9, 25}}, new Kind[]{Kind.WATER, Kind.STRONG});
                    f.compare("batch");
                    comparisons++;
                    f.change(new int[][]{{22, 8, 25}, {23, 9, 25}}, new Kind[]{Kind.AIR, Kind.AIR});
                    f.compare("batch undo");
                    comparisons++;
                    // A recheck always decreases first. It clears the weak source, whose own light must not
                    // overwrite the 14 the new strong source between them gives it.
                    f.recheck(22, 8, 25, Kind.STRONG);
                    f.compare("recheck source");
                    comparisons++;
                    f.recheck(22, 8, 25, Kind.AIR);
                    f.compare("recheck undo");
                    comparisons++;
                    // A weak source two cells from a strong one, behind blue glass that passes only blue. Red
                    // reaches it around the glass. Removing the strong source clears the weak one's blue first
                    // and its red later. Re-seeding the weak one after the first visit must not bring the red back.
                    f.change(new int[][]{{24, 4, 26}, {25, 4, 26}, {26, 4, 26}, {24, 4, 27}, {25, 4, 27}, {26, 4, 27}},
                        new Kind[]{Kind.STRONG, Kind.BLUE_GLASS, Kind.WEAK, Kind.AIR, Kind.AIR, Kind.AIR});
                    f.compare("blue gate setup");
                    comparisons++;
                    f.change(24, 4, 26, Kind.AIR);
                    f.compare("blue gate removal");
                    comparisons++;
                    // A tray between two lamps. Its bottom takes in light but lets none out, so removing the upper
                    // lamp must look behind that face to find the lower one again.
                    if (f.scalar || f.packed) {
                        f.change(new int[][]{{26, 12, 6}, {26, 11, 6}, {26, 10, 6}, {26, 9, 6}},
                            new Kind[]{Kind.STRONG, Kind.TRAY, Kind.AIR, Kind.STRONG});
                        f.compare("tray setup");
                        f.change(26, 12, 6, Kind.AIR);
                        f.compare("tray");
                        comparisons += 2;
                    }
                    // Weak lamps side by side around a strong one. Removing it must darken each of them once, not
                    // once for every way through the others.
                    if (!f.sky && (f.scalar || f.packed)) {
                        int[][] lamps = new int[80][];
                        for (int i = 0; i < lamps.length; i++)
                            lamps[i] = new int[]{4 + i % 4, 3 + i / 4 % 5, 22 + i / 20};
                        Kind[] lit = new Kind[lamps.length];
                        Arrays.fill(lit, Kind.WEAK);
                        f.change(lamps, lit);
                        f.change(5, 5, 23, Kind.STRONG);
                        f.compare("lamps setup");
                        int steps = f.engine.lastBfsDecreaseTotal;
                        f.change(5, 5, 23, Kind.WEAK);
                        f.compare("lamps");
                        steps = f.engine.lastBfsDecreaseTotal - steps;
                        if (steps > 3 * SIZE)
                            throw new AssertionError("kind=" + kind + " darkened the lamps in " + steps + " steps");
                        comparisons += 2;
                    }
                    // Edits inside lit air: sources brighter or dimmer than the light already there, and
                    // transparent or opaque blocks placed and broken next to it.
                    Random random = new Random(seed * 31L + kind);
                    Kind[] placed = {Kind.STRONG, Kind.WEAK, Kind.AIR, Kind.STONE, Kind.GLASS, Kind.RED_GLASS,
                        Kind.WATER, Kind.AIR};
                    for (int i = 0; i < 12; i++) {
                        int x = 10 + random.nextInt(12), y = 4 + random.nextInt(8), z = 10 + random.nextInt(12);
                        f.change(x, y, z, placed[random.nextInt(placed.length)]);
                        f.compare("lit edit=" + i + " at=" + x + "," + y + "," + z);
                        comparisons++;
                    }
                }
        System.out.println("REFERENCE_LIGHT_PASS comparisons=" + comparisons + " cellsPerComparison=" + SIZE);
    }

    /** Random edits around the corner that all four chunks share, alone and in batches. */
    private static void randomEdits(int seeds, int edits) throws Exception {
        // Every kind, or mostly open space in which the light of several lamps overlaps.
        Kind[] all = Kind.values(), open = {Kind.AIR, Kind.AIR, Kind.AIR, Kind.AIR, Kind.STONE, Kind.TRAY, Kind.TRAY,
            Kind.STRONG, Kind.WEAK};
        for (int kind : new int[]{0, 1, 5, 6})
            for (int seed = 0; seed < seeds; seed++) {
                Fixture f = new Fixture(kind, 0, seed);
                f.flood();
                Random random = new Random(seed * 7919L + kind);
                Kind[] placed = (seed & 1) == 0 ? all : open;
                for (int i = 0; i < edits; i++) {
                    // One chunk per batch, as the light queue runs it.
                    int cornerX = random.nextBoolean() ? 11 : 16, cornerZ = random.nextBoolean() ? 11 : 16;
                    Map<Integer, int[]> cells = new LinkedHashMap<>();
                    for (int n = 1 + random.nextInt(8); n > 0; n--) {
                        int x = cornerX + random.nextInt(5), y = 1 + random.nextInt(14), z = cornerZ + random.nextInt(5);
                        cells.put(index(x, y, z), new int[]{x, y, z});
                    }
                    int[][] positions = cells.values().toArray(new int[0][]);
                    Kind[] values = new Kind[positions.length];
                    Arrays.setAll(values, n -> placed[random.nextInt(placed.length)]);
                    f.change(positions, values);
                    f.compare("random seed=" + seed + " edit=" + i + " " + Arrays.deepToString(positions)
                        + Arrays.toString(values));
                }
            }
        System.out.println("RANDOM_EDITS_PASS");
    }

    private static void verifySkyColumnEdits() throws Exception {
        for (int kind : new int[]{5, 6, 7}) {
            Fixture fixture = new Fixture(kind, 0, 91);
            PulsarEngine engine = fixture.engine;
            var section = engine.getChunkSection(0, 0, 0);
            for (int y = 0; y < 16; y++)
                for (int z = 5; z <= 11; z++)
                    for (int x = 5; x <= 11; x++)
                        section.set(x, y, z, (x == 8 && z == 8 ? Blocks.AIR : Blocks.STONE).getDefaultState());
            // The blind side chamber can only receive light through the block's closed north face.
            section.set(8, 13, 7, Blocks.AIR.getDefaultState());
            int white = fixture.packed ? 0x010101 : 1;
            engine.setLightLevel(8, 15, 8, 15 * white);
            engine.setLightLevel(8, 14, 8, 15 * white);
            var changed = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(new int[]{13 << 8 | 8 << 4 | 8});
            // Each row gives scalar opacity, top loss, bottom loss, expected cell and expected cell below.
            for (int[] gate : new int[][]{{15, 0, 0, 15, 15}, {0, 15, 0, 0, 0}, {0, 4, 0, 11, 10},
                {0, 0, 15, 15, 0}, {15, 0, 0, 15, 15}}) {
                section.set(8, 13, 8, new DirectionalBlock(gate[0], gate[1], gate[2]).getDefaultState());
                engine.processBlockPositionChanges(null, 0, 0, changed);
                if (engine.getLightLevel(8, 13, 8) != gate[3] * white
                    || engine.getLightLevel(8, 12, 8) != gate[4] * white
                    || engine.getLightLevel(8, 13, 7) != 0)
                    throw new AssertionError("Directional sky kind=" + kind + " gate=" + Arrays.toString(gate)
                        + " actual=" + engine.getLightLevel(8, 13, 8) + "," + engine.getLightLevel(8, 12, 8)
                        + "," + engine.getLightLevel(8, 13, 7));
            }
            // Keep the previous lighting in place across each edit. The roof must extinguish
            // water and air below, then restore their attenuated values before the water is removed.
            changeColumn(engine, section, 13, Blocks.WATER, white, 12, 11);
            changeColumn(engine, section, 14, Blocks.STONE, white, 0, 0);
            changeColumn(engine, section, 14, Blocks.AIR, white, 12, 11);
            changeColumn(engine, section, 13, Blocks.AIR, white, 15, 15);
            if (fixture.packed)
                verifyTintedColumn(engine, section);
        }
    }

    // SuperNova keeps a filtered sky column at its reduced color down to the floor.
    private static void verifyTintedColumn(PulsarEngine engine, ExtendedBlockStorage section) throws Exception {
        var red = Blocks.STAINED_GLASS.getStateFromMeta(EnumDyeColor.RED.getMetadata());
        int filter = com.sumirelabs.pulsar.rgb.RgbLightAccess.packedFilter(null, red, null, 8, 14, 8);
        int tint = com.sumirelabs.pulsar.rgb.PackedRgbLight.packedSubRGB(0x0F0F0F, filter);
        if (tint == 0x0F0F0F || (tint & 0x0F0000) != 0x0F0000)
            throw new AssertionError("Red glass should filter only green and blue: " + Integer.toHexString(tint));
        section.set(8, 14, 8, red);
        change(engine, 14);
        for (int y : new int[]{14, 13, 8, 1})
            if (engine.getLightLevel(8, y, 8) != tint)
                throw new AssertionError("Tinted sky faded at y=" + y + ": "
                    + Integer.toHexString(engine.getLightLevel(8, y, 8)) + " expected " + Integer.toHexString(tint));
        // Water still attenuates through the shared BFS below the tinted column.
        section.set(8, 10, 8, Blocks.WATER.getDefaultState());
        change(engine, 10);
        if (engine.getLightLevel(8, 11, 8) != tint || engine.getLightLevel(8, 9, 8) == tint
            || engine.getLightLevel(8, 9, 8) == 0)
            throw new AssertionError("Water below tinted sky: " + Integer.toHexString(engine.getLightLevel(8, 9, 8)));
        section.set(8, 10, 8, Blocks.AIR.getDefaultState());
        change(engine, 10);
        section.set(8, 14, 8, Blocks.STONE.getDefaultState());
        change(engine, 14);
        if (engine.getLightLevel(8, 13, 8) != 0 || engine.getLightLevel(8, 1, 8) != 0)
            throw new AssertionError("Roofed column kept tinted sky");
        section.set(8, 14, 8, Blocks.AIR.getDefaultState());
        change(engine, 14);
        if (engine.getLightLevel(8, 13, 8) != 0x0F0F0F || engine.getLightLevel(8, 1, 8) != 0x0F0F0F)
            throw new AssertionError("Open column did not return to white sky");
    }

    // A queued cell in a neighbouring chunk checks the null sky sections at its y. The check must initialise
    // the task's 3x3 and leave the halo, whose chunks other tasks may be writing, untouched.
    private static void verifyPackedSkyNullChecks() throws Exception {
        var engine = new RgbPackedSkyChannelEngine(allocateWorld(), WorldHeightContext.contiguous(0, 1),
            new HashSet<>());
        engine.setupEncodeOffset(7, 8, 7);
        int litY = 1;
        for (int cz = -2; cz <= 2; cz++)
            for (int cx = -2; cx <= 2; cx++) {
                engine.setChunkInCache(cx, cz, new Chunk(null, cx, cz));
                // As in setupCaches, only the 3x3 holds light. One section of the row at litY is lit.
                if (Math.max(Math.abs(cx), Math.abs(cz)) <= 1)
                    for (int cy = engine.minLightSection; cy <= engine.maxLightSection; cy++)
                        for (int c = 0; c < 3; c++)
                            engine.rgb.replacePlane(c, cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset,
                                cx == 1 && cz == 0 && cy == litY ? new SWMRNibbleArray()
                                    : new SWMRNibbleArray(null, true));
            }
        engine.beforePropagation(20, litY << 4 | 8, 8);
        for (int cz = -2; cz <= 2; cz++)
            for (int cx = -2; cx <= 2; cx++)
                for (int cy = engine.minLightSection; cy <= engine.maxLightSection; cy++) {
                    int idx = cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset;
                    if (Math.max(Math.abs(cx), Math.abs(cz)) == 2 && (engine.rgb.plane(0, idx) != null
                        || engine.rgb.plane(1, idx) != null || engine.rgb.plane(2, idx) != null))
                        throw new AssertionError("Packed sky null check initialised halo section " + cx + ","
                            + cy + "," + cz);
                }
        for (int cz = -1; cz <= 1; cz++)
            for (int cx = -1; cx <= 1; cx++)
                if (!engine.rgb.present(cx + 5 * cz + 25 * litY + engine.chunkSectionIndexOffset))
                    throw new AssertionError("Packed sky null check left section " + cx + "," + litY + "," + cz
                        + " of the task's 3x3 uninitialised");
    }

    private static World allocateWorld() throws Exception {
        var u = Class.forName("sun.misc.Unsafe");
        var field = u.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (World) u.getMethod("allocateInstance", Class.class).invoke(field.get(null), WorldServer.class);
    }

    private static void change(PulsarEngine engine, int y) {
        engine.processBlockPositionChanges(null, 0, 0,
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet(new int[]{y << 8 | 8 << 4 | 8}));
    }

    private static void changeColumn(PulsarEngine engine, ExtendedBlockStorage section, int y, Block block,
        int white, int expectedAt13, int expectedAt12) {
        section.set(8, y, 8, block.getDefaultState());
        var changed = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(new int[]{y << 8 | 8 << 4 | 8});
        engine.processBlockPositionChanges(null, 0, 0, changed);
        if (engine.getLightLevel(8, 13, 8) != white * expectedAt13
            || engine.getLightLevel(8, 12, 8) != white * expectedAt12)
            throw new AssertionError("Water column after " + block + " at y=" + y + " in "
                + engine.getClass().getSimpleName() + ": " + engine.getLightLevel(8, 13, 8) + ","
                + engine.getLightLevel(8, 12, 8));
    }
    static final class Fixture {

        final PulsarEngine engine;
        final Kind[] cells = new Kind[SIZE];
        final int kind, bottom, origin;
        final boolean sky, scalar, packed;
        Fixture(int kind, int section, int seed) throws Exception {
            this.kind = kind;
            bottom = section * 16;
            origin = section < 0 ? -16 : 0;
            sky = kind >= 5;
            scalar = kind == 0 || kind == 5;
            packed = kind == 1 || kind == 6;
            var h = WorldHeightContext.contiguous(section, section);
            World w = allocateWorld();
            engine = switch (kind) {
                case 0 -> new ScalarBlockEngine(w, h);
                case 1 -> new RgbPackedBlockChannelEngine(w, h, new HashSet<>());
                case 2, 3, 4 -> new RgbChannelEngine(w, h, kind - 2, new HashSet<>());
                case 5 -> new ScalarSkyEngine(w, h);
                case 6 -> new RgbPackedSkyChannelEngine(w, h, new HashSet<>());
                default -> new RgbSkyChannelEngine(w, h, kind - 7, new HashSet<>());
            };
            engine.setupEncodeOffset(15 + origin, bottom + 8, 15 + origin);
            for (int cx = 0; cx < 2; cx++)
                for (int cz = 0; cz < 2; cz++) {
                    int wx = cx + (origin >> 4), wz = cz + (origin >> 4);
                    engine.setChunkSectionInCache(wx, section, wz, new ExtendedBlockStorage(bottom, false));
                    if (packed)
                        for (int c = 0; c < 3; c++)
                            ((PackedRgbChannelEngine) engine).rgb.replacePlane(c,
                                wx + 5 * wz + 25 * section + engine.chunkSectionIndexOffset, new SWMRNibbleArray());
                    else
                        engine.setNibbleInCache(wx, section, wz, new SWMRNibbleArray());
                }
            Random random = new Random(seed);
            Kind[] scatter = {Kind.STONE, Kind.WATER, Kind.GLASS, Kind.RED_GLASS, Kind.BLUE_GLASS, Kind.TOP_SLAB,
                Kind.BOTTOM_SLAB};
            for (int y = 0; y < HEIGHT; y++)
                for (int z = 0; z < WIDTH; z++)
                    for (int x = 0; x < WIDTH; x++) {
                        Kind cell = x == 0 || x == 31 || z == 0 || z == 31 || y == 0 || y == 15
                            ? Kind.STONE
                            : random.nextInt(7) == 0 ? scatter[random.nextInt(scatter.length)] : Kind.AIR;
                        put(x, y, z, cell);
                    }
            put(14, 8, 15, Kind.STRONG);
            put(18, 8, 15, Kind.WEAK);
            put(15, 8, 15, Kind.TOP_SLAB);
            put(16, 8, 15, Kind.BOTTOM_SLAB);
        }
        void put(int x, int y, int z, Kind value) {
            cells[index(x, y, z)] = value;
            engine.getChunkSection((x + origin) >> 4, bottom >> 4, (z + origin) >> 4).set(x & 15, y, z & 15,
                STATES.get(value));
        }
        int encode(int[] values) {
            return packed ? values[0] << 16 | values[1] << 8 | values[2] : values[scalar ? 0 : kind - (sky ? 7 : 2)];
        }
        int source(Kind cell) {
            int[] values = new int[scalar ? 1 : 3];
            for (int c = 0; c < values.length; c++)
                values[c] = emission(cell, c, scalar, sky);
            return encode(values);
        }
        void seed(int x, int y, int z, int level, boolean decrease) {
            long entry = PulsarEngine.encodeCoords(x + origin, z + origin, bottom + y, engine.coordinateOffset)
                | engine.encodeQueueLevel(level) | 63L << engine.getDirectionShift();
            if (decrease)
                engine.appendToDecreaseQueue(entry);
            else
                engine.appendToIncreaseQueue(entry);
        }
        void flood() {
            if (!sky) {
                // Let the production block-light scan find emitters in the actual storage. Only the
                // independent solver knows which test cells are sources and what they should emit.
                int first = origin >> 4;
                int sectionY = bottom >> 4;
                for (int cz = first; cz < first + 2; cz++)
                    for (int cx = first; cx < first + 2; cx++) {
                        Chunk chunk = new Chunk(null, cx, cz);
                        chunk.getBlockStorageArray()[engine.heightContext.getStorageIndex(sectionY)] = engine
                            .getChunkSection(cx, sectionY, cz);
                        engine.lightChunk(chunk, false);
                    }
                return;
            }
            // The relaxation oracle uses explicit sky sources. verifySkyColumnEdits exercises
            // the real direct-sky column rules separately.
            for (int y = 1; y < 15; y++)
                for (int z = 1; z < 31; z++)
                    for (int x = 1; x < 31; x++) {
                        int light = source(cells[index(x, y, z)]);
                        if (light == 0)
                            continue;
                        engine.setLightLevel(x + origin, bottom + y, z + origin, light);
                        seed(x, y, z, light, false);
                    }
            engine.performLightIncrease();
        }
        void change(int x, int y, int z, Kind value) {
            Kind old = cells[index(x, y, z)];
            int previous = engine.getLightLevel(x + origin, bottom + y, z + origin);
            put(x, y, z, value);
            engine.resetTaskState();
            if (sky && (old == Kind.STRONG || old == Kind.WEAK || value == Kind.STRONG || value == Kind.WEAK)) {
                int level = source(value);
                engine.setLightLevel(x + origin, bottom + y, z + origin, level);
                if (level != 0)
                    seed(x, y, z, level, false);
                seed(x, y, z, previous, true);
                engine.performLightDecrease();
            } else if (sky) {
                engine.checkBlock(x + origin, bottom + y, z + origin);
                engine.performLightDecrease();
            } else {
                // The block-change path, as the light queue runs it. It may skip the decrease.
                int wx = x + origin, wy = bottom + y, wz = z + origin;
                engine.processBlockPositionChanges(null, wx >> 4, wz >> 4,
                    new it.unimi.dsi.fastutil.ints.IntOpenHashSet(new int[]{wx & 15 | (wz & 15) << 4 | wy << 8}));
            }
        }
        /** Changes a cell through the recheck path, which always runs the decrease. */
        void recheck(int x, int y, int z, Kind value) {
            if (sky) {
                change(x, y, z, value);
                return;
            }
            put(x, y, z, value);
            engine.resetTaskState();
            engine.checkBlock(x + origin, bottom + y, z + origin);
            engine.performLightDecrease();
        }
        /** Changes cells of one chunk in one block-change batch, or one by one for sky light. */
        void change(int[][] positions, Kind[] values) {
            if (sky) {
                for (int i = 0; i < positions.length; i++)
                    change(positions[i][0], positions[i][1], positions[i][2], values[i]);
                return;
            }
            var packed = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
            int chunkX = (positions[0][0] + origin) >> 4, chunkZ = (positions[0][2] + origin) >> 4;
            for (int i = 0; i < positions.length; i++) {
                int[] p = positions[i];
                put(p[0], p[1], p[2], values[i]);
                int wx = p[0] + origin, wy = bottom + p[1], wz = p[2] + origin;
                packed.add(wx & 15 | (wz & 15) << 4 | wy << 8);
            }
            engine.resetTaskState();
            engine.processBlockPositionChanges(null, chunkX, chunkZ, packed);
        }
        void compare(String phase) {
            if (engine.wasQueueOverflowed())
                throw new AssertionError("Unexpected overflow");
            int[][] expected = ReferenceLightSolver.solve(cells, scalar, sky);
            for (int y = 0; y < HEIGHT; y++)
                for (int z = 0; z < WIDTH; z++)
                    for (int x = 0; x < WIDTH; x++) {
                        int target = encode(new int[]{expected[0][index(x, y, z)],
                            scalar ? 0 : expected[1][index(x, y, z)], scalar ? 0 : expected[2][index(x, y, z)]});
                        int actual = engine.getLightLevel(x + origin, bottom + y, z + origin);
                        if (target != actual)
                            throw new AssertionError("kind=" + kind + " y0=" + bottom + " " + phase + " at=" + x + ","
                                + y + "," + z + " expected=" + Integer.toHexString(target) + " actual="
                                + Integer.toHexString(actual));
                    }
        }

    }

}
