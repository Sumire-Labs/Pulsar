/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.util.*;
import java.util.stream.IntStream;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.BlockSlab;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Many changes in one tick reach a client as whole sections, which carry the server's light. Nothing is sent for the
 * sections around them, so the client has to bring their light up to date itself. This sends such edits to a client and
 * compares the sky light of every cell with the server's.
 */
final class SkyPacketProbe {

    private static final WorldHeightContext HEIGHT = WorldHeightContext.VANILLA;
    /** The edited chunks, which have a ring of flat ones around them. */
    private static final int CHUNKS = 4, SPAN = CHUNKS * 16, TOP = 192;
    private static final int SENT_AS_SECTIONS = 64;
    /** Random edits that each go wrong without a different part of the code. */
    private static final int[] SEEDS = {0, 9, 26, 30, 35, 72, 91, 502};
    private static final IBlockState AIR = Blocks.AIR.getDefaultState(), STONE = Blocks.STONE.getDefaultState();
    private static final IBlockState[] KINDS = {STONE, STONE, STONE, AIR, AIR, Blocks.GLASS.getDefaultState(),
        Blocks.WATER.getDefaultState(), Blocks.LEAVES.getDefaultState(),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP),
        Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.BOTTOM)};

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
    private final PacketWorld server = world(false), client = world(true);
    private final ScalarSkyEngine engine = new ScalarSkyEngine(server, HEIGHT);
    private final Map<Chunk, IntSet> changes = new LinkedHashMap<>();
    private final List<int[]> built = new ArrayList<>();
    /** Clients are not sent the light below the world, so nothing is built near it unless there is ground. */
    private final int lowest;
    /** The client's light when its sections were last drawn. */
    private byte[] drawn;

    private SkyPacketProbe(Random random, int structures) throws Exception {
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
        verifyMissingChunk();
        int first = Integer.getInteger("pulsar.skyPackets.first", 0);
        int count = Integer.getInteger("pulsar.skyPackets.seeds", 0);
        int[] seeds = count == 0 ? SEEDS : IntStream.range(first, first + count).toArray();
        for (int seed : seeds) {
            Random random = new Random(seed);
            var probe = new SkyPacketProbe(random, random.nextInt(6));
            for (int round = 0; round < 12; round++) {
                // Packets of several ticks can be waiting when the client gets to its light.
                for (int ticks = random.nextInt(3); ticks >= 0; ticks--) {
                    for (int n = random.nextInt(3); n >= 0; n--)
                        probe.build(random);
                    probe.send(random);
                }
                probe.settle("seed=" + seed + " round=" + round);
            }
            probe.lightAgain("seed=" + seed);
        }
        System.out.println("SKY_PACKET_PASS seeds=" + seeds.length);
    }

    /** The light in a tunnel comes from a chunk that the client no longer has. It is not there by mistake. */
    private static void verifyMissingChunk() throws Exception {
        Random random = new Random(0);
        var probe = new SkyPacketProbe(random, 0);
        probe.fill(SPAN - 16, 0, 16, SPAN - 1, 39, 31, STONE);
        probe.fill(SPAN - 14, 31, 24, SPAN - 1, 32, 24, AIR);
        probe.send(random);
        probe.settle("tunnel");
        probe.client.manager.unregisterChunk(CHUNKS, 1);
        probe.fill(SPAN - 16, 36, 16, SPAN - 9, 36, 23, Blocks.DIRT.getDefaultState());
        probe.send(random);
        probe.settle("missing chunk");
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
        IBlockState kind = KINDS[random.nextInt(KINDS.length)];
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
                        KINDS[random.nextInt(KINDS.length)]);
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
        }
        if (sections[y >> 4].get(x & 15, y & 15, z & 15) == state)
            return;
        sections[y >> 4].set(x & 15, y & 15, z & 15, state);
        changes.computeIfAbsent(chunk, key -> new IntOpenHashSet()).add(x & 15 | (z & 15) << 4 | y << 8);
    }

    /** Lights the changes on the server and sends each chunk its part, few changes one by one and many as sections. */
    private void send(Random random) throws Exception {
        changes.forEach((chunk, positions) -> engine.blocksChangedInChunk(chunk.x, chunk.z, positions, null));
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
            ((PulsarChunk) chunk).pulsar$getSkyNibbles()[HEIGHT.getLightSectionIndex(y >> 4)] = new SWMRNibbleArray(
                addSection(chunk, y >> 4).getSkyLight().getData());
            client.manager.queueSectionChange(chunk.x, y >> 4, chunk.z, false);
        }
        sections[y >> 4].set(x, y & 15, z, state);
        client.manager.queueBlockChange(chunk.x << 4 | x, y, chunk.z << 4 | z);
        client.markBlockRangeForRenderUpdate(chunk.x << 4 | x, y, chunk.z << 4 | z, chunk.x << 4 | x, y,
            chunk.z << 4 | z);
    }

    private void lightOneChunk() throws Exception {
        var field = WorldLightManager.class.getDeclaredField("skyWorker");
        field.setAccessible(true);
        Object worker = field.get(client.manager);
        var process = worker.getClass().getDeclaredMethod("processOnePendingUntil", long.class);
        process.setAccessible(true);
        process.invoke(worker, System.nanoTime() + (1L << 40));
    }

    private static ExtendedBlockStorage addSection(Chunk chunk, int y) {
        var section = chunk.getBlockStorageArray()[y] = new ExtendedBlockStorage(y << 4, true);
        ChunkLightHelper.fillVanillaFromEngine(HEIGHT, ((PulsarChunk) chunk).pulsar$getSkyNibbles(), null, section, y,
            true);
        return section;
    }

    /** Lets the client finish its light. Then both sides must agree, and all that changed must be drawn again. */
    private void settle(String phase) {
        while (client.manager.hasUpdates())
            client.manager.processClientRenderUpdates();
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
                byte[] light = ((PulsarChunk) chunk).pulsar$getSkyNibbles()[HEIGHT.getLightSectionIndex(y)]
                    .getVisibleData();
                if (section != null && light != null && !Arrays.equals(light, section.getSkyLight().getData()))
                    first.append(" (vanilla light of section ").append(chunk.x).append(',').append(y).append(',')
                        .append(chunk.z).append(" differs)");
            }
        }
        if (first.length() != 0)
            throw new AssertionError("SKY_PACKET_FAIL " + phase + " wrong=" + wrong + " undrawn=" + undrawn + first);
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
                throw new AssertionError("SKY_PACKET_FAIL " + phase + " server light (" + i % SPAN + ',' + i / SPAN / SPAN
                    + ',' + i / SPAN % SPAN + ") is " + grown[i] + ", new it is " + fresh[i]);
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

    private static byte[] light(PacketWorld world) {
        byte[] light = new byte[SPAN * SPAN * TOP];
        for (int cz = 0; cz < CHUNKS; cz++)
            for (int cx = 0; cx < CHUNKS; cx++) {
                SWMRNibbleArray[] sky = ((PulsarChunk) world.manager.getLoadedChunk(cx, cz)).pulsar$getSkyNibbles();
                for (int y = 0; y < TOP; y++)
                    for (int z = cz * 16; z < cz * 16 + 16; z++)
                        for (int x = cx * 16; x < cx * 16 + 16; x++)
                            light[x + SPAN * (z + SPAN * y)] = (byte) ChunkLightHelper.getSkyLight(HEIGHT, sky, x, y, z);
            }
        return light;
    }

    private static PacketWorld world(boolean remote) throws Exception {
        PacketWorld world = PacketLightProbe.world(true, PacketWorld.class);
        PacketLightProbe.setField(world, World.class, "isRemote", remote);
        world.marked = new BitSet();
        // The server's light is run by hand.
        world.manager = new WorldLightManager(world, remote, false);
        return world;
    }

}
