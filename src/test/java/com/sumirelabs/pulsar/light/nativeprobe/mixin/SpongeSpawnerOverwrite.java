/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe.mixin;

import java.util.HashSet;
import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.WorldEntitySpawner;
import net.minecraft.world.WorldServer;

/**
 * Reproduces how SpongeCommon stable-7 WorldEntitySpawnerMixin replaces the vanilla spawner: an @Overwrite at the
 * default priority that keeps its own candidates and looks up the spawn point inside its spawn loop.
 * Original: https://github.com/SpongePowered/SpongeCommon/blob/stable-7/src/main/java/org/spongepowered/common/mixin/core/world/WorldEntitySpawnerMixin.java
 */
@Mixin(WorldEntitySpawner.class)
public abstract class SpongeSpawnerOverwrite {

    @Unique private final Set<ChunkPos> pulsarTest$eligibleSpawnChunks = new HashSet<ChunkPos>();

    /** @author Pulsar @reason Simulate SpongeForge replacing the vanilla spawner (issue #38). */
    @Overwrite
    public int findChunksForSpawning(WorldServer world, boolean spawnHostileMobs, boolean spawnPeacefulMobs,
        boolean spawnOnSetTickRate) {
        this.pulsarTest$eligibleSpawnChunks.clear();
        for (int x = 0; x < 3; ++x)
            this.pulsarTest$eligibleSpawnChunks.add(new ChunkPos(x, 0));
        int spawned = 0;
        for (ChunkPos chunk : this.pulsarTest$eligibleSpawnChunks)
            if (world.getSpawnPoint().distanceSq(chunk.getXStart(), 64, chunk.getZStart()) >= 0)
                ++spawned;
        return spawned;
    }

}
