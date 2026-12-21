/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.*;
import java.util.function.LongPredicate;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.ChunkTasks;
import com.sumirelabs.pulsar.rgb.*;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/** Packed RGB block lane with selectable independent or RGB-maximum gameplay light.
 * All components execute under one scheduler reservation; snapshots publish only after all finish.
 */
public final class RgbBlockEngine extends ScalarBlockEngine {

    private final Set<Chunk> touched = Collections.newSetFromMap(new IdentityHashMap<>());
    private LongPredicate publicationCurrent;
    private int colorPositions, colorIncrease, colorDecrease;
    public int colorPositions() {
        return colorPositions;
    }
    public int colorIncrease() {
        return colorIncrease;
    }
    public int colorDecrease() {
        return colorDecrease;
    }
    private final RgbPackedBlockChannelEngine colors;
    public RgbBlockEngine(World world, WorldHeightContext height) {
        super(world, height);
        colors = new RgbPackedBlockChannelEngine(world, height, touched);
    }
    public void processColors(ChunkTasks task) {
        touched.clear();
        colorPositions = colorIncrease = colorDecrease = 0;
        publicationCurrent = null;
        int x = CoordinateUtils.getChunkX(task.chunkCoordinate), z = CoordinateUtils.getChunkZ(task.chunkCoordinate);
        try {
            final PulsarEngine engine = colors;
            if (task.loadInitChunk != null && task.initialLightChunk == null) {
                if (world.isRemote)
                    // A received chunk carries scalar light only. Derive its colors from its blocks, then
                    // settle both sides of its edges against the neighbors received before it.
                    engine.light(task.loadInitChunk, getEmptySectionsForChunk(task.loadInitChunk), true);
                else
                    engine.loadInChunk(task.loadInitChunk, task.loadInitEmptySections);
                check(engine);
            }
            if (task.initialLightChunk != null) {
                engine.light(task.initialLightChunk, getEmptySectionsForChunk(task.initialLightChunk), false);
                check(engine);
            } else if (task.changedSectionSet != null
                || (task.changedPositions != null && !task.changedPositions.isEmpty())) {
                engine.blocksChangedInChunk(x, z, task.changedPositions, task.changedSectionSet);
                check(engine);
            }
            if (task.queuedEdgeChecksBlock != null) {
                engine.checkChunkEdges(x, z, task.queuedEdgeChecksBlock);
                check(engine);
            }
        } catch (Throwable error) {
            touched.clear();
            throw error;
        } finally {
            finishPrivatePlanes();
        }
    }
    public static final class QueueOverflow extends RuntimeException {
    }
    private void check(PulsarEngine engine) {
        if (engine.wasQueueOverflowed())
            throw new QueueOverflow();
        colorPositions += engine.lastPositionsProcessed;
        colorIncrease += engine.lastBfsIncreaseTotal;
        colorDecrease += engine.lastBfsDecreaseTotal;
        engine.lastPositionsProcessed = engine.lastBfsIncreaseTotal = engine.lastBfsDecreaseTotal = 0;
    }
    public void relightColors(Map<Long, Chunk> targets, Map<Long, Chunk> available, LongPredicate current) {
        touched.clear();
        colorPositions = colorIncrease = colorDecrease = 0;
        publicationCurrent = current;
        try {
            colors.relightChunks(targets, available, current);
            check(colors);
        } catch (Throwable error) {
            touched.clear();
            throw error;
        } finally {
            finishPrivatePlanes();
        }
    }
    private void finishPrivatePlanes() {
        colors.finishRgbTask();
    }
    public boolean requiresScalarLighting() {
        return !projected();
    }
    /** A client coloring for a server without Pulsar keeps that server's light as the brightness. */
    private boolean projected() {
        return !world.isRemote && RgbSettings.projectsGameplayLight();
    }
    public void publishColors() {
        try {
            publish();
        } finally {
            touched.clear();
            publicationCurrent = null;
        }
    }
    @Override
    protected void onNibbleVisible(int cacheIndex, com.sumirelabs.pulsar.light.SWMRNibbleArray nibble) {
        super.onNibbleVisible(cacheIndex, nibble);
        // Filters can leave every RGB component unchanged while gameplay light
        // changes in a neighboring chunk. That canonical plane must publish too.
        Chunk chunk = this.chunkCache[cacheIndex % 25];
        if (chunk != null)
            touched.add(chunk);
    }
    private void publish() {
        boolean projected = projected();
        for (Chunk chunk : touched)
            synchronized (chunk) {
                if (publicationCurrent != null
                    && !publicationCurrent.test(CoordinateUtils.getChunkKey(chunk.x, chunk.z)))
                    continue;
                if (((ExtendedWorld) world).pulsar$getAnyChunkImmediately(chunk.x, chunk.z) != chunk)
                    continue;
                RgbChunk rgb = (RgbChunk) chunk;
                RgbSnapshot previous = rgb.pulsar$getRgbSnapshot();
                RgbStorage storage = rgb.pulsar$getRgbStorage();
                RgbSnapshot next = projected
                    ? storage.maximumSnapshot(previous == null ? 1 : previous.revision + 1, false, previous)
                    : storage.snapshot(previous == null ? 1 : previous.revision + 1,
                        ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$getBlockNibbles(), previous);
                if (projected)
                    RgbCanonicalLight.install(chunk, next, false, storage.empty[0], null, heightContext);
                if (previous == null || !previous.sameLightData(next)) {
                    // A client's own colors are neither saved nor sent.
                    if (!world.isRemote)
                        ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$markLightDirty();
                    rgb.pulsar$setRgbSnapshot(next);
                    if (world.isRemote)
                        com.sumirelabs.pulsar.Pulsar.proxy.computedRgb(chunk, false);
                    else
                        RgbNetwork.changed(chunk, previous == null || !previous.sameCanonical(next));
                }
            }
    }

}
