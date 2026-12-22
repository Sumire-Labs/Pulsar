/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldEntitySpawner;
import net.minecraft.world.WorldServer;

/** Run Pulsar's spawn filter beside a SpongeForge-style replacement of the vanilla spawner (issue #38). */
public final class SpongeSpawnerProbe {

    private SpongeSpawnerProbe() {}

    private static final class SpawnWorld extends WorldServer {

        int spawnLookups;
        SpawnWorld() {
            super(null, null, null, 0, null);
        }
        public BlockPos getSpawnPoint() {
            ++spawnLookups;
            return BlockPos.ORIGIN;
        }

    }

    public static void main(String[] args) throws Exception {
        // Loading the spawner applies both mixins. A rejected injection fails here, as on the reporter's server.
        var spawner = new WorldEntitySpawner();
        var world = allocate(SpawnWorld.class);
        int spawned = spawner.findChunksForSpawning(world, true, true, true);
        if (spawned != 3 || world.spawnLookups != 3)
            throw new AssertionError("Sponge's spawner did not run: spawned=" + spawned + " lookups="
                + world.spawnLookups);
        System.out.println("SPONGE_SPAWNER_PASS spawned=" + spawned);
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }

}
