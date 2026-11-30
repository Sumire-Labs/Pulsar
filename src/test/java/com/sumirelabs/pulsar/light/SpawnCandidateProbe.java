/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.List;
import java.util.Set;

import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldEntitySpawner;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldServer;
import net.minecraft.world.border.WorldBorder;
import net.minecraft.world.chunk.Chunk;

/** Stop the transformed vanilla spawner immediately after it has built this tick's candidates. */
final class SpawnCandidateProbe {

    private static final class CandidatesBuilt extends RuntimeException {
    }

    private static final class SpawnWorld extends WorldServer implements PulsarWorld {

        CandidateMap chunks;
        WorldBorder border;
        WorldLightManager manager;
        SpawnWorld() {
            super(null, null, null, 0, null);
        }
        public PlayerChunkMap getPlayerChunkMap() {
            return chunks;
        }
        public WorldBorder getWorldBorder() {
            return border;
        }
        public BlockPos getSpawnPoint() {
            throw new CandidatesBuilt();
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return manager.hasChunkPendingLight(x, z);
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return manager.getLoadedChunk(x, z);
        }
        public void pulsar$flushLightUpdates() {}
        public WorldLightManager pulsar$getLightManager() {
            return manager;
        }
        public void pulsar$shutdown() {}

    }

    private static final class CandidateMap extends PlayerChunkMap {

        SentEntry sent;
        CandidateMap() {
            super(null);
        }
        public PlayerChunkMapEntry getEntry(int x, int z) {
            return x >= 0 && x <= 3 && z == 0 ? sent : null;
        }

    }

    private static final class SentEntry extends PlayerChunkMapEntry {

        SentEntry() {
            super(null, 0, 0);
        }
        public boolean isSentToPlayers() {
            return true;
        }

    }

    private static final class Player extends EntityPlayerMP {

        Player() {
            super(null, null, null, null);
        }
        public boolean isSpectator() {
            return false;
        }

    }

    static void check() throws Exception {
        var world = allocate(SpawnWorld.class);
        world.border = new WorldBorder();
        world.chunks = allocate(CandidateMap.class);
        world.chunks.sent = allocate(SentEntry.class);
        var players = World.class.getDeclaredField("playerEntities");
        players.setAccessible(true);
        players.set(world, List.of(allocate(Player.class)));
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderSurface());
        world.manager = new WorldLightManager(world, false, true);
        try {
            for (int x = 0; x < 3; ++x) {
                Chunk chunk = new Chunk(world, x, 0);
                ((PulsarChunk) chunk).pulsar$setLightReady(x != 2);
                world.manager.registerChunk(chunk);
            }
            var field = WorldLightManager.class.getDeclaredField("blockQueue");
            field.setAccessible(true);
            synchronized (field.get(world.manager)) {
                // All four have been sent. 0 has an edit, 1 is settled, 2 is unready, 3 is detached.
                world.manager.queueSampledBlockChange(8, 64, 8);
                checkCandidates(world);
            }
        } finally {
            world.manager.shutdown();
        }
    }

    private static void checkCandidates(SpawnWorld world) throws Exception {
        var spawner = new WorldEntitySpawner();
        var candidates = WorldEntitySpawner.class.getDeclaredField("eligibleChunksForSpawning");
        candidates.setAccessible(true);
        try {
            spawner.findChunksForSpawning(world, true, true, true);
            throw new AssertionError("The spawner did not build its candidates");
        } catch (CandidatesBuilt expected) {
            if (!Set.of(new ChunkPos(1, 0)).equals(candidates.get(spawner)))
                throw new AssertionError("Wrong spawning candidates " + candidates.get(spawner));
        }
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }

}
