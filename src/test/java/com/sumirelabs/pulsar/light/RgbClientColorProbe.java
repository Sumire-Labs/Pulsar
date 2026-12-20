/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;
import com.sumirelabs.pulsar.proxy.IProxy;
import com.sumirelabs.pulsar.rgb.RgbChunk;
import com.sumirelabs.pulsar.rgb.RgbClient;
import com.sumirelabs.pulsar.rgb.RgbNetwork;
import com.sumirelabs.pulsar.rgb.RgbSnapshot;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * A client of a server without Pulsar colors the chunks it receives. The brightness stays what that server sent,
 * even where this instance would project RGB maximum light on a server of its own, and nothing is saved or sent.
 */
final class RgbClientColorProbe {

    private static final int X = 8, Y = 68, Z = 8;
    // Not what a torch gives: it shows whose brightness the client kept.
    private static final int SERVER_LIGHT = 7;
    private static final class ClientWorld extends MultipartLightProbe.ProbeWorld {

        @Override
        public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {}

    }
    static void verify() throws Exception {
        IProxy previous = Pulsar.proxy;
        List<String> computed = new ArrayList<>();
        var serverSendsNoColors = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            Pulsar.proxy = new IProxy() {

                @Override
                public boolean clientComputesColors() {
                    return serverSendsNoColors.get();
                }
                @Override
                public void computedRgb(Chunk chunk, boolean sky) {
                    computed.add((sky ? "sky " : "block ") + chunk.x + "," + chunk.z);
                }

            };
            ClientWorld world = world();
            check(world.manager.computesClientColors(), "Client of a server without colors does not compute them");
            ClientWorld roofed = world();
            serverSendsNoColors.set(false);
            ClientWorld served = world();
            check(!served.manager.computesClientColors(), "Client of a server with colors computes them too");
            try {
                verifyAuthority(world, served);
                verifyReceivedChunk(world, computed);
                verifyTintedSky(roofed);
            } finally {
                world.manager.shutdown();
                roofed.manager.shutdown();
                served.manager.shutdown();
            }
        } finally {
            Pulsar.proxy = previous;
        }
    }
    private static void verifyAuthority(ClientWorld world, ClientWorld served) throws Exception {
        var active = RgbClient.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(null, true);
        try {
            check(served.manager.usesAuthoritativeClientLight(false), "Server colors are no longer authoritative");
            check(!world.manager.usesAuthoritativeClientLight(false), "Client colors stopped its own block light");
        } finally {
            active.setBoolean(null, false);
        }
    }
    private static void verifyReceivedChunk(ClientWorld world, List<String> computed) throws Exception {
        Chunk chunk = new Chunk(world, 0, 0);
        world.chunk = chunk;
        var section = new ExtendedBlockStorage(Y & ~15, true);
        chunk.getBlockStorageArray()[Y >> 4] = section;
        section.set(X, Y & 15, Z, Blocks.TORCH.getDefaultState());
        for (int i = 0; i < 4096; i++) {
            section.getBlockLight().set(i & 15, i >> 8, i >> 4 & 15, SERVER_LIGHT);
            section.getSkyLight().set(i & 15, i >> 8, i >> 4 & 15, 15);
        }
        receive(world, chunk);
        drain(world);

        int torch = BlockLightColors.emission(Blocks.TORCH.getDefaultState(), 14);
        RgbSnapshot block = ((RgbChunk) chunk).pulsar$getRgbSnapshot();
        check(block != null, "Received chunk has no client colors");
        int color = block.get(X + 2, Y, Z);
        check(color == fade(torch, 2), String.format("Client color %03X, expected %03X", color, fade(torch, 2)));
        check(block.canonical(X + 2, Y, Z) == SERVER_LIGHT, "Snapshot brightness is not the server's");
        check(section.getBlockLight().get(X + 2, Y & 15, Z) == SERVER_LIGHT, "Client colors changed the block light");
        RgbSnapshot sky = ((RgbChunk) chunk).pulsar$getRgbSkySnapshot();
        check(sky != null && sky.get(X + 2, Y, Z) == 0xFFF && sky.canonical(X + 2, Y, Z) == 15,
            "Open sky is not white");
        check(computed.contains("block 0,0") && computed.contains("sky 0,0"),
            "Computed snapshots did not reach the client: " + computed);

        // The client relights its own edits.
        section.set(X, Y & 15, Z, Blocks.AIR.getDefaultState());
        world.manager.queueBlockChange(X, Y, Z);
        drain(world);
        block = ((RgbChunk) chunk).pulsar$getRgbSnapshot();
        check(block.get(X + 2, Y, Z) == 0, String.format("Removed torch left color %03X", block.get(X + 2, Y, Z)));
        check(block.canonical(X + 2, Y, Z) == section.getBlockLight().get(X + 2, Y & 15, Z),
            "Snapshot brightness fell out of step with block light");

        var dirty = RgbNetwork.class.getDeclaredField("DIRTY");
        dirty.setAccessible(true);
        check(((Map<?, ?>) dirty.get(null)).get(world) == null, "Client colors were queued for sending");
        System.out.printf("RGB_CLIENT_COLORS_PASS torch=%03X near=%03X brightness=%d%n", torch, color,
            SERVER_LIGHT);
    }
    /** Stained glass passes vanilla sky light unchanged; only the client's own colors show its tint. */
    private static void verifyTintedSky(ClientWorld world) throws Exception {
        com.sumirelabs.pulsar.api.BlockLightFilters.freeze();
        var red = Blocks.STAINED_GLASS.getStateFromMeta(net.minecraft.item.EnumDyeColor.RED.getMetadata());
        check(com.sumirelabs.pulsar.api.RgbStateProperties.filter(com.sumirelabs.pulsar.api.RgbStateProperties.of(red))
            != 0, "Red glass has no filter");
        Chunk chunk = new Chunk(world, 0, 0);
        world.chunk = chunk;
        var section = new ExtendedBlockStorage(Y & ~15, true);
        chunk.getBlockStorageArray()[Y >> 4] = section;
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                section.set(x, 15, z, red);
        for (int i = 0; i < 4096; i++)
            section.getSkyLight().set(i & 15, i >> 8, i >> 4 & 15, 15);
        receive(world, chunk);
        drain(world);
        RgbSnapshot sky = ((RgbChunk) chunk).pulsar$getRgbSkySnapshot();
        check(sky != null, "Roofed chunk has no client sky colors");
        int under = sky.get(X, Y, Z);
        int r = under >>> 8 & 15, g = under >>> 4 & 15, b = under & 15;
        check(r > g && r > b, String.format("Red glass did not tint the client's sky light: %03X", under));
        check(sky.canonical(X, Y, Z) == 15, "Tinted sky changed the server's sky brightness");
        check(section.getSkyLight().get(X, Y & 15, Z) == 15, "Client colors changed the sky light");
        System.out.printf("RGB_CLIENT_SKY_PASS under=%03X brightness=%d%n", under, sky.canonical(X, Y, Z));
    }
    /** What Chunk.read leaves on a client before the first light task. */
    private static void receive(ClientWorld world, Chunk chunk) {
        var height = WorldUtil.getHeightContext(world);
        ChunkLightHelper.wrapVanillaBlock(height, ((PulsarChunk) chunk).pulsar$getBlockNibbles(),
            chunk.getBlockStorageArray());
        ChunkLightHelper.wrapVanillaSky(height, ((PulsarChunk) chunk).pulsar$getSkyNibbles(),
            chunk.getBlockStorageArray());
        world.manager.registerChunk(chunk);
        ((PulsarChunk) chunk).pulsar$setLightReady(true);
        world.manager.queueChunkLoadInit(chunk.x, chunk.z, chunk, PulsarEngine.getEmptySectionsForChunk(chunk));
    }
    private static void drain(ClientWorld world) {
        for (int i = 0; i < 500 && world.manager.hasUpdates(); i++)
            world.manager.processClientRenderUpdates();
        check(!world.manager.hasUpdates(), "Client light did not finish");
    }
    private static int fade(int color, int distance) {
        int result = 0;
        for (int shift = 0; shift <= 8; shift += 4)
            result |= Math.max(0, (color >>> shift & 15) - distance) << shift;
        return result;
    }
    private static ClientWorld world() throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        ClientWorld world = (ClientWorld) unsafe.getMethod("allocateInstance", Class.class)
            .invoke(singleton.get(null), ClientWorld.class);
        world.owner = Thread.currentThread();
        set(world, "provider", new WorldProviderSurface());
        set(world, "worldInfo", new net.minecraft.world.storage.WorldInfo(new net.minecraft.nbt.NBTTagCompound()));
        set(world, "isRemote", true);
        world.manager = new WorldLightManager(world, true, true);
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
