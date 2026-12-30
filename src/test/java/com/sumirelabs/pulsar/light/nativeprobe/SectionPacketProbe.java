/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.util.*;
import java.util.stream.IntStream;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;
import com.sumirelabs.pulsar.light.engine.ScalarBlockEngine;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.proxy.IProxy;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.Block;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Many changes in one tick reach a client as whole sections, which carry the server's light. Nothing is sent for the
 * sections around them, so the client has to bring their light up to date itself. This sends such edits to a client and
 * compares the light of every cell with the server's.
 */
final class SectionPacketProbe {

    private static final WorldHeightContext HEIGHT = WorldHeightContext.VANILLA;
    /** The edited chunks, which have a ring of flat ones around them. */
    private static final int CHUNKS = 4, SPAN = CHUNKS * 16, TOP = 192;
    private static final int SENT_AS_SECTIONS = 64;
    /** Random edits that each go wrong without a different part of the code. */
    private static final int[] SKY_SEEDS = {0, 9, 26, 30, 35, 72, 91, 502};
    private static final int[] BLOCK_SEEDS = {30, 70, 115, 224, 226, 1471, 4109};
    private static final IBlockState AIR = Blocks.AIR.getDefaultState(), STONE = Blocks.STONE.getDefaultState();
    private static final IBlockState[] SKY_KINDS = {STONE, STONE, STONE, AIR, AIR, Blocks.GLASS.getDefaultState(),
        Blocks.WATER.getDefaultState(), Blocks.LEAVES.getDefaultState(),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.BOTTOM)};
    private static final IBlockState[] BLOCK_KINDS = Arrays.copyOf(SKY_KINDS, SKY_KINDS.length + 3);
    static {
        BLOCK_KINDS[SKY_KINDS.length] = BLOCK_KINDS[SKY_KINDS.length + 1] = Blocks.GLOWSTONE.getDefaultState();
        BLOCK_KINDS[SKY_KINDS.length + 2] = Blocks.REDSTONE_TORCH.getDefaultState();
    }
    /** Shines by something that clients are not told. */
    private static final IBlockState LAMP = new Block(Material.GLASS) {

        @Override
        public int getLightValue(IBlockState state, IBlockAccess world, BlockPos pos) {
            return ((World) world).isRemote ? 0 : 15;
        }

    }.getDefaultState();

    private static final class PacketWorld extends WorldServer implements PulsarWorld, ExtendedWorld {

        private WorldLightManager manager;
        /** Sections marked to be drawn again. */
        private BitSet marked;
        private PacketWorld() {
            super(null, null, null, 0, null);
        }
        @Override
        public WorldLightManager pulsar$getLightManager() {
            return manager;
        }
        @Override
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return manager.getLoadedChunk(x, z);
        }
        @Override
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return manager.hasChunkPendingLight(x, z);
        }
        @Override
        public void pulsar$shutdown() {
            manager.shutdown();
        }
        @Override
        public void pulsar$flushLightUpdates() {}
        @Override
        public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {
            // The renderer takes in one more block on every side.
            for (int y = y1 - 1 >> 4; y <= y2 + 1 >> 4; y++)
                for (int z = z1 - 1 >> 4; z <= z2 + 1 >> 4; z++)
                    for (int x = x1 - 1 >> 4; x <= x2 + 1 >> 4; x++)
                        marked.set(section(x, y, z));
        }

    }
    private final boolean sky;
    private final IBlockState[] kinds;
    private final PacketWorld server, client;
    private final PulsarEngine engine;
    private final Map<Chunk, IntSet> changes = new LinkedHashMap<>();
    private final Map<Chunk, Boolean[]> newSections = new HashMap<>();
    private final List<int[]> built = new ArrayList<>();
    /** Clients are not sent the light below the world, so nothing is built near it unless there is ground. */
    private final int lowest;
    /** The client's light when its sections were last drawn. */
    private byte[] drawn;

    private SectionPacketProbe(EnumSkyBlock type, Random random, int structures) throws Exception {
        sky = type == EnumSkyBlock.SKY;
        kinds = sky ? SKY_KINDS : BLOCK_KINDS;
        server = world(false);
        client = world(true);
        engine = sky ? new ScalarSkyEngine(server, HEIGHT) : new ScalarBlockEngine(server, HEIGHT);
        List<Chunk> chunks = new ArrayList<>();
        boolean ground = random.nextInt(4) != 0;
        lowest = ground ? 1 : 32;
        for (int z = -1; z <= CHUNKS; z++)
            for (int x = -1; x <= CHUNKS; x++) {
                Chunk chunk = new Chunk(server, x, z);
                chunks.add(chunk);
                server.manager.registerChunk(chunk);
                boolean ring = x < 0 || z < 0 || x == CHUNKS || z == CHUNKS;
                if (ground)
                    fill(x * 16, 0, z * 16, x * 16 + 15, ring ? 0 : random.nextInt(24), z * 16 + 15, STONE);
            }
        for (int n = 0; n < structures; n++)
            build(random);
        changes.clear();
        newSections.clear();
        for (Chunk chunk : chunks) {
            engine.light(chunk, PulsarEngine.getEmptySectionsForChunk(chunk), false);
            ((PulsarChunk) chunk).pulsar$setLightReady(true);
        }
        Collections.shuffle(chunks, random);
        for (Chunk chunk : chunks)
            PacketLightProbe.receive(new Chunk(client, chunk.x, chunk.z), new SPacketChunkData(chunk, 0xffff));
        drawn = light(client);
        settle("received");
    }

    static void verify() throws Exception {
        FaceOcclusion.registerDefaults();
        PulsarConfig.features.coalesceClientRenderUpdates = false;
        verifyLampOfServer();
        verifyServerWithoutPulsar();
        for (EnumSkyBlock type : EnumSkyBlock.values()) {
            verifyMissingChunk(type);
            verify(type);
        }
    }

    private static void verify(EnumSkyBlock type) throws Exception {
        String property = "pulsar.packets." + type.name().toLowerCase(Locale.ROOT);
        int first = Integer.getInteger(property + ".first", 0), count = Integer.getInteger(property + ".seeds", 0);
        int[] seeds = count != 0
            ? IntStream.range(first, first + count).toArray()
            : type == EnumSkyBlock.SKY ? SKY_SEEDS : BLOCK_SEEDS;
        for (int seed : seeds) {
            Random random = new Random(seed);
            var probe = new SectionPacketProbe(type, random, random.nextInt(6));
            for (int round = 0; round < 12; round++) {
                // Packets of several ticks can be waiting when the client gets to its light.
                for (int ticks = random.nextInt(3); ticks >= 0; ticks--) {
                    for (int n = random.nextInt(3); n >= 0; n--)
                        probe.build(random);
                    probe.send(random);
                }
                probe.settle(type + " seed=" + seed + " round=" + round);
            }
            probe.lightAgain(type + " seed=" + seed);
        }
        System.out.println("SECTION_PACKET_PASS type=" + type + " seeds=" + seeds.length);
    }

    /** The light in a tunnel comes from a chunk that the client no longer has. It is not there by mistake. */
    private static void verifyMissingChunk(EnumSkyBlock type) throws Exception {
        Random random = new Random(0);
        var probe = new SectionPacketProbe(type, random, 0);
        probe.fill(SPAN - 16, 0, 16, SPAN - 1, 39, 31, STONE);
        probe.fill(SPAN - 14, 31, 24, SPAN - 1, 32, 24, AIR);
        if (!probe.sky)
            probe.set(SPAN, 31, 24, Blocks.GLOWSTONE.getDefaultState());
        probe.send(random);
        probe.settle(type + " tunnel");
        probe.client.manager.unregisterChunk(CHUNKS, 1);
        probe.fill(SPAN - 16, 36, 16, SPAN - 9, 36, 23, Blocks.DIRT.getDefaultState());
        probe.send(random);
        probe.settle(type + " missing chunk");
    }

    /** The light of a lamp on the edge of a new section must stay, although the client sees no source there. */
    private static void verifyLampOfServer() throws Exception {
        Block.BLOCK_STATE_IDS.put(LAMP, 4090 << 4);
        Random random = new Random(0);
        var probe = new SectionPacketProbe(EnumSkyBlock.BLOCK, random, 0);
        probe.set(20, 48, 20, LAMP);
        probe.fill(24, 56, 24, 31, 56, 31, STONE);
        probe.send(random);
        probe.settle("lamp");
    }

    /** Only Pulsar sends the light of sections without blocks. On other servers, light from there must stay. */
    private static void verifyServerWithoutPulsar() throws Exception {
        Random random = new Random(0);
        SectionPacketProbe probe;
        IProxy proxy = Pulsar.proxy;
        Pulsar.proxy = new IProxy() {

            @Override
            public boolean serverSendsAllLight() {
                return false;
            }

        };
        try {
            probe = new SectionPacketProbe(EnumSkyBlock.BLOCK, random, 0);
        } finally {
            Pulsar.proxy = proxy;
        }
        // The light of a lamp on a cliff falls on the ground in the next chunk, through the section above that ground.
        probe.fill(16, 80, 16, 31, 98, 31, STONE);
        probe.fill(32, 80, 16, 47, 90, 31, STONE);
        probe.set(31, 99, 24, Blocks.GLOWSTONE.getDefaultState());
        probe.send(random);
        probe.settle("cliff");
        SWMRNibbleArray[] light = probe.nibbles(probe.client.manager.getLoadedChunk(2, 1));
        int above = HEIGHT.getLightSectionIndex(6);
        SWMRNibbleArray notSent = light[above];
        light[above] = new SWMRNibbleArray(null, true);
        probe.fill(40, 85, 16, 47, 85, 23, Blocks.DIRT.getDefaultState());
        probe.send(random);
        probe.lightAll();
        light[above] = notSent;
        probe.settle("ground below the cliff");
    }

    /** Sets up a floor or roof, a wall, a room or loose blocks, clears a place, or takes something down again. */
    private void build(Random random) {
        if (!built.isEmpty() && random.nextInt(4) == 0) {
            int[] old = built.remove(random.nextInt(built.size()));
            fill(old[0], old[1], old[2], old[3], old[4], old[5], AIR);
            return;
        }
        int x = random.nextInt(SPAN), y = lowest + random.nextInt(TOP - 39 - lowest), z = random.nextInt(SPAN);
        int x1 = Math.min(SPAN - 1, x + 2 + random.nextInt(30)), y1 = y + random.nextInt(24);
        int z1 = Math.min(SPAN - 1, z + 2 + random.nextInt(30));
        built.add(new int[]{x, y, z, x1, y1, z1});
        IBlockState kind = kinds[random.nextInt(kinds.length)];
        switch (random.nextInt(6)) {
            case 0, 1 -> fill(x, y, z, x1, y, z1, kind);
            case 2 -> fill(x, y, z, x1, y1, z, kind);
            case 3 -> fill(x, y, z, x1, y1, z1, AIR);
            case 4 -> {
                fill(x, y, z, x1, y1, z1, kind);
                fill(x + 1, y + 1, z + 1, x1 - 1, y1 - 1, z1 - 1, AIR);
            }
            default -> {
                for (int n = random.nextInt(400); n >= 0; n--)
                    set(x + random.nextInt(x1 - x + 1), y + random.nextInt(y1 - y + 1), z + random.nextInt(z1 - z + 1),
                        kinds[random.nextInt(kinds.length)]);
            }
        }
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, IBlockState state) {
        for (int y = y0; y <= y1; y++)
            for (int z = z0; z <= z1; z++)
                for (int x = x0; x <= x1; x++)
                    set(x, y, z, state);
    }

    private void set(int x, int y, int z, IBlockState state) {
        Chunk chunk = server.manager.getLoadedChunk(x >> 4, z >> 4);
        var sections = chunk.getBlockStorageArray();
        if (sections[y >> 4] == null) {
            if (state == AIR)
                return;
            addSection(chunk, y >> 4);
            newSections.computeIfAbsent(chunk, key -> new Boolean[16])[y >> 4] = false;
        }
        if (sections[y >> 4].get(x & 15, y & 15, z & 15) == state)
            return;
        sections[y >> 4].set(x & 15, y & 15, z & 15, state);
        changes.computeIfAbsent(chunk, key -> new IntOpenHashSet()).add(x & 15 | (z & 15) << 4 | y << 8);
    }

    /** Lights the changes on the server and sends each chunk its part, few changes one by one and many as sections. */
    private void send(Random random) throws Exception {
        changes.forEach((chunk, positions) -> engine.blocksChangedInChunk(chunk.x, chunk.z, positions,
            sky ? null : newSections.get(chunk)));
        newSections.clear();
        List<Chunk> order = new ArrayList<>(changes.keySet());
        Collections.shuffle(order, random);
        for (Chunk chunk : order) {
            IntSet positions = changes.get(chunk);
            Chunk copy = client.manager.getLoadedChunk(chunk.x, chunk.z);
            int mask = 0;
            for (int position : positions) {
                if (positions.size() < SENT_AS_SECTIONS)
                    change(copy, position & 15, position >> 8, position >> 4 & 15,
                        chunk.getBlockState(position & 15, position >> 8, position >> 4 & 15));
                else
                    mask |= 1 << (position >> 12);
            }
            if (mask != 0) {
                PacketLightProbe.receive(copy, new SPacketChunkData(chunk, mask));
                // A packet without sections changes no light.
                PacketLightProbe.receive(copy, new SPacketChunkData(chunk, 0));
                for (int y = 0; y < 16; y++)
                    if ((mask & 1 << y) != 0)
                        client.markBlockRangeForRenderUpdate(chunk.x << 4, y << 4, chunk.z << 4, chunk.x << 4 | 15,
                            y << 4 | 15, chunk.z << 4 | 15);
            }
            // Not all light may be done when the next packet comes.
            for (int n = random.nextInt(8) - 5; n > 0; n--)
                lightOneChunk();
        }
        changes.clear();
    }

    /** A block change that arrives on its own. */
    private void change(Chunk chunk, int x, int y, int z, IBlockState state) {
        var sections = chunk.getBlockStorageArray();
        if (sections[y >> 4] == null) {
            nibbles(chunk)[HEIGHT.getLightSectionIndex(y >> 4)] = new SWMRNibbleArray(
                vanillaLight(addSection(chunk, y >> 4)).getData());
            client.manager.queueSectionChange(chunk.x, y >> 4, chunk.z, false);
        }
        sections[y >> 4].set(x, y & 15, z, state);
        client.manager.queueBlockChange(chunk.x << 4 | x, y, chunk.z << 4 | z);
        client.markBlockRangeForRenderUpdate(chunk.x << 4 | x, y, chunk.z << 4 | z, chunk.x << 4 | x, y,
            chunk.z << 4 | z);
    }

    private void lightOneChunk() throws Exception {
        var field = WorldLightManager.class.getDeclaredField(sky ? "skyWorker" : "blockWorker");
        field.setAccessible(true);
        Object worker = field.get(client.manager);
        var process = worker.getClass().getDeclaredMethod("processOnePendingUntil", long.class);
        process.setAccessible(true);
        process.invoke(worker, System.nanoTime() + (1L << 40));
    }

    private static ExtendedBlockStorage addSection(Chunk chunk, int y) {
        var section = chunk.getBlockStorageArray()[y] = new ExtendedBlockStorage(y << 4, true);
        PulsarChunk light = (PulsarChunk) chunk;
        ChunkLightHelper.fillVanillaFromEngine(HEIGHT, light.pulsar$getSkyNibbles(), light.pulsar$getBlockNibbles(),
            section, y, true);
        return section;
    }

    private SWMRNibbleArray[] nibbles(Chunk chunk) {
        return sky ? ((PulsarChunk) chunk).pulsar$getSkyNibbles() : ((PulsarChunk) chunk).pulsar$getBlockNibbles();
    }

    private NibbleArray vanillaLight(ExtendedBlockStorage section) {
        return sky ? section.getSkyLight() : section.getBlockLight();
    }

    private void lightAll() {
        while (client.manager.hasUpdates())
            client.manager.processClientRenderUpdates();
    }

    /** Lets the client finish its light. Then both sides must agree, and all that changed must be drawn again. */
    private void settle(String phase) {
        lightAll();
        byte[] want = light(server), got = light(client);
        int wrong = 0, undrawn = 0;
        StringBuilder first = new StringBuilder();
        for (int i = 0; i < got.length; i++) {
            int x = i % SPAN, y = i / SPAN / SPAN, z = i / SPAN % SPAN;
            if (got[i] != want[i] && wrong++ < 8)
                first.append(" (").append(x).append(',').append(y).append(',').append(z).append(" client=")
                    .append(got[i]).append(" server=").append(want[i]).append(')');
            if (got[i] != drawn[i] && !drawnAgain(x, y, z) && undrawn++ < 8)
                first.append(" (").append(x).append(',').append(y).append(',').append(z).append(" not drawn again)");
        }
        for (int i = 0; i < CHUNKS * CHUNKS; i++) {
            Chunk chunk = client.manager.getLoadedChunk(i % CHUNKS, i / CHUNKS);
            for (int y = 0; y < 16; y++) {
                var section = chunk.getBlockStorageArray()[y];
                byte[] light = nibbles(chunk)[HEIGHT.getLightSectionIndex(y)].getVisibleData();
                if (section != null && light != null && !Arrays.equals(light, vanillaLight(section).getData()))
                    first.append(" (vanilla light of section ").append(chunk.x).append(',').append(y).append(',')
                        .append(chunk.z).append(" differs)");
            }
        }
        if (first.length() != 0)
            throw new AssertionError(
                "SECTION_PACKET_FAIL " + phase + " wrong=" + wrong + " undrawn=" + undrawn + first);
        drawn = got;
        client.marked.clear();
    }

    /** The server's light must be the same as if all of it was new. */
    private void lightAgain(String phase) {
        Map<Long, Chunk> chunks = new LinkedHashMap<>();
        for (int z = -1; z <= CHUNKS; z++)
            for (int x = -1; x <= CHUNKS; x++)
                chunks.put(CoordinateUtils.getChunkKey(x, z), server.manager.getLoadedChunk(x, z));
        byte[] grown = light(server);
        engine.relightChunks(chunks, chunks, key -> true);
        byte[] fresh = light(server);
        for (int i = 0; i < fresh.length; i++)
            if (grown[i] != fresh[i])
                throw new AssertionError("SECTION_PACKET_FAIL " + phase + " server light (" + i % SPAN + ','
                    + i / SPAN / SPAN + ',' + i / SPAN % SPAN + ") is " + grown[i] + ", new it is " + fresh[i]);
    }

    /** Whether all sections are drawn again that have a block beside this cell, which shows its light. */
    private boolean drawnAgain(int cellX, int cellY, int cellZ) {
        for (int y = cellY - 1; y <= cellY + 1; y++)
            for (int z = cellZ - 1; z <= cellZ + 1; z++)
                for (int x = cellX - 1; x <= cellX + 1; x++) {
                    if (client.marked.get(section(x >> 4, y >> 4, z >> 4)))
                        continue;
                    Chunk chunk = client.manager.getLoadedChunk(x >> 4, z >> 4);
                    if (chunk != null && chunk.getBlockState(x & 15, y, z & 15) != AIR)
                        return false;
                }
        return true;
    }

    private static int section(int x, int y, int z) {
        return x + 2 + (CHUNKS + 4) * (z + 2 + (CHUNKS + 4) * (y + 2));
    }

    private byte[] light(PacketWorld world) {
        byte[] light = new byte[SPAN * SPAN * TOP];
        for (int cz = 0; cz < CHUNKS; cz++)
            for (int cx = 0; cx < CHUNKS; cx++) {
                SWMRNibbleArray[] nibbles = nibbles(world.manager.getLoadedChunk(cx, cz));
                for (int y = 0; y < TOP; y++)
                    for (int z = cz * 16; z < cz * 16 + 16; z++)
                        for (int x = cx * 16; x < cx * 16 + 16; x++)
                            light[x + SPAN * (z + SPAN * y)] = (byte) (sky
                                ? ChunkLightHelper.getSkyLight(HEIGHT, nibbles, x, y, z)
                                : ChunkLightHelper.getBlockLight(HEIGHT, nibbles, x, y, z));
            }
        return light;
    }

    private PacketWorld world(boolean remote) throws Exception {
        PacketWorld world = PacketLightProbe.world(true, PacketWorld.class);
        PacketLightProbe.setField(world, World.class, "isRemote", remote);
        world.marked = new BitSet();
        // The server's light is run by hand.
        world.manager = new WorldLightManager(world, remote && sky, remote && !sky);
        return world;
    }

}
