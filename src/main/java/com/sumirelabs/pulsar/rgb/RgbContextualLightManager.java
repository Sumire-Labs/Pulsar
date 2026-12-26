/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.sumirelabs.pulsar.api.*;
import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.ContextualLightSnapshot;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.LoadedChunks;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;

/** Sparse world-thread samples for position-dependent RGB APIs. No worker invokes a mod callback. */
public final class RgbContextualLightManager {

    private static final class Entry {

        final Chunk chunk;
        final ContextualLightSnapshot<IBlockState> snapshot = new ContextualLightSnapshot<>();
        IntSet dynamic = IntSets.EMPTY_SET; // owner thread only, sparse allocation
        // Notification-only chunks need no polling set or per-tick enumeration.
        // If every dynamic cell needs polling, alias dynamic instead of retaining
        // a second copy of all its coordinates. Mixed chunks use a separate subset.
        IntSet polled;
        volatile com.sumirelabs.pulsar.light.LightSampleRetries retries;
        Entry(Chunk chunk) {
            this.chunk = chunk;
        }

        void track(int key, boolean present, boolean poll) {
            boolean shared = polled == dynamic;
            if (present) {
                if (dynamic == IntSets.EMPTY_SET)
                    dynamic = new IntOpenHashSet(4);
                dynamic.add(key);
            } else if (dynamic != IntSets.EMPTY_SET)
                dynamic.remove(key);
            if (poll) {
                if (polled == null)
                    polled = dynamic.size() == 1 ? dynamic : new IntOpenHashSet(4);
                polled.add(key);
            } else {
                if (shared && present)
                    polled = new IntOpenHashSet(dynamic);
                if (polled != null)
                    polled.remove(key);
            }
            if (polled != null) {
                if (polled.isEmpty())
                    polled = null;
                else if (polled.size() == dynamic.size())
                    polled = dynamic;
            }
            if (dynamic.isEmpty())
                dynamic = IntSets.EMPTY_SET;
        }

    }
    private final World world;
    private final WorldHeightContext height;
    private final Thread owner = Thread.currentThread();
    private final ConcurrentHashMap<Long, Entry> chunks = new ConcurrentHashMap<>();
    private final Set<Entry> pending = ConcurrentHashMap.newKeySet();
    private final Set<Entry> tracked = new HashSet<>();
    private final Set<Entry> retrying = new HashSet<>();
    private long sampleTick;

