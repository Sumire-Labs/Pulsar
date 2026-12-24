/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.SPacketBlockAction;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Runs the real event queue of a world whose block changes wait for light, and watches what leaves in which order. */
final class BlockEventProbe {

    private static final BlockPos POS = new BlockPos(8, 64, 8);

    private static final class EventWorld extends WorldServer implements PulsarWorld, ExtendedWorld {

        private WorldLightManager manager;
        private PlayerChunkMap watchers;
        private EventWorld() {
            super(null, null, null, 0, null);
        }
        public WorldLightManager pulsar$getLightManager() {
            return manager;
        }
        @Override
        public PlayerChunkMap getPlayerChunkMap() {
            return watchers;
        }
        @Override
        public IBlockState getBlockState(BlockPos pos) {
            return manager.getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4).getBlockState(pos);
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return manager.getLoadedChunk(x, z);
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return manager.hasChunkPendingLight(x, z);
        }
        public void pulsar$shutdown() {
            manager.shutdown();
        }
        public void pulsar$flushLightUpdates() {}

    }

    private static final class Watchers extends PlayerChunkMap {

        private PlayerChunkMapEntry entry;
        private Watchers() {
            super(null);
        }
        @Override
        public PlayerChunkMapEntry getEntry(int x, int z) {
            return x == 0 && z == 0 ? entry : null;
        }

    }

    private static final class Entry extends PlayerChunkMapEntry {

        private Chunk chunk;
        private List<String> sent;
        private Entry() {
            super(null, 0, 0);
        }
        @Override
        public Chunk getChunk() {
            return chunk;
        }
        @Override
        public void update() {
            sent.add("blocks");
        }

    }

    private static final class Players extends DedicatedPlayerList {

        private List<String> sent;
        private Players() {
            super(null);
        }
        @Override
        public void sendToAllNearExcept(EntityPlayer except, double x, double y, double z, double radius,
            int dimension, Packet<?> packet) {
            check(packet instanceof SPacketBlockAction && radius == 64 && x == POS.getX() && y == POS.getY()
                && z == POS.getZ(), "Unexpected packet");
            var event = (SPacketBlockAction) packet;
            check(event.getBlockPosition().equals(POS), "Event moved");
            sent.add("event " + event.getData1() + "/" + event.getData2());
        }

    }

    private static final class Machine extends Block {

        private final List<Integer> ran = new ArrayList<>();
        private Runnable onEvent;
        private Machine() {
            super(Material.IRON);
        }
        @Override
        public boolean eventReceived(IBlockState state, World world, BlockPos pos, int id, int param) {
            ran.add(id);
            if (onEvent != null)
                onEvent.run();
            return param >= 0;
        }

    }

    private final EventWorld world;
    private final Chunk chunk;
    private final Machine machine = new Machine();
    private final List<String> sent = new ArrayList<>();
    private long tick = 100;

    private BlockEventProbe() throws Exception {
        world = PacketLightProbe.world(false, EventWorld.class);
        world.manager = PacketLightProbe.manualBlockManager(world);
        var queues = Class.forName("net.minecraft.world.WorldServer$ServerBlockEventList");
        var create = queues.getDeclaredConstructor();
        create.setAccessible(true);
        Object pair = Array.newInstance(queues, 2);
        Array.set(pair, 0, create.newInstance());
        Array.set(pair, 1, create.newInstance());
        PacketLightProbe.setField(world, WorldServer.class, "blockEventQueue", pair);
        var server = PacketLightProbe.allocate(DedicatedServer.class);
        var players = PacketLightProbe.allocate(Players.class);
        players.sent = sent;
        server.setPlayerList(players);
        PacketLightProbe.setField(world, WorldServer.class, "server", server);
        chunk = new Chunk(world, 0, 0);
        chunk.getBlockStorageArray()[4] = new ExtendedBlockStorage(64, false);
        world.manager.registerChunk(chunk);
        ((PulsarChunk) chunk).pulsar$setLightReady(true);
        var watchers = PacketLightProbe.allocate(Watchers.class);
        var entry = PacketLightProbe.allocate(Entry.class);
        entry.chunk = chunk;
        entry.sent = sent;
        watchers.entry = entry;
        world.watchers = watchers;
    }

    static void verify() throws Exception {
        var probe = new BlockEventProbe();
        try {
            probe.run();
        } finally {
            probe.world.manager.shutdown();
        }
        System.out.println("BLOCK_EVENT_ORDER_PASS");
    }

    private void run() throws Exception {
        place(machine);
        tick(1);
        expect("nothing waits", "event 1/0");

        place(machine);
        change(true);
        tick(2, 3);
        expect("the light is unfinished");
        check(machine.ran.equals(List.of(1, 2, 3)), "The server ran its events late: " + machine.ran);
        tick();
        expect("the light is still unfinished");
        drain();
        tick(4);
        expect("the light is finished", "blocks", "event 2/0", "event 3/0", "event 4/0");

        change(false);
        tick(5);
        expect("changes that need no light", "blocks", "event 5/0");

        change(true);
        tick(6);
        place(Blocks.STONE);
        drain();
        tick();
        expect("the machine is gone", "blocks");

        place(machine);
        change(true);
        machine.onEvent = () -> set(Blocks.STONE);
        tick(7);
        machine.onEvent = null;
        expect("the event moves its own block", "event 7/0");
        drain();
        tick();
        expect("the moved block", "blocks");

        place(machine);
        change(true);
        tick(8);
        world.manager.unregisterChunk(0, 0);
        world.manager.registerChunk(chunk);
        change(true);
        drain();
        tick();
        expect("events of an unloaded chunk", "blocks");
    }

    /** What a world tick does with block changes and events, in its order. */
    private void tick(int... events) throws Exception {
        world.getWorldInfo().setWorldTotalTime(++tick);
        world.manager.processDeferredChunkUpdates();
        for (int event : events)
            world.addBlockEvent(POS, machine, event, 0);
        var send = WorldServer.class.getDeclaredMethod("sendQueuedBlockEvents");
        send.setAccessible(true);
        send.invoke(world);
        world.manager.processDeferredChunkUpdates();
    }

    private void set(Block block) {
        chunk.getBlockStorageArray()[4].set(8, 0, 8, block.getDefaultState());
    }

    private void place(Block block) {
        set(block);
        sent.clear();
    }

    /** The watchers of the chunk are due an update that waits, with light for whole sections. */
    private void change(boolean needsLight) {
        world.manager.queueSampledBlockChange(8, 64, 8);
        if (!needsLight)
            drain();
        world.manager.deferChunkPacketUpdate(chunk, needsLight);
    }

    private void drain() {
        for (int i = 0; i < 64 && world.manager.hasUpdates(); i++)
            world.manager.processClientRenderUpdates();
        check(!world.manager.hasUpdates(), "The light did not finish");
    }

    private void expect(String when, String... order) {
        check(sent.equals(List.of(order)), when + ": sent " + sent + " instead of " + List.of(order));
        sent.clear();
    }

    private static void check(boolean value, String message) {
        if (!value)
            throw new AssertionError(message);
    }

}
