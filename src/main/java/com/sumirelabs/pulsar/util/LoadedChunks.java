/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import javax.annotation.Nullable;

import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;

/**
 * Lets lighting look at chunks without deciding how long they stay loaded. On the server every look-up through the
 * world or its chunk provider cancels the unload a chunk is waiting for, and one through the world also loads or
 * generates a missing chunk. Lights that ask each tick would keep their chunks for good.
 */
public final class LoadedChunks {

    private LoadedChunks() {}

    /** The chunk if it is loaded, even if it is waiting to be unloaded, which it then still is. */
    public static @Nullable Chunk peek(final World world, final int cx, final int cz) {
        return world.getChunkProvider() instanceof ChunkProviderServer server
            ? server.loadedChunks.get(ChunkPos.asLong(cx, cz))
            : world.getChunkProvider().getLoadedChunk(cx, cz);
    }

    /**
     * Puts back the unload that blocks, entities or their mods cancelled by looking at the world while they were
     * asked for their light. {@code waiting} is {@link Chunk#unloadQueued} from before.
     */
    public static void restoreUnload(final Chunk chunk, final boolean waiting) {
        if (waiting)
            chunk.unloadQueued = true;
    }

}
