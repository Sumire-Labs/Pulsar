/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.ChunkPacketCoordinates;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;
import com.sumirelabs.pulsar.light.engine.ScalarBlockEngine;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.proxy.IProxy;
import com.sumirelabs.pulsar.rgb.RgbNetwork;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.fml.common.Loader;

public final class PacketLightProbe {

    private static final List<Boolean> FORWARDED_CHUNK_PACKETS = new ArrayList<>();
    /** A height mod names the sections of a packet in its data instead of the packet's own mask. */
    static final boolean SECTIONS_IN_DATA = Boolean.getBoolean("pulsar.sectionsInData");
    /** What that mod finds there. */
    public static int sectionsInData;

    private static final class ClientWorld extends WorldServer implements PulsarWorld, ExtendedWorld {

        private WorldLightManager manager;
        private PlayerChunkMap watchers;
        private boolean markedNeighborForRender;
        private ClientWorld() {
            super(null, null, null, 0, null);
        }
        public WorldLightManager pulsar$getLightManager() {
            return this.manager;
        }
        @Override
        public PlayerChunkMap getPlayerChunkMap() {
            return this.watchers;
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return this.manager.getLoadedChunk(x, z);
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return this.manager.hasChunkPendingLight(x, z);
        }
        public void pulsar$shutdown() {
            this.manager.shutdown();
        }
        public void pulsar$flushLightUpdates() {}
        @Override
        public void markBlockRangeForRenderUpdate(int x, int y, int z, int xx, int yy, int zz) {
            if (x <= 32 && 32 <= xx && y <= 64 && 64 <= yy && z <= 8 && 8 <= zz)
                this.markedNeighborForRender = true;
        }

    }

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        Pulsar.proxy = new IProxy() {
        };
        var mods = Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(Loader.instance()) == null)
            mods.set(Loader.instance(), new java.util.HashMap<>());
        int cases = 0;
        for (boolean sky : new boolean[]{false, true})
            for (int level : new int[]{0, 14})
                for (int mask : new int[]{0xffff, 1 << 4, 0}) {
                    World world = world(sky);
                    Chunk source = new Chunk(world, -7, 11);
                    PulsarChunk light = (PulsarChunk) source;
                    SWMRNibbleArray nibble = light.pulsar$getBlockNibbles()[WorldHeightContext.VANILLA
                        .getLightSectionIndex(4)];
                    nibble.set(15, 0, 8, level);
                    nibble.updateVisible();
                    // An ordinary existing section must also survive the packet path.
                    source.getBlockStorageArray()[0] = new ExtendedBlockStorage(0, sky);
                    source.getBlockStorageArray()[0].set(0, 0, 0, Blocks.STONE.getDefaultState());
                    SPacketChunkData packet = new SPacketChunkData(source, mask);
                    var metadata = (com.sumirelabs.pulsar.light.ChunkPacketCoordinates) packet;
                    if (metadata.pulsar$chunkX() != -7 || metadata.pulsar$chunkZ() != 11
                        || metadata.pulsar$fullChunk() != (mask == 0xffff)) {
                        throw new AssertionError("Common-side packet metadata lost coordinates or full-chunk flag");
                    }
                    boolean selected = (mask & (1 << 4)) != 0 && (mask != 0xffff || level != 0);
                    if (((packet.getExtractedSize() & (1 << 4)) != 0) != selected) {
                        throw new AssertionError(
                            "Packet lost the absent light-only section: sky=" + sky + " mask=" + mask);
                    }
                    Chunk received = new Chunk(world, -7, 11);
                    var buffer = receive(received, packet);
                    if ((mask & 1) != 0 && (received.getBlockStorageArray()[0] == null
                        || received.getBlockStorageArray()[0].get(0, 0, 0).getBlock() != Blocks.STONE)) {
                        throw new AssertionError("Packet ignored Sponge's captured storage array");
                    }
                    if (selected && received.getBlockStorageArray()[4].getBlockLight().get(15, 0, 8) != level) {
                        throw new AssertionError("Client did not receive light level " + level);
                    }
                    if (buffer.readableBytes() != 0)
                        throw new AssertionError("Packet sizing and extraction disagree");
                    if (source.getBlockStorageArray()[4] != null)
                        throw new AssertionError("Packet installed temporary storage in live chunk");
                    if (Boolean.getBoolean("issue24.sponge")) {
                        PacketSnapshotProbe snapshot = (PacketSnapshotProbe) packet;
                        if (snapshot.snapshotCalls() != 1 || snapshot.extractionCalls() != 1
                            || !snapshot.snapshotReleased()) {
                            throw new AssertionError("Sponge snapshot/cleanup was bypassed");
                        }
                    }
                    cases++;
                }
        verifyDenseRemovalAcrossPacketBoundary(false);
        verifyDenseRemovalAcrossPacketBoundary(true);
        verifySkyOnlySection();
        verifyLateNeighbour();
        BlockEventProbe.verify();
        if (!Boolean.getBoolean("issue24.sponge") && !Boolean.getBoolean("pulsar.overwrittenChunkUpdate")) {
            verifyCanonicalInitialSync();
            SectionPacketProbe.verify();
        }
        System.out.println("PACKET_SCALAR_SEAMS_PASS cases=2");
        if (Boolean.getBoolean("pulsar.overwrittenChunkUpdate"))
            verifyOverwrittenChunkUpdate();
        System.out.println("PACKET_LIGHT_PASS cases=" + cases + " sponge=" + Boolean.getBoolean("issue24.sponge"));
    }

    public static void recordForwardedPacket(Packet<?> packet) {
        if (packet instanceof ChunkPacketCoordinates chunk)
            FORWARDED_CHUNK_PACKETS.add(chunk.pulsar$fullChunk());
    }

    private static void verifySkyOnlySection() throws Exception {
        ClientWorld server = world(true, ClientWorld.class);
        ClientWorld client = world(true, ClientWorld.class);
        var remote = World.class.getDeclaredField("isRemote");
        remote.setAccessible(true);
        remote.setBoolean(client, true);
        server.manager = new WorldLightManager(server, true, true);
        client.manager = new WorldLightManager(client, true, true);
        try {
            Chunk source = new Chunk(server, 0, 0);
            var roof = new ExtendedBlockStorage(80, true);
            roof.set(8, 0, 8, Blocks.STONE.getDefaultState());
            source.getBlockStorageArray()[5] = roof;
            server.manager.registerChunk(source);
            new ScalarSkyEngine(server, WorldHeightContext.VANILLA)
                .light(source, PulsarEngine.getEmptySectionsForChunk(source), false);
            ((PulsarChunk) source).pulsar$setLightReady(true);
            BlockPos below = new BlockPos(8, 79, 8);
            if (source.getLightFor(EnumSkyBlock.SKY, below) != 14 || source.getLightSubtracted(below, 4) != 10)
                throw new AssertionError("Combined gameplay light lost the shadow under the stone");
            Chunk copy = new Chunk(client, 0, 0);
            for (int mask : new int[]{0xffff, 1 << 4}) {
                SPacketChunkData packet = new SPacketChunkData(source, mask);
                if ((packet.getExtractedSize() & (1 << 4)) == 0 || source.getBlockStorageArray()[4] != null)
                    throw new AssertionError("Sky-only light must use packet-local section storage");
                receive(copy, packet);
                drain(client.manager);
                if (copy.getLightFor(EnumSkyBlock.SKY, below) != 14)
                    throw new AssertionError("Client lost lateral skylight below the section boundary");
            }
        } finally {
            client.pulsar$shutdown();
            server.pulsar$shutdown();
        }
    }

    private static final class WatchedEntries extends PlayerChunkMap {

        private RecordingEntry entry;
        private List<ChunkPos> visits;
        private WatchedEntries() {
            super(null);
        }
        @Override
        public PlayerChunkMapEntry getEntry(int x, int z) {
            if (this.visits != null)
                this.visits.add(new ChunkPos(x, z));
            return x == 0 && z == 0 ? this.entry : null;
        }

    }

    private static final class PacketConnection extends NetHandlerPlayServer {

        private List<SPacketChunkData> packets;
        private PacketConnection() {
            super(null, null, null);
        }
        @Override
        public void sendPacket(Packet<?> packet) {
            this.packets.add((SPacketChunkData) packet);
        }

    }

    private static void verifyCanonicalInitialSync() throws Exception {
        ClientWorld server = world(false, ClientWorld.class);
        var client = world(false, CanonicalHandshake.ScalarWorld.class);
        setField(client, World.class, "isRemote", true);
        var minecraft = allocate(DedicatedServer.class);
        var players = allocate(DedicatedPlayerList.class);
        setField(players, PlayerList.class, "viewDistance", 3);
        minecraft.setPlayerList(players);
        setField(server, WorldServer.class, "server", minecraft);
        setField(minecraft, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
        var watchers = allocate(WatchedEntries.class);
        server.watchers = watchers;
        var player = allocate(EntityPlayerMP.class);
        player.world = server;
        var connection = allocate(PacketConnection.class);
        connection.packets = new ArrayList<>();
        connection.player = player;
        player.connection = connection;
        var link = new NetworkManager(EnumPacketDirection.SERVERBOUND) {

            @Override
            public boolean isChannelOpen() {
                return true;
            }

        };
        setField(connection, NetHandlerPlayServer.class, "netManager", link);
        var originalProxy = Pulsar.proxy;
        server.manager = manualBlockManager(server);
        client.manager = new WorldLightManager(client, false, true);
        try (var handshake = new CanonicalHandshake(client, player)) {
            Pulsar.proxy = handshake.proxy;
            Chunk source = new Chunk(server, 0, 0);
            server.manager.registerChunk(source);
            var stored = (PulsarChunk) source;
            SWMRNibbleArray block = stored.pulsar$getBlockNibbles()[WorldHeightContext.VANILLA.getLightSectionIndex(4)];
            block.set(8, 0, 8, 12);
            block.updateVisible();
            stored.pulsar$setLightReady(true);
            watchers.entry = allocate(RecordingEntry.class);
            setEntryField(watchers.entry, "chunk", source);
            setEntryField(watchers.entry, "players", List.of(player));
            setEntryField(watchers.entry, "sentToPlayers", true);
            watchers.visits = new ArrayList<>();
            RgbNetwork.canonicalHello(player);
            handshake.serverTick();
            if (!watchers.visits.isEmpty() || !connection.packets.isEmpty())
                throw new AssertionError("An unnegotiated SCALAR client started a canonical sync");

            server.manager.queueSampledBlockChange(1, 8, 1);
            if (server.manager.canSendUpdatedChunkLight(0, 0))
                throw new AssertionError("Ordinary updates must keep the bulk-block packet gate closed");
            handshake.negotiate();
            if (!watchers.visits.isEmpty() || !connection.packets.isEmpty())
                throw new AssertionError("Canonical hello did synchronous view-distance work");
            for (int i = 0; i < 50; i++) {
                int visits = watchers.visits.size(), packets = connection.packets.size();
                handshake.serverTick();
                if (watchers.visits.size() - visits > 32 || connection.packets.size() - packets > 64)
                    throw new AssertionError("Canonical initial sync exceeded its tick budget");
            }
            Set<ChunkPos> expected = new HashSet<>();
            for (int x = -3; x <= 3; x++)
                for (int z = -3; z <= 3; z++)
                    expected.add(new ChunkPos(x, z));
            if (watchers.visits.size() != expected.size() || !new HashSet<>(watchers.visits).equals(expected)
                || connection.packets.size() != 2)
                throw new AssertionError("Initial sync missed or repeated part of the view or its single watch");

            Chunk target = new Chunk(client, 0, 0);
            client.manager.registerChunk(target);
            var section = new ExtendedBlockStorage(64, false);
            target.getBlockStorageArray()[4] = section;
            section.getBlockLight().set(8, 0, 8, 3);
            assertLight(target, 8, 64, 8, 3);
            for (SPacketChunkData packet : connection.packets) {
                if (packet.isFullChunk())
                    throw new AssertionError("Canonical correction reset the client's chunk lifecycle");
                client.drawn = new BitSet();
                handshake.receive(packet);
                long sections = SECTIONS_IN_DATA ? 0x1ffff : packet.getExtractedSize();
                if (!client.drawn.equals(BitSet.valueOf(new long[]{sections})))
                    throw new AssertionError("A packet with sections " + BitSet.valueOf(new long[]{
                        packet.getExtractedSize()}) + " had the client draw " + client.drawn);
            }
            client.drawn = null;
            drain(client.manager);
            assertLight(target, 8, 64, 8, 12);
            // A restored chunk reports ready before its explicit edge batch has run.
            server.manager.queueChunkLoadInit(0, 0, source, PulsarEngine.getEmptySectionsForChunk(source));
            RgbNetwork.canonicalHello(player);
            for (int i = 0; i < 50; i++)
                handshake.serverTick();
            if (connection.packets.size() != 2)
                throw new AssertionError("Canonical initial sync skipped restored edge publication");
            drain(server.manager);
            server.manager.queueSampledBlockChange(1, 8, 1);
            handshake.serverTick();
            if (connection.packets.size() != 4)
                throw new AssertionError("Canonical sync remained blocked by a later ordinary edit");
            System.out.println("CANONICAL_INITIAL_SYNC_PASS coordinates=" + expected.size() + " packets=2");
        } finally {
            Pulsar.proxy = originalProxy;
            client.pulsar$shutdown();
            server.pulsar$shutdown();
        }
    }

    private static final class RecordingEntry extends PlayerChunkMapEntry {

        private List<SPacketChunkData> packets;
        private RecordingEntry() {
            super(null, 0, 0);
        }
        @Override
        public void sendPacket(Packet<?> packet) {
            this.packets.add((SPacketChunkData) packet);
        }

    }

    private static void verifyLateNeighbour() throws Exception {
        ClientWorld server = world(false, ClientWorld.class);
        server.manager = manualBlockManager(server);
        try {
            var watchers = allocate(WatchedEntries.class);
            server.watchers = watchers;
            var target = new Chunk(server, 0, 0);
            server.manager.registerChunk(target);
            var engine = new ScalarBlockEngine(server, WorldHeightContext.VANILLA);
            engine.light(target, PulsarEngine.getEmptySectionsForChunk(target), false);
            ((PulsarChunk) target).pulsar$setLightReady(true);
            target.setTerrainPopulated(true);
            target.setLightPopulated(true);
            var ticked = Chunk.class.getDeclaredField("ticked");
            ticked.setAccessible(true);
            ticked.setBoolean(target, true);
            RecordingEntry watcher = allocate(RecordingEntry.class);
            watchers.entry = watcher;
            watcher.packets = new ArrayList<>();
            setEntryField(watcher, "chunk", target);
            setEntryField(watcher, "players", List.of());
            if (!watcher.sendToPlayers() || !watcher.isSentToPlayers())
                throw new AssertionError("A missing neighbour blocked the first send at the view edge");

            Chunk dark = new Chunk(server, -1, 0);
            server.manager.registerChunk(dark);
            if (server.manager.areNeighboursLightReady(0, 0))
                throw new AssertionError("A loaded neighbour with unfinished light passed the send gate");
            engine.light(dark, PulsarEngine.getEmptySectionsForChunk(dark), false);
            ((PulsarChunk) dark).pulsar$setLightReady(true);
            server.manager.processDeferredChunkUpdates();
            if (!watcher.packets.isEmpty())
                throw new AssertionError("Unchanged light triggered a boundary refresh");

            Chunk lamp = new Chunk(server, 1, 0);
            var lamps = new ExtendedBlockStorage(64, false);
            lamps.set(0, 7, 8, Blocks.GLOWSTONE.getDefaultState());
            lamp.getBlockStorageArray()[4] = lamps;
            server.manager.registerChunk(lamp);
            engine.light(lamp, PulsarEngine.getEmptySectionsForChunk(lamp), false);
            ((PulsarChunk) lamp).pulsar$setLightReady(true);
            server.manager.queueChunkLoadInit(1, 0, lamp, PulsarEngine.getEmptySectionsForChunk(lamp));
            server.manager.processDeferredChunkUpdates();
            if (!watcher.packets.isEmpty())
                throw new AssertionError("Seam correction skipped a restored neighbour's edge batch");
            drain(server.manager);
            lamps.set(0, 7, 8, Blocks.AIR.getDefaultState());
            server.manager.queueSampledBlockChange(16, 71, 8);
            server.manager.processDeferredChunkUpdates();
            server.manager.processDeferredChunkUpdates();
            BlockPos seam = new BlockPos(15, 71, 8);
            if (target.getLightSubtracted(seam, 0) != 14 || watcher.packets.size() != 1)
                throw new AssertionError("A late light source did not refresh its already-sent neighbour");
            SPacketChunkData correction = watcher.packets.get(0);
            if (correction.isFullChunk() || correction.getExtractedSize() != 0x38)
                throw new AssertionError("Boundary refresh should only replace the three affected sections");
            Chunk copy = new Chunk(server, 0, 0);
            receive(copy, correction);
            if (copy.getBlockStorageArray()[4].getBlockLight().get(15, 7, 8) != 14)
                throw new AssertionError("Boundary correction lost light crossing into an absent section");
            server.manager.publishContextualLight();
            server.manager.processDeferredChunkUpdates(); // Capture the outstanding removal.
            drain(server.manager);
            server.manager.queueSampledBlockChange(2, 8, 1); // Another batch must not prolong the wait.
            server.manager.processDeferredChunkUpdates();
            if (watcher.packets.size() != 2 || target.getLightSubtracted(seam, 0) != 0)
                throw new AssertionError("Seam correction lost an overlapping ordinary light publication");
            receive(copy, watcher.packets.get(1));
            if (copy.getBlockStorageArray()[4].getBlockLight().get(15, 7, 8) != 0)
                throw new AssertionError("Client retained the light that the ordinary edit removed");
        } finally {
            server.pulsar$shutdown();
        }
    }

    /** Deterministic server queues. The fixture advances each worker explicitly through drain(). */
    static WorldLightManager manualBlockManager(World world) throws Exception {
        setField(world, World.class, "isRemote", true);
        try {
            return new WorldLightManager(world, false, true);
        } finally {
            setField(world, World.class, "isRemote", false);
        }
    }

    private static void verifyOverwrittenChunkUpdate() throws Exception {
        ClientWorld world = world(false, ClientWorld.class);
        var remote = World.class.getDeclaredField("isRemote");
        remote.setAccessible(true);
        remote.setBoolean(world, true);
        world.manager = new WorldLightManager(world, false, true);
        try {
            Chunk chunk = new Chunk(world, 0, 0);
            PlayerChunkMapEntry entry = allocate(PlayerChunkMapEntry.class);
            setEntryField(entry, "chunk", chunk);
            setEntryField(entry, "players", List.of());
            setEntryField(entry, "changedSectionFilter", 0xffff);

            entry.update();
            if (!FORWARDED_CHUNK_PACKETS.equals(List.of(false, false)))
                throw new AssertionError("An overwritten update sent " + FORWARDED_CHUNK_PACKETS);
            FORWARDED_CHUNK_PACKETS.clear();
            entry.sendPacket(new SPacketChunkData(chunk, 0xffff));
            if (!FORWARDED_CHUNK_PACKETS.equals(List.of(true)))
                throw new AssertionError("An ordinary full send was replaced: " + FORWARDED_CHUNK_PACKETS);
            System.out.println("OVERWRITTEN_CHUNK_UPDATE_PASS");
        } finally {
            world.pulsar$shutdown();
        }
    }

    private static void setEntryField(PlayerChunkMapEntry target, String name, Object value) throws Exception {
        setField(target, PlayerChunkMapEntry.class, name, value);
    }

    static void setField(Object target, Class<?> type, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void verifyDenseRemovalAcrossPacketBoundary(boolean keepLamp) throws Exception {
        World server = world(false);
        ClientWorld client = world(false, ClientWorld.class);
        var remote = World.class.getDeclaredField("isRemote");
        remote.setAccessible(true);
        remote.setBoolean(client, true);
        client.manager = new WorldLightManager(client, false, true);
        try {
            for (int cx = -1; cx <= 2; ++cx) {
                for (int cz = -1; cz <= 2; ++cz) {
                    receive(new Chunk(client, cx, cz),
                        new SPacketChunkData(litChunk(server, cx, cz, true, keepLamp), 0xffff));
                }
            }
            drain(client.manager);
            var neighbor = client.manager.getLoadedChunk(2, 0);
            var edge = new BlockPos(32, 64, 8);
            if (neighbor.getLightFor(EnumSkyBlock.BLOCK, edge) != 14)
                throw new AssertionError("Dense packet fixture did not light its neighbor");
            client.markedNeighborForRender = false;
            updatePlate(server, client.manager, false, keepLamp);
            assertLight(neighbor, edge.getX(), edge.getY(), edge.getZ(), keepLamp ? 9 : 0);
            if (!client.markedNeighborForRender)
                throw new AssertionError("Neighbor lighting changed without marking its render section");
            assertField(client.manager, false, keepLamp);
            updatePlate(server, client.manager, true, keepLamp);
            assertField(client.manager, true, keepLamp);
            updatePlate(server, client.manager, false, keepLamp);
            assertField(client.manager, false, keepLamp);
        } finally {
            client.pulsar$shutdown();
        }
    }

    private static void updatePlate(World server, WorldLightManager manager, boolean plate, boolean keepLamp) {
        for (int cx = 0; cx <= 1; ++cx)
            for (int cz = 0; cz <= 1; ++cz)
                receive(manager.getLoadedChunk(cx, cz),
                    new SPacketChunkData(litChunk(server, cx, cz, plate, keepLamp), 1 << 4));
        drain(manager);
    }

    private static void assertField(WorldLightManager manager, boolean plate, boolean keepLamp) {
        for (int x = -16; x < 48; ++x) {
            for (int z = -16; z < 48; ++z) {
                var target = manager.getLoadedChunk(x >> 4, z >> 4);
                for (int y = 50; y <= 78; ++y)
                    assertLight(target, x, y, z, fixtureLevel(x, y, z, plate, keepLamp));
            }
        }
    }

    private static Chunk litChunk(World world, int cx, int cz, boolean plate, boolean keepLamp) {
        Chunk chunk = new Chunk(world, cx, cz);
        if (plate && cx >= 0 && cx <= 1 && cz >= 0 && cz <= 1) {
            var section = new ExtendedBlockStorage(64, false);
            chunk.getBlockStorageArray()[4] = section;
            for (int x = 0; x < 16; ++x)
                for (int z = 0; z < 16; ++z)
                    section.set(x, 0, z, Blocks.GLOWSTONE.getDefaultState());
        } else if (keepLamp && cx == 2 && cz == 0) {
            var section = new ExtendedBlockStorage(64, false);
            chunk.getBlockStorageArray()[4] = section;
            section.set(6, 0, 8, Blocks.GLOWSTONE.getDefaultState());
        }
        var light = (PulsarChunk) chunk;
        var nibbles = light.pulsar$getBlockNibbles();
        for (int y = 50; y <= 78; ++y) {
            var nibble = nibbles[WorldHeightContext.VANILLA.getLightSectionIndex(y >> 4)];
            for (int x = cx << 4; x < (cx + 1) << 4; ++x) {
                for (int z = cz << 4; z < (cz + 1) << 4; ++z) {
                    int level = fixtureLevel(x, y, z, plate, keepLamp);
                    if (level > 0)
                        nibble.set(x, y, z, level);
                }
            }
        }
        for (var nibble : nibbles)
            nibble.updateVisible();
        light.pulsar$setLightReady(true);
        return chunk;
    }

    private static int fixtureLevel(int x, int y, int z, boolean plate, boolean keepLamp) {
        int plateDistance = Math.max(0, Math.max(-x, x - 31)) + Math.max(0, Math.max(-z, z - 31));
        int lampDistance = Math.abs(x - 38) + Math.abs(z - 8);
        int horizontalDistance = Math.min(plate ? plateDistance : 15, keepLamp ? lampDistance : 15);
        return Math.max(0, 15 - Math.abs(y - 64) - horizontalDistance);
    }

    private static void assertLight(Chunk chunk, int x, int y, int z, int expected) {
        var pos = new BlockPos(x, y, z);
        int actual = chunk.getLightFor(EnumSkyBlock.BLOCK, pos);
        if (actual != expected)
            throw new AssertionError("Block light at " + pos + ": " + actual + " != " + expected);
    }

    static PacketBuffer receive(Chunk target, SPacketChunkData packet) {
        sectionsInData = packet.getExtractedSize();
        var data = packet.getReadBuffer();
        target.read(data, SECTIONS_IN_DATA && !packet.isFullChunk() ? 0 : sectionsInData, packet.isFullChunk());
        return data;
    }

    private static void drain(WorldLightManager manager) {
        for (int i = 0; i < 32 && manager.hasUpdates(); i++)
            manager.processClientRenderUpdates();
        if (manager.hasUpdates())
            throw new AssertionError("Client light queue did not drain");
        manager.processClientRenderUpdates();
    }

    private static World world(boolean sky) throws Exception {
        return world(sky, WorldServer.class);
    }

    static <T extends World> T world(boolean sky, Class<T> type) throws Exception {
        T world = allocate(type);
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProvider() {

            public DimensionType getDimensionType() {
                return DimensionType.OVERWORLD;
            }
            public boolean hasSkyLight() {
                return sky;
            }

        });
        var info = World.class.getDeclaredField("worldInfo");
        info.setAccessible(true);
        info.set(world,
            new WorldInfo(new WorldSettings(1L, GameType.CREATIVE, false, false, WorldType.FLAT), "packet-probe"));
        return world;
    }

    static <T> T allocate(Class<T> type) throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }

}
