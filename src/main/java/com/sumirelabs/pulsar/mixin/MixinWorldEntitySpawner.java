/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import java.util.Iterator;
import java.util.Set;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.WorldEntitySpawner;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

/**
 * Skip mob spawning in chunks whose Pulsar BFS hasn't completed yet.
 *
 * <p>Mirrors Hodgepodge's {@code MixinSpawnerAnimals_optimizeSpawning}
 * Supernova-aware skip (1.7.10) but inlined into Pulsar so we don't need
 * Hodgepodge as a runtime dependency on 1.12.2.
 *
 * <p>Without this, mobs may spawn during the brief window where a chunk has
 * been registered with Pulsar but its initial light pass hasn't run yet,
 * causing peaceful mobs to appear in caves and similar artefacts.
 *
 * <p>SpongeForge replaces {@code findChunksForSpawning} with an {@code @Overwrite} at the default priority and
 * spawns from its own candidates, so this filter has nothing to remove there. Mixin rejects an injection at an
 * INVOKE in a method another mixin replaced unless the injecting mixin has the higher priority, hence 1001.
 */
@Mixin(value = WorldEntitySpawner.class, priority = 1001)
public abstract class MixinWorldEntitySpawner {

    @Shadow
    @Final private Set<ChunkPos> eligibleChunksForSpawning;

    // Vanilla clears and rebuilds the candidate set before looking up the spawn point. A replacement
    // without that lookup only loses this filter.
    @Inject(method = "findChunksForSpawning", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;getSpawnPoint()Lnet/minecraft/util/math/BlockPos;"), require = 0)
    private void pulsar$skipPendingLightChunks(final WorldServer worldServerIn,
        final boolean spawnHostileMobs,
        final boolean spawnPeacefulMobs,
        final boolean spawnOnSetTickRate,
        final CallbackInfoReturnable<Integer> cir) {
        if (!PulsarConfig.enabled)
            return;
        if (this.eligibleChunksForSpawning == null || this.eligibleChunksForSpawning.isEmpty())
            return;

        final WorldLightManager manager = ((PulsarWorld) worldServerIn).pulsar$getLightManager();
        if (manager == null)
            return;
        final Iterator<ChunkPos> it = this.eligibleChunksForSpawning.iterator();
        while (it.hasNext()) {
            final ChunkPos pos = it.next();
            final Chunk chunk = manager.getLoadedChunk(pos.x, pos.z);
            if (chunk == null || !((PulsarChunk) chunk).pulsar$isLightReady()
                || manager.hasChunkPendingLight(pos.x, pos.z)) {
                it.remove();
            }
        }
    }

}