    public RgbContextualLightManager(World world, WorldHeightContext height) {
        this.world = world;
        this.height = height;
    }
    private void requireOwner() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("RGB callbacks require the world thread");
    }
    private static int key(int x, int y, int z) {
        return y << 8 | (z & 15) << 4 | x & 15;
    }
    private static long chunkKey(int cx, int cz) {
        return CoordinateUtils.mixChunkKey(CoordinateUtils.getChunkKey(cx, cz));
    }
    private Entry entry(int x, int z) {
        return chunks.get(chunkKey(x >> 4, z >> 4));
    }
    private static boolean dynamic(IBlockState state) {
        return (RgbStateProperties.of(state) & RgbStateProperties.DYNAMIC) != 0;
    }
    public static int properties(World world, IBlockState state, int x, int y, int z) {
        int fallback = RgbStateProperties.of(state);
        if ((fallback & RgbStateProperties.DYNAMIC) == 0)
            return fallback;
        var manager = ((com.sumirelabs.pulsar.world.PulsarWorld) world).pulsar$getLightManager();
        var samples = manager == null ? null : manager.rgbContextualLight();
        return samples == null ? fallback : samples.read(state, x, y, z, unsampled(fallback));
    }
    /**
     * What a worker uses for a dynamic cell the world thread has not sampled yet. The static
     * default hue is white at full strength, which reached clients as a white flash before the
     * end-of-tick sample corrected it. An unseen source emits no color until then; the miss
     * recorded by the snapshot still queues the correction.
     */
    static int unsampled(int fallback) {
        return (fallback & RgbStateProperties.DYNAMIC_SOURCE) != 0 ? fallback & ~0xFFF : fallback;
    }

    public int read(IBlockState state, int x, int y, int z, int fallback) {
        Entry entry = entry(x, z);
        if (entry == null || !height.containsBlockY(y))
            return fallback;
        int value = entry.snapshot.read(key(x, y, z), state, fallback);
        if (entry.snapshot.hasPending())
            pending.add(entry);
        return value;
    }
    public void request(int x, int y, int z) {
        requestCell(x, y, z);
        sampleNow(x, y, z);
        requestCell(x - 1, y, z);
        requestCell(x + 1, y, z);
        requestCell(x, y - 1, z);
        requestCell(x, y + 1, z);
        requestCell(x, y, z - 1);
        requestCell(x, y, z + 1);
    }
    private void requestCell(int x, int y, int z) {
        Entry entry = entry(x, z);
        if (entry == null || !height.containsBlockY(y))
            return;
        int key = key(x, y, z);
        if (Thread.currentThread() == owner && !FluidLightBridge.LOADED
            && !entry.snapshot.contains(key) && !dynamic(entry.chunk.getBlockState(x, y, z)))
            return;
        entry.snapshot.request(key);
        pending.add(entry);
    }

    /**
     * Samples a changed dynamic block at once, so the worker woken by the same change already reads its
     * color instead of computing an uncolored pass and repeating it after the end-of-tick sample. The
     * request stays pending: a block whose TileEntity is configured later in the tick is sampled again.
     */
    private void sampleNow(int x, int y, int z) {
        Entry entry = entry(x, z);
        if (Thread.currentThread() != owner || entry == null || !height.containsBlockY(y))
            return;
        int key = key(x, y, z);
        if (entry.retries != null && entry.retries.waiting(key, sampleTick))
            return;
        IBlockState block = entry.chunk.getBlockState(x, y, z);
        // Multipart hosts settle their scalar and RGB samples together at the end of the tick.
        if (!dynamic(block) || com.sumirelabs.pulsar.compat.MultipartLightBridge.PRESENT
            && block.getBlock() instanceof com.sumirelabs.pulsar.compat.MultipartLightBlock)
            return;
        // A dynamic fluid shares the cell's publication; leave that rare pair to the full capture.
        if (FluidLightBridge.LOADED) {
            IBlockState fluid = FluidLightBridge.stateAt(entry.chunk, x, y, z);
            if (fluid != null && dynamic(fluid))
                return;
        }
        int properties;
        try {
            properties = sample(entry.chunk, block, new BlockPos(x, y, z));
        } catch (RuntimeException | LinkageError early) {
            return; // Commonly a TileEntity not set up yet. The end-of-tick capture reports real failures.
        }
        if (entry(x, z) != entry)
            return;
        int lanes = entry.snapshot.publishChanges(key, block, properties, null, 0, 0xFFF);
        var manager = ((com.sumirelabs.pulsar.world.PulsarWorld) world).pulsar$getLightManager();
        // A consumed worker miss must still be corrected, also when the caller queues only one lane.
        if (lanes != 0 && manager != null)
            manager.queueSampledRgbChange(x, y, z, lanes);
    }
    public boolean hasPending(int cx, int cz) {
        Entry entry = chunks.get(chunkKey(cx, cz));
        return entry != null && entry.snapshot.hasPending();
    }
    public boolean hasFailedSamples(int cx, int cz) {
        Entry entry = chunks.get(chunkKey(cx, cz));
        return entry != null && entry.retries != null;
    }
    public void unload(int cx, int cz) {
        requireOwner();
        Entry old = chunks.remove(chunkKey(cx, cz));
        if (old != null) {
            pending.remove(old);
            tracked.remove(old);
            retrying.remove(old);
        }
    }
    public void clear() {
        requireOwner();
        chunks.clear();
        pending.clear();
        tracked.clear();
        retrying.clear();
    }

    /** Replay captured dynamic positions after registration/readiness. A worker may
     * have claimed the first capture's notifications before the chunk was registered.
     * No second world/TileEntity scan is needed. */
    public void recheckLoadedChunk(int cx, int cz, WorldLightManager manager) {
        requireOwner();
        Entry entry = chunks.get(chunkKey(cx, cz));
        if (entry == null)
            return;
        for (int key : entry.dynamic.toIntArray())
            manager.queueSampledBlockChange((cx << 4) + (key & 15), key >> 8, (cz << 4) + (key >>> 4 & 15));
    }

    public void load(Chunk chunk, WorldLightManager manager) {
        requireOwner();
        unload(chunk.x, chunk.z);
        Entry entry = new Entry(chunk);
        chunks.put(chunkKey(chunk.x, chunk.z), entry);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        var sections = chunk.getBlockStorageArray();
        int[] fluidPositions = FluidLightBridge.LOADED
            ? FluidLightBridge.fluidPositions(chunk, height.getMinSection(), height.getMaxSection())
            : new int[0];
        for (int sectionY = height.getMinSection(); sectionY <= height.getMaxSection(); sectionY++) {
            int index = height.getStorageIndex(sectionY);
            var section = index < 0 || index >= sections.length ? null : sections[index];
            boolean dynamicBlocks = section != null
                && (!(section.getData() instanceof RgbFilterPalette palette) || palette.pulsar$mayHaveDynamicRgb());
            if (!dynamicBlocks && fluidPositions != null)
                continue;
            // Only worlds containing positional APIs allocate this manager. Static-only worlds
            // perform neither this scan nor the per-tick dynamic sampling below.
            for (int ly = 0; ly < 16; ly++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        // Without a usable fluid index, any cell may hold a dynamic fluid.
                        if (fluidPositions != null && !dynamic(section.get(x, ly, z)))
                            continue;
                        int y = sectionY * 16 + ly;
                        int changes = capture(entry, x, y, z, pos);
                        if (changes != 0)
                            manager.queueSampledBlockChange((chunk.x << 4) + x, y, (chunk.z << 4) + z);
                    }
        }
        if (fluidPositions != null)
            for (int key : fluidPositions) {
                int y = key >> 8;
                // A dynamic block's capture has already covered the fluid in its cell.
                if (!height.containsBlockY(y) || entry.snapshot.contains(key))
                    continue;
                int x = key & 15, z = key >>> 4 & 15;
                if (capture(entry, x, y, z, pos) != 0)
                    manager.queueSampledBlockChange((chunk.x << 4) + x, y, (chunk.z << 4) + z);
            }
        if (entry.polled != null)
            tracked.add(entry);
    }

    public void flush(WorldLightManager manager) {
        flushSamples(manager::queueSampledRgbChange);
    }

    public void flushSamples(com.sumirelabs.pulsar.light.ContextualLightManager.LightChanges changes) {
        requireOwner();
        ++sampleTick;
        for (Entry entry : retrying) {
            entry.retries.ready(sampleTick, entry.snapshot::request);
            if (entry.snapshot.hasPending())
                pending.add(entry);
        }
        if (tracked.isEmpty() && pending.isEmpty())
            return;
        for (Entry entry : new HashSet<>(tracked)) {
            for (int key : entry.polled.toIntArray())
                entry.snapshot.request(key);
            if (entry.snapshot.hasPending())
                pending.add(entry);
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Entry entry : new HashSet<>(pending)) {
            pending.remove(entry);
            if (chunks.get(chunkKey(entry.chunk.x, entry.chunk.z)) != entry)
                continue;
            for (int key : entry.snapshot.takePending()) {
                int x = key & 15, z = key >>> 4 & 15, y = key >> 8;
                int lanes = capture(entry, x, y, z, pos);
                if (chunks.get(chunkKey(entry.chunk.x, entry.chunk.z)) != entry)
                    break;
                if (lanes != 0)
                    changes.changed((entry.chunk.x << 4) + x, y,
                        (entry.chunk.z << 4) + z, lanes);
            }
            if (chunks.get(chunkKey(entry.chunk.x, entry.chunk.z)) != entry)
                continue;
            if (entry.polled == null)
                tracked.remove(entry);
            else
                tracked.add(entry);
            if (entry.snapshot.hasPending())
                pending.add(entry);
        }
    }

    private int capture(Entry entry, int x, int y, int z, BlockPos.MutableBlockPos pos) {
        int key = key(x, y, z);
        if (entry.retries != null && entry.retries.waiting(key, sampleTick))
            return 0;
        int wx = (entry.chunk.x << 4) + (x & 15), wz = (entry.chunk.z << 4) + (z & 15);
        IBlockState block = entry.chunk.getBlockState(x, y, z);
        IBlockState fluid = FluidLightBridge.LOADED ? FluidLightBridge.stateAt(entry.chunk, wx, y, wz) : null;
        if (!dynamic(block))
            block = null;
        if (fluid != null && !dynamic(fluid))
            fluid = null;
        pos.setPos(wx, y, wz);
        int blockProperties, fluidProperties;
        try {
            blockProperties = block == null ? 0 : sample(entry.chunk, block, pos);
            pos.setPos(wx, y, wz);
            fluidProperties = fluid == null ? 0 : sample(entry.chunk, fluid, pos);
        } catch (RuntimeException | LinkageError failure) {
            com.sumirelabs.pulsar.light.LightCallbackFailures.report((block != null ? block : fluid).getBlock(),
                failure);
            if (chunks.get(chunkKey(entry.chunk.x, entry.chunk.z)) != entry)
                return 0;
            if (entry.retries == null)
                entry.retries = new com.sumirelabs.pulsar.light.LightSampleRetries();
            entry.retries.failed(key, sampleTick);
            retrying.add(entry);
            if (entry.chunk instanceof com.sumirelabs.pulsar.light.PulsarChunk pc)
                synchronized (entry.chunk) {
                    pc.pulsar$markLightDirty();
                }
            // Seed zero for an unseen dynamic source instead of the default white
            // hue, which would otherwise be interpreted as absolute full emission.
            if (block != null && !entry.snapshot.contains(key, block)
                || fluid != null && !entry.snapshot.contains(key, fluid))
                return entry.snapshot.publishChanges(key, block,
                    block == null ? 0 : RgbStateProperties.of(block) & ~0xFFF, fluid,
                    fluid == null ? 0 : RgbStateProperties.of(fluid) & ~0xFFF, 0xFFF);
            return 0;
        }
        if (chunks.get(chunkKey(entry.chunk.x, entry.chunk.z)) != entry)
            return 0;
        if (entry.retries != null) {
            entry.retries.succeeded(key);
            if (entry.retries.isEmpty()) {
                entry.retries = null;
                retrying.remove(entry);
            }
        }
        pos.setPos(wx, y, wz);
        entry.track(key, block != null || fluid != null, fluid != null || block != null
            && com.sumirelabs.pulsar.compat.MultipartLightBridge.needsPolling(entry.chunk.getTileEntityMap().get(pos)));
        return entry.snapshot.publishChanges(key, block, blockProperties, fluid, fluidProperties, 0xFFF);
    }
    private int sample(Chunk chunk, IBlockState state, BlockPos pos) {
        int properties = RgbStateProperties.of(state);
        boolean unloading = chunk.unloadQueued;
        try {
            if ((properties & RgbStateProperties.DYNAMIC_SOURCE) != 0) {
                int color = BlockLightColors.checkedColor(((PositionalColoredLightSource) state.getBlock())
                    .getColoredLightEmission(world, pos, state));
                properties = properties & ~0xFFF | color;
            }
            if ((properties & RgbStateProperties.DYNAMIC_FILTER) != 0) {
                int filter = 0xFFF ^ BlockLightColors.checkedColor(((PositionalColoredTranslucency) state.getBlock())
                    .getColoredTransmittance(world, pos, state));
                properties = properties & ~(0xFFF << 12) | filter << 12;
            }
        } finally {
            LoadedChunks.restoreUnload(chunk, unloading);
        }
        return properties;
    }

}
