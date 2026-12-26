/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import com.sumirelabs.pulsar.api.PositionalColoredLightSource;
import com.sumirelabs.pulsar.rgb.RgbContextualLightManager;
import com.sumirelabs.pulsar.rgb.RgbNetwork;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

final class RgbFailureProbe {

    private static final class Source extends Block implements PositionalColoredLightSource {

        boolean broken = true;
        int calls, color = 0x900;
        /** Stands for looking something up through the world. */
        Runnable lookUp = () -> {
        };
        Source() {
            super(Material.ROCK);
            setLightLevel(.6f);
        }
        public int getColoredLightEmission(IBlockAccess world, BlockPos pos, IBlockState state) {
            calls++;
            lookUp.run();
            if (broken)
                throw new NullPointerException("missing tile");
            return color;
        }

    }
    static void verify(MultipartLightProbe.ProbeWorld world) throws Exception {
        var source = new Source();
        var state = source.getDefaultState();
        world.chunk.getBlockStorageArray()[4].set(8, 0, 8, state);
        world.manager.queueBlockChange(8, 64, 8);
        world.manager.publishContextualLight();
        check((RgbContextualLightManager.properties(world, state, 8, 64, 8) & 0xFFF) == 0,
            "Failed replacement became full white");
        for (int i = 0; i < 100; i++)
            world.manager.publishContextualLight();
        check(source.calls < 12, "RGB callback was retried every tick");
        MultipartLightProbe.clearQueues(world.manager);
        ((PulsarChunk) world.chunk).pulsar$setLightReady(true);
        check(world.manager.canSendUpdatedChunkLight(0, 0), "Permanent callback failure hid the chunk from players");
        var saved = new net.minecraft.nbt.NBTTagCompound();
        new LightDataSerializer()
            .onChunkSave(new net.minecraftforge.event.world.ChunkDataEvent.Save(world.chunk, saved));
        check(!saved.hasKey("PulsarLight"), "Degraded sample persisted as a valid cache");
        source.broken = false;
        for (int i = 0; i < 33; i++)
            world.manager.publishContextualLight();
        check((RgbContextualLightManager.properties(world, state, 8, 64, 8) & 0xFFF) == 0x900,
            "RGB source did not recover");
        source.broken = true;
        source.color = 0x090;
        world.manager.publishContextualLight();
        check((RgbContextualLightManager.properties(world, state, 8, 64, 8) & 0xFFF) == 0x900,
            "Failure replaced last good RGB");
        // A working source is sampled when its change is reported, before the end-of-tick publication.
        var placed = new Source();
        placed.broken = false;
        placed.color = 0x00F;
        var placedState = placed.getDefaultState();
        world.chunk.getBlockStorageArray()[4].set(4, 0, 4, placedState);
        world.manager.queueBlockChange(4, 64, 4);
        check((RgbContextualLightManager.properties(world, placedState, 4, 64, 4) & 0xFFF) == 0x00F,
            "Placed RGB source waited for the end of the tick");
        check(!world.manager.canSendUpdatedChunkLight(0, 0), "Placed RGB source lost its end-of-tick recheck");
        placed.color = 0x0F0; // e.g. its TileEntity was configured after placement
        world.manager.publishContextualLight();
        check((RgbContextualLightManager.properties(world, placedState, 4, 64, 4) & 0xFFF) == 0x0F0,
            "End-of-tick recheck did not replace the early sample");
        verifyUnloads(world, placed);
        world.manager.unregisterChunk(0, 0);
        for (int i = 0; i < 40; i++)
            world.manager.publishContextualLight();
    }
    /** Neither asking blocks for their color nor colors waiting to be sent cancel the unload of a chunk. */
    private static void verifyUnloads(MultipartLightProbe.ProbeWorld world, Source source) throws Exception {
        source.lookUp = () -> world.chunk.unloadQueued = false;
        for (boolean broken : new boolean[]{false, true}) {
            source.broken = broken;
            int calls = source.calls;
            world.chunk.unloadQueued = true;
            world.manager.queueBlockChange(4, 64, 4);
            world.manager.publishContextualLight();
            check(source.calls > calls, "RGB source was not asked");
            check(world.chunk.unloadQueued, "RGB source cancelled an unload, broken: " + broken);
        }
        source.broken = false;
        source.lookUp = () -> {
        };
        var loaded = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Chunk>();
        loaded.put(net.minecraft.util.math.ChunkPos.asLong(0, 0), world.chunk);
        var provider = MultipartLightProbe.inert(ChunkProviderServer.class);
        MultipartLightProbe.set(ChunkProviderServer.class, provider, "loadedChunks", loaded);
        MultipartLightProbe.set(World.class, world, "chunkProvider", provider);
        ((PulsarChunk) world.chunk).pulsar$setLightReady(false); // The colors have to wait.
        RgbNetwork.changed(world.chunk);
        new RgbNetwork().tick(new TickEvent.WorldTickEvent(Side.SERVER, TickEvent.Phase.END, world));
        check(world.chunk.unloadQueued, "Waiting colors cancelled an unload");
        MultipartLightProbe.set(World.class, world, "chunkProvider", null);
        ((PulsarChunk) world.chunk).pulsar$setLightReady(true);
        world.chunk.unloadQueued = false;
    }
    private static void check(boolean ok, String message) {
        if (!ok)
            throw new AssertionError(message);
    }

}
