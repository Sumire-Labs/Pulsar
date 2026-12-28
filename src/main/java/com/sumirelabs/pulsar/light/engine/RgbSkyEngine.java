/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.*;
import java.util.function.LongPredicate;

import com.sumirelabs.pulsar.api.BlockLightFilters;
import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.ChunkTasks;
import com.sumirelabs.pulsar.rgb.*;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntSet;

/** Packed RGB sky lane with a filter-free white shortcut and selectable gameplay light.
 * All components execute under one scheduler reservation; snapshots publish only after all finish.
 */
public final class RgbSkyEngine extends ScalarSkyEngine {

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
    // Created on first use: a world without sky filters never leaves the white shortcut.
    private RgbPackedSkyChannelEngine colors;
    private boolean white;
    private int whiteX, whiteZ;
    private final RgbSkyWhiteRegion.Lookup filterLookup = this::hasFilters;
    public RgbSkyEngine(World world, WorldHeightContext height) {
        super(world, height);
    }
    private void ensureChannels() {
        if (colors == null)
            colors = new RgbPackedSkyChannelEngine(world, heightContext, touched);
    }
    private boolean hasFilters(int x, int z) {
        Chunk chunk = ((ExtendedWorld) world).pulsar$getAnyChunkImmediately(x, z);
        if (chunk == null)
            // A client holds no light for an absent chunk; its own task colors the region when it arrives.
            return !world.isRemote;
        // The light keeps the colors of a removed filter until the task for that change.
        RgbStorage storage = ((RgbChunk) chunk).pulsar$getRgbSkyStorage();
        if (storage != null && storage.filter != RgbStorage.NO_FILTER)
            return true;
        for (var section : chunk.getBlockStorageArray())
            if (section != null && mayHaveFilters(section))
                return true;
        return false;
    }
    private static boolean mayHaveFilters(ExtendedBlockStorage section) {
        Object data = section.getData();
        return !(data instanceof RgbFilterPalette palette) || palette.pulsar$mayFilterSky();
    }
    private boolean isFilter(Chunk chunk, int position) {
        var sections = chunk.getBlockStorageArray();
        int slot = heightContext.getStorageIndex(position >> 12);
        return slot >= 0 && slot < sections.length && sections[slot] != null && BlockLightFilters
            .mayFilterSky(sections[slot].get(position & 15, position >> 8 & 15, position >> 4 & 15));
    }
    /** Finds one filter of a chunk. Only changes can add the first or remove the known one. */
    private int findFilter(Chunk chunk, ChunkTasks task) {
        RgbStorage storage = ((RgbChunk) chunk).pulsar$getRgbSkyStorage();
        if (storage != null && task != null && task.initialLightChunk == null && task.loadInitChunk == null) {
            IntSet changes = task.changedPositions;
            boolean known = storage.filter != RgbStorage.NO_FILTER;
            if (changes == null || known && !changes.contains(storage.filter))
                return storage.filter;
            for (var it = changes.iterator(); it.hasNext();) {
                int position = it.nextInt();
                if (isFilter(chunk, position))
                    return position;
            }
            if (!known)
                return RgbStorage.NO_FILTER;
        }
        var sections = chunk.getBlockStorageArray();
        for (int sy = heightContext.getMinSection(); sy <= heightContext.getMaxSection(); sy++) {
            int slot = heightContext.getStorageIndex(sy);
            if (slot >= 0 && slot < sections.length && sections[slot] != null && mayHaveFilters(sections[slot]))
                for (int position = sy << 12; position < (sy + 1) << 12; position++)
                    if (isFilter(chunk, position))
                        return position;
        }
        return RgbStorage.NO_FILTER;
    }
    private static void setFilter(Chunk chunk, int filter) {
        RgbStorage storage = ((RgbChunk) chunk).pulsar$getRgbSkyStorage();
        if (storage != null)
            storage.filter = filter;
    }
    public void processColors(ChunkTasks task) {
        touched.clear();
        colorPositions = colorIncrease = colorDecrease = 0;
        publicationCurrent = null;
        int x = CoordinateUtils.getChunkX(task.chunkCoordinate), z = CoordinateUtils.getChunkZ(task.chunkCoordinate);
        if (task.initialLightChunk != null || task.loadInitChunk != null || task.changedSectionSet != null
            || (task.changedPositions != null && !task.changedPositions.isEmpty())) {
            Chunk changed = ((ExtendedWorld) world).pulsar$getAnyChunkImmediately(x, z);
            if (changed != null)
                for (var section : changed.getBlockStorageArray())
                    if (section != null && section.getData() instanceof RgbFilterPalette palette)
                        palette.pulsar$invalidateSkyFilterCache();
        }
        white = RgbSkyWhiteRegion.canUseWhite(x, z, filterLookup);
        if (white) {
            whiteX = x;
            whiteZ = z;
            // Removing the last filter can change only RGB, leaving canonical
            // sky untouched. Explicitly reset every formerly colored neighbor.
            for (int dz = -1; dz <= 1; dz++)
                for (int dx = -1; dx <= 1; dx++) {
                    Chunk chunk = ((ExtendedWorld) world).pulsar$getAnyChunkImmediately(x + dx, z + dz);
                    if (chunk != null && (((RgbChunk) chunk).pulsar$getRgbSkyStorage() != null
                        || ((RgbChunk) chunk).pulsar$getRgbSkySnapshot() == null))
                        touched.add(chunk);
                }
            return;
        }
        ensureChannels();
        try {
            final PulsarEngine engine = colors;
            Chunk chunk = ((ExtendedWorld) world).pulsar$getAnyChunkImmediately(x, z);
            // Looked for first: a filter that is removed meanwhile counts until the task for that change.
            int filter = chunk == null ? RgbStorage.NO_FILTER : findFilter(chunk, task);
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
            if (task.queuedEdgeChecksSky != null) {
                engine.checkChunkEdges(x, z, task.queuedEdgeChecksSky);
                check(engine);
            }
            if (chunk != null)
                setFilter(chunk, filter);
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
        white = false;
        ensureChannels();
        Map<Chunk, Integer> filters = new IdentityHashMap<>();
        for (Chunk chunk : targets.values())
            filters.put(chunk, findFilter(chunk, null));
        try {
            colors.relightChunks(targets, available, current);
            check(colors);
            filters.forEach(RgbSkyEngine::setFilter);
        } catch (Throwable error) {
            touched.clear();
            throw error;
        } finally {
            finishPrivatePlanes();
        }
    }
    private void finishPrivatePlanes() {
        // The white shortcut can finish before any colored engine exists.
        if (colors != null)
            colors.finishRgbTask();
    }
    public boolean requiresScalarLighting() {
        return !projected() || white;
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
        // Filters can leave every RGB component unchanged while gameplay skylight
        // changes in a neighboring chunk. That canonical plane must publish too.
        Chunk chunk = this.chunkCache[cacheIndex % 25];
        if (chunk != null)
            touched.add(chunk);
    }
    @Override
    protected void setNibbles(Chunk chunk, com.sumirelabs.pulsar.light.SWMRNibbleArray[] nibbles) {
        super.setNibbles(chunk, nibbles);
        touched.add(chunk);
    }
    private void publish() {
        boolean projected = projected();
        for (Chunk chunk : touched)
            synchronized (chunk) {
                if (white && !RgbSkyWhiteRegion.contains(whiteX, whiteZ, chunk.x, chunk.z))
                    continue;
                if (publicationCurrent != null
                    && !publicationCurrent.test(CoordinateUtils.getChunkKey(chunk.x, chunk.z)))
                    continue;
                if (((ExtendedWorld) world).pulsar$getAnyChunkImmediately(chunk.x, chunk.z) != chunk)
                    continue;
                RgbChunk rgb = (RgbChunk) chunk;
                RgbSnapshot previous = rgb.pulsar$getRgbSkySnapshot();
                long revision = previous == null ? 1 : previous.revision + 1;
                var canonical = ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$getSkyNibbles();
                RgbSnapshot next;
                if (white) {
                    next = RgbStorage.whiteSkySnapshot(heightContext.getMinLightSection(), revision, canonical,
                        previous);
                    rgb.pulsar$setRgbSkyStorage(null);
                } else {
                    RgbStorage storage = rgb.pulsar$getRgbSkyStorage();
                    if (storage == null) {
                        storage = RgbStorage.fromSky(heightContext, canonical,
                            ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$getSkyEmptinessMap());
                        rgb.pulsar$setRgbSkyStorage(storage);
                    }
                    next = projected
                        ? storage.maximumSnapshot(revision, true, previous)
                        : storage.skySnapshot(heightContext, revision, canonical, previous);
                    if (projected)
                        RgbCanonicalLight.install(chunk, next, true, storage.empty[0], storage.lazySkySections(),
                            heightContext);
                }
                if (previous == null || !previous.sameLightData(next)) {
                    // A client's own colors are neither saved nor sent.
                    if (!world.isRemote)
                        ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$markLightDirty();
                    rgb.pulsar$setRgbSkySnapshot(next);
                    if (world.isRemote)
                        com.sumirelabs.pulsar.Pulsar.proxy.computedRgb(chunk, true);
                    else
                        RgbNetwork.changed(chunk, previous == null || !previous.sameCanonical(next));
                }
            }
    }

}
