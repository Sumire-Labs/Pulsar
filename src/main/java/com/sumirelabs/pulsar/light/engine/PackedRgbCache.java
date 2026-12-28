/* SPDX-License-Identifier: LGPL-3.0-only
 * Packed-cache design adapted from GTNewHorizons/SuperNova SupernovaRGBEngine,
 * commit 22d8559c3064d77d115e58523c58cde824f4e214. Pulsar retains independent
 * canonical light and generation-safe chunk publication.
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.rgb.*;
import com.sumirelabs.pulsar.util.CoordinateUtils;

import net.minecraft.world.chunk.Chunk;

/** Task-scoped packed RGB values with private extra planes for initial/range lighting. */
final class PackedRgbCache {

    private record Owned(Chunk chunk, RgbStorage storage) {
    }
    private final PulsarEngine engine;
    private final boolean sky;
    private final Set<Chunk> touched;
    private final Map<Long, Owned> building = new HashMap<>();
    private final SWMRNibbleArray[][] planes;
    private final int[][] packed;
    // A packed section is filled one 16-cell row at a time, on first touch: sparse edits read and
    // write a few rows of many sections, and packing all 4096 cells of each dominated their cost.
    // Four words per section; bit (row & 63) of word (row >> 6), row = cell >> 4.
    private final long[] packedRows, dirtyRows;
    // Cells are 0..4095; 4096/-1 are the empty-range sentinels. Bounds the dirty rows to scan.
    private final short[] dirtyMin, dirtyMax;
    // Sections given a packed array this task. Only they can hold unwritten values, so the per-task
    // write-back and release visit these instead of every section of the 5x5 cache.
    private final int[] packedList;
    private final boolean[] packedListed;
    private int packedCount;
    // Sections without a packed array whose three planes are all dark or all full, so their reads need not
    // check six plane flags each time. Cleared wherever planes are bound, replaced, re-initialised or written
    // back, and when the task ends.
    private static final byte UNIFORM_UNKNOWN = 0, UNIFORM_ZERO = 1, UNIFORM_FULL = 2;
    private final byte[] uniform;
    private final boolean[] boundChunks = new boolean[25];

    PackedRgbCache(PulsarEngine engine, boolean sky, Set<Chunk> touched) {
        this.engine = engine;
        this.sky = sky;
        this.touched = touched;
        int count = engine.nibbleCache.length;
        planes = new SWMRNibbleArray[3][count];
        packed = new int[count][];
        packedRows = new long[count * 4];
        dirtyRows = new long[count * 4];
        dirtyMin = new short[count];
        dirtyMax = new short[count];
        packedList = new int[count];
        packedListed = new boolean[count];
        uniform = new byte[count];
        Arrays.fill(dirtyMin, (short) 4096);
        Arrays.fill(dirtyMax, (short) -1);
    }
    RgbStorage storage(Chunk chunk) {
        Owned privateEntry = building.get(CoordinateUtils.getChunkKey(chunk.x, chunk.z));
        if (privateEntry != null && privateEntry.chunk == chunk)
            return privateEntry.storage;
        RgbChunk rgb = (RgbChunk) chunk;
        RgbStorage storage = sky ? rgb.pulsar$getRgbSkyStorage() : rgb.pulsar$getRgbStorage();
        if (storage == null) {
            storage = sky
                ? RgbStorage.fromSky(engine.heightContext,
                    ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$getSkyNibbles(),
                    ((com.sumirelabs.pulsar.light.PulsarChunk) chunk).pulsar$getSkyEmptinessMap())
                : new RgbStorage(engine.minLightSection, engine.heightContext.getTotalLightSections());
            install(chunk, storage);
        }
        return storage;
    }
    private void install(Chunk chunk, RgbStorage storage) {
        if (sky)
            ((RgbChunk) chunk).pulsar$setRgbSkyStorage(storage);
        else
            ((RgbChunk) chunk).pulsar$setRgbStorage(storage);
    }
    void bind(int cx, int cz, SWMRNibbleArray[] red) {
        Chunk chunk = engine.getChunkInCache(cx, cz);
        if (chunk == null)
            return;
        boundChunks[cx + 5 * cz + engine.chunkIndexOffset] = true;
        RgbStorage storage = storage(chunk);
        if (storage.channels[0] != red) {
            storage = new RgbStorage(engine.minLightSection, engine.heightContext.getTotalLightSections());
            storage.channels[0] = red;
            building.put(CoordinateUtils.getChunkKey(cx, cz), new Owned(chunk, storage));
        }
        for (int cy = engine.minLightSection; cy <= engine.maxLightSection; cy++) {
            int idx = cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset;
            for (int c = 0; c < 3; c++)
                planes[c][idx] = storage.channels[c] == null ? null : storage.channels[c][cy - engine.minLightSection];
            uniform[idx] = UNIFORM_UNKNOWN;
        }
    }
    void save(Chunk chunk, SWMRNibbleArray[] red) {
        RgbStorage storage = storage(chunk);
        storage.channels[0] = red;
        install(chunk, storage);
        touched.add(chunk);
    }
    void geometry(Chunk chunk, boolean[] empty) {
        RgbStorage storage = storage(chunk);
        for (int c = 0; c < 3; c++)
            storage.empty[c] = empty;
    }
    SWMRNibbleArray plane(int channel, int idx) {
        return planes[channel][idx];
    }
    void replacePlane(int channel, int idx, SWMRNibbleArray nibble) {
        discardPacked(idx);
        planes[channel][idx] = nibble;
        if (channel == 0)
            engine.nibbleCache[idx] = nibble;
        Chunk chunk = engine.chunkCache[idx % 25];
        if (chunk != null && boundChunks[idx % 25]) {
            int slot = idx / 25 - engine.chunkOffsetY - engine.minLightSection;
            RgbStorage storage = storage(chunk);
            if (slot >= 0 && slot < storage.channels[channel].length)
                storage.channels[channel][slot] = nibble;
        }
    }
    boolean present(int idx) {
        for (int c = 0; c < 3; c++)
            if (planes[c][idx] != null && !planes[c][idx].isNullNibbleUpdating())
                return true;
        return false;
    }
    void removeFromCache(int idx) {
        discardPacked(idx);
        for (var plane : planes)
            plane[idx] = null;
        engine.nibbleCache[idx] = null;
    }
    void discardPacked(int idx) {
        unpack(idx);
        release(idx);
        // Callers go on to replace or re-initialise the planes; written-back rows may also have lit them.
        uniform[idx] = UNIFORM_UNKNOWN;
    }
    private void release(int idx) {
        if (packed[idx] == null)
            return;
        var pool = PulsarEngine.PACKED_ARRAY_POOL.get();
        if (pool.size() < 32)
            pool.addFirst(packed[idx]);
        packed[idx] = null;
        int word = idx << 2;
        packedRows[word] = packedRows[word + 1] = packedRows[word + 2] = packedRows[word + 3] = 0L;
    }
    int read(int idx, int cell) {
        int[] values = packed[idx];
        if (values != null) {
            int row = cell >> 4;
            if ((packedRows[(idx << 2) + (row >> 6)] & 1L << row) == 0)
                packRow(idx, row, values);
            return values[cell];
        }
        byte known = uniform[idx];
        if (known == UNIFORM_ZERO)
            return 0;
        if (known == UNIFORM_FULL)
            return PackedRgbLight.ALL_CHANNELS;
        boolean allZero = true, allFull = true;
        for (int c = 0; c < 3; c++) {
            var nibble = planes[c][idx];
            allZero &= nibble == null || nibble.isZeroUpdating();
            allFull &= nibble != null && nibble.isFullUpdating();
        }
        if (allZero) {
            uniform[idx] = UNIFORM_ZERO;
            return 0;
        }
        if (allFull) {
            uniform[idx] = UNIFORM_FULL;
            return PackedRgbLight.ALL_CHANNELS;
        }
        // A mixed section gets a packed array here, so later reads take the path above.
        return row(idx, cell >> 4)[cell];
    }
    /** The section's packed values with the given row filled in. Pooled arrays keep stale cells in other rows. */
    private int[] row(int idx, int row) {
        int[] values = packed[idx];
        if (values == null) {
            values = packed[idx] = PulsarEngine.acquirePackedArray();
            if (!packedListed[idx]) {
                packedListed[idx] = true;
                packedList[packedCount++] = idx;
            }
        }
        if ((packedRows[(idx << 2) + (row >> 6)] & 1L << row) == 0)
            packRow(idx, row, values);
        return values;
    }
    private void packRow(int idx, int row, int[] values) {
        // Read the planes afresh: unpacking can replace a plane's updating array (copy on write).
        SWMRNibbleArray r = planes[0][idx], g = planes[1][idx], b = planes[2][idx];
        byte[] rb = partialBytes(r), gb = partialBytes(g), bb = partialBytes(b);
        int rf = r != null && r.isFullUpdating() ? 255 : 0;
        int gf = g != null && g.isFullUpdating() ? 255 : 0;
        int bf = b != null && b.isFullUpdating() ? 255 : 0;
        for (int i = row << 3, end = i + 8; i < end; i++) {
            int red = rb == null ? rf : rb[i] & 255;
            int green = gb == null ? gf : gb[i] & 255;
            int blue = bb == null ? bf : bb[i] & 255;
            values[i * 2] = (red & 15) << 16 | (green & 15) << 8 | blue & 15;
            values[i * 2 + 1] = (red & 240) << 12 | (green & 240) << 4 | blue >>> 4;
        }
        packedRows[(idx << 2) + (row >> 6)] |= 1L << row;
    }
    /** Whole-section scans need every row. */
    private int[] packAllRows(int idx) {
        int[] values = packed[idx];
        for (int row = 0; row < 256; row++)
            if ((packedRows[(idx << 2) + (row >> 6)] & 1L << row) == 0)
                packRow(idx, row, values);
        return values;
    }
    /** Read-only views: full constants must not be made writable merely to pack them. */
    private static byte[] partialBytes(SWMRNibbleArray nibble) {
        return nibble == null || nibble.isZeroUpdating() || nibble.isFullUpdating()
            ? null
            : nibble.getUpdatingData();
    }
    static void packPlanes(SWMRNibbleArray r, SWMRNibbleArray g, SWMRNibbleArray b, int[] values) {
        byte[] rb = partialBytes(r), gb = partialBytes(g), bb = partialBytes(b);
        int rf = r != null && r.isFullUpdating() ? 255 : 0;
        int gf = g != null && g.isFullUpdating() ? 255 : 0;
        int bf = b != null && b.isFullUpdating() ? 255 : 0;
        for (int i = 0; i < 2048; i++) {
            int red = rb == null ? rf : rb[i] & 255;
            int green = gb == null ? gf : gb[i] & 255;
            int blue = bb == null ? bf : bb[i] & 255;
            values[i * 2] = (red & 15) << 16 | (green & 15) << 8 | blue & 15;
            values[i * 2 + 1] = (red & 240) << 12 | (green & 240) << 4 | blue >>> 4;
        }
    }
    void write(int idx, int cell, int rgb) {
        if (planes[0][idx] == null)
            return;
        if (read(idx, cell) == rgb)
            return;
        writeChanged(idx, cell, rgb);
    }
    /** Caller already resolved this section/cell and proved the value changes. */
    void writeChanged(int idx, int cell, int rgb) {
        int row = cell >> 4;
        // The rest of the row must be valid too: it is written back as whole bytes.
        row(idx, row)[cell] = rgb;
        dirtyRows[(idx << 2) + (row >> 6)] |= 1L << row;
        dirtyMin[idx] = (short) Math.min(dirtyMin[idx], cell);
        dirtyMax[idx] = (short) Math.max(dirtyMax[idx], cell);
        // Render bounds only exist on a client; these engines also run on servers for every write.
        if (engine.isClientSide)
            engine.postLightUpdate(idx, cell & 15, cell >> 8, cell >> 4 & 15);
    }
    void initBlock(int cx, int cy, int cz, boolean initRemoved) {
        if (cy < engine.minLightSection || cy > engine.maxLightSection || engine.getChunkInCache(cx, cz) == null)
            return;
        int idx = cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset;
        if (planes[0][idx] == null && !initRemoved)
            return;
        uniform[idx] = UNIFORM_UNKNOWN;
        for (int c = 0; c < 3; c++) {
            SWMRNibbleArray nib = planes[c][idx];
            if (nib == null) {
                nib = planes[c][idx] = new SWMRNibbleArray();
                if (c == 0)
                    engine.setNibbleInCache(cx, cy, cz, nib);
                else
                    storage(engine.getChunkInCache(cx, cz)).channels[c][cy - engine.minLightSection] = nib;
            } else
                nib.setNonNull();
        }
    }
    void hide(int cx, int cy, int cz) {
        int idx = cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset;
        unpack(idx);
        uniform[idx] = UNIFORM_UNKNOWN;
        for (int c = 0; c < 3; c++)
            if (planes[c][idx] != null)
                planes[c][idx].setHidden();
    }
    private void unpack(int idx) {
        int min = dirtyMin[idx], max = dirtyMax[idx];
        if (max < min)
            return;
        int[] values = packed[idx];
        int word = idx << 2, firstRow = min >> 4, lastRow = max >> 4;
        for (int c = 0; c < 3; c++)
            unpackRows(planes[c][idx], values, dirtyRows, word, firstRow, lastRow, (2 - c) * 8);
        for (int w = firstRow >> 6; w <= lastRow >> 6; w++)
            dirtyRows[word + w] = 0L;
        dirtyMin[idx] = 4096;
        dirtyMax[idx] = -1;
    }
    /** Write back only the rows that were written; unwritten rows may never have been packed. */
    private static void unpackRows(SWMRNibbleArray nibble, int[] values, long[] dirty, int word,
        int firstRow, int lastRow, int shift) {
        if (nibble == null)
            return;
        boolean full = nibble.isFullUpdating(), writable = false;
        byte[] bytes = partialBytes(nibble);
        for (int row = firstRow; row <= lastRow; row++) {
            if ((dirty[word + (row >> 6)] & 1L << row) == 0)
                continue;
            for (int i = row << 3, end = i + 8; i < end; i++) {
                int next = (values[i * 2] >>> shift & 15) | (values[i * 2 + 1] >>> shift & 15) << 4;
                int previous = bytes == null ? (full ? 255 : 0) : bytes[i] & 255;
                if (previous == next)
                    continue;
                if (!writable) {
                    // Detach from visible/shared storage before the first real change.
                    nibble.markDirtyAll();
                    bytes = nibble.getUpdatingStorage();
                    writable = true;
                }
                bytes[i] = (byte) next;
            }
        }
    }
    static void unpackPlane(SWMRNibbleArray nibble, int[] values, int min, int max, int shift) {
        if (nibble == null)
            return;
        boolean full = nibble.isFullUpdating(), writable = false;
        byte[] bytes = partialBytes(nibble);
        for (int i = min >> 1, end = max >> 1; i <= end; i++) {
            int next = (values[i * 2] >>> shift & 15) | (values[i * 2 + 1] >>> shift & 15) << 4;
            int previous = bytes == null ? (full ? 255 : 0) : bytes[i] & 255;
            if (previous == next)
                continue;
            if (!writable) {
                // Detach from visible/shared storage before the first real change.
                nibble.markDirtyAll();
                bytes = nibble.getUpdatingStorage();
                writable = true;
            }
            bytes[i] = (byte) next;
        }
    }
    void beforeVisible() {
        for (int i = 0; i < packedCount; i++)
            unpack(packedList[i]);
        // A green/blue-only edit must publish even if red did not change. Planes are only ever bound
        // or created in the inner 3x3 of the cache; the outer ring is read-only metadata.
        for (int base = 0; base < packed.length; base += 25)
            for (int z = 1; z <= 3; z++)
                for (int idx = base + 5 * z + 1, end = idx + 3; idx < end; idx++)
                    if (planes[1][idx] != null && planes[1][idx].isDirty()
                        || planes[2][idx] != null && planes[2][idx].isDirty())
                        engine.notifyUpdateCache[idx] = true;
    }
    void visible(int idx) {
        if (!boundChunks[idx % 25])
            return; // Two-radius topology scratch is never a chunk publication.
        for (int c = 1; c < 3; c++)
            if (planes[c][idx] != null)
                planes[c][idx].updateVisible();
        Chunk chunk = engine.chunkCache[idx % 25];
        if (chunk != null)
            touched.add(chunk);
    }
    /** Any colour counts: light without red leaves the red plane unused. */
    boolean mayHoldLight(int idx) {
        if (packed[idx] != null)
            return true;
        for (var plane : planes)
            if (plane[idx] != null && plane[idx].isInitialisedUpdating())
                return true;
        return false;
    }
    boolean full(int idx) {
        if (packed[idx] != null) {
            for (int value : packAllRows(idx))
                if (value != PackedRgbLight.ALL_CHANNELS)
                    return false;
            return true;
        }
        for (int c = 0; c < 3; c++)
            if (planes[c][idx] == null || !planes[c][idx].isFullUpdating())
                return false;
        return true;
    }
    boolean zero(int idx) {
        if (packed[idx] != null) {
            for (int value : packAllRows(idx))
                if (value != 0)
                    return false;
            return true;
        }
        for (int c = 0; c < 3; c++) {
            var nibble = planes[c][idx];
            if (nibble != null && !nibble.isZeroUpdating() && nibble.getUpdatingData() != null)
                return false;
        }
        return true;
    }
    void destroy() {
        for (int i = 0; i < packedCount; i++) {
            int idx = packedList[i];
            // Range construction does not publish each halo; retain its updating data privately.
            unpack(idx);
            release(idx);
            packedListed[idx] = false;
        }
        packedCount = 0;
        for (var plane : planes)
            Arrays.fill(plane, null);
        Arrays.fill(uniform, UNIFORM_UNKNOWN);
        Arrays.fill(boundChunks, false);
        Arrays.fill(engine.notifyUpdateCache, false);
    }
    void finishTask() {
        building.clear();
    }

}
