/* SPDX-License-Identifier: LGPL-3.0-only
 * Pulsar's 1.12.2 sky-column rules, generalized to one packed RGB traversal.
 * Shared-queue design follows GTNewHorizons/SuperNova. Each component retains
 * Vanilla's full-strength direct-sky rule; weaker components use the shared BFS.
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;

import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.rgb.PackedRgbLight;
import com.sumirelabs.pulsar.rgb.RgbLightAccess;

import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.IntSet;

final class RgbPackedSkyColumnProcessor {

    private final RgbPackedSkyChannelEngine engine;
    private final boolean[] checked;
    private final SWMRNibbleArray[][] removed;
    private static final int[] NO_DIRECT_SKY = {Integer.MAX_VALUE, 0};
    private static final int AIR_INFO = LightInfo.of(net.minecraft.init.Blocks.AIR.getDefaultState());
    private final int[] columnY = new int[256], columnMinY = new int[256];
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<int[]> profiles = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private long lastColumn = Long.MIN_VALUE;
    private int[] lastProfile;
    RgbPackedSkyColumnProcessor(RgbPackedSkyChannelEngine engine) {
        this.engine = engine;
        checked = new boolean[engine.heightContext.getTotalLightSections()];
        removed = new SWMRNibbleArray[3][engine.nibbleCache.length];
    }
    private int index(int cx, int cy, int cz) {
        return cx + 5 * cz + 25 * cy + engine.chunkSectionIndexOffset;
    }
    static int fullMask(int value) {
        return ~PackedRgbLight.channelPresenceMask(value ^ PackedRgbLight.ALL_CHANNELS) & PackedRgbLight.ALL_CHANNELS;
    }
    void clear() {
        for (var plane : removed)
            Arrays.fill(plane, null);
        clearProfiles();
    }
    void resetChecks() {
        Arrays.fill(checked, false);
        clearProfiles();
    }
    void init(int cx, int cy, int cz, boolean extrude, boolean initRemoved) {
        if (cy < engine.minLightSection || cy > engine.maxLightSection || engine.getChunkInCache(cx, cz) == null)
            return;
        int idx = index(cx, cy, cz);
        if (engine.rgb.plane(0, idx) == null && !initRemoved)
            return;
        boolean needs = false;
        for (int c = 0; c < 3; c++) {
            var nib = engine.rgb.plane(c, idx);
            needs |= nib == null || nib.isNullNibbleUpdating();
        }
        if (!needs)
            return;
        engine.rgb.discardPacked(idx);
        int highest = engine.minSection - 1;
        boolean[] empty = engine.getEmptinessMap(cx, cz);
        for (int sy = engine.maxSection; sy >= engine.minSection; sy--) {
            if (empty != null
                ? !empty[sy - engine.minSection]
                : engine.getChunkSection(cx, sy, cz) != null && !engine.getChunkSection(cx, sy, cz).isEmpty()) {
                highest = sy;
                break;
            }
        }
        for (int c = 0; c < 3; c++) {
            SWMRNibbleArray nib = engine.rgb.plane(c, idx);
            if (nib == null) {
                nib = removed[c][idx];
                removed[c][idx] = null;
                if (nib == null)
                    nib = new SWMRNibbleArray(null, true);
                engine.rgb.replacePlane(c, idx, nib);
            }
            if (!nib.isNullNibbleUpdating())
                continue;
            if (cy > highest) {
                nib.setNonNull();
                nib.setFull();
            } else if (cy < engine.minSection) {
                nib.setNonNull();
                nib.setZero();
            } else if (extrude) {
                for (int above = cy + 1; above <= engine.maxLightSection; above++) {
                    SWMRNibbleArray source = engine.rgb.plane(c, index(cx, above, cz));
                    if (source != null && !source.isNullNibbleUpdating()) {
                        nib.setNonNull();
                        nib.extrudeLower(source);
                        break;
                    }
                }
            } else
                nib.setNonNull();
        }
    }
    void setNull(int cx, int cy, int cz) {
        int idx = index(cx, cy, cz);
        engine.rgb.discardPacked(idx);
        for (int c = 0; c < 3; c++)
            if (engine.rgb.plane(c, idx) != null)
                engine.rgb.plane(c, idx).setNull();
    }
    void rewrite() {
        for (int idx = 0; idx < engine.nibbleCache.length; idx++) {
            if (engine.nibbleCache[idx] == null || engine.rgb.present(idx))
                continue;
            engine.rgb.discardPacked(idx);
            boolean dirty = false;
            for (int c = 0; c < 3; c++) {
                removed[c][idx] = engine.rgb.plane(c, idx);
                dirty |= removed[c][idx] != null && removed[c][idx].isDirty();
            }
            if (dirty)
                engine.publishCacheNibble(idx, engine.nibbleCache[idx], false);
            engine.rgb.removeFromCache(idx);
        }
    }
    boolean checkNull(int cx, int cy, int cz, boolean extrudeCenter) {
        if (cy < engine.minLightSection || cy > engine.maxLightSection || checked[cy - engine.minLightSection])
            return false;
        checked[cy - engine.minLightSection] = true;
        boolean found = false;
        for (int dz = -1; dz <= 1 && !found; dz++)
            for (int dx = -1; dx <= 1; dx++)
                if (engine.rgb.present(index(cx + dx, cy, cz + dz))) {
                    found = true;
                    break;
                }
        if (found)
            for (int dz = -1; dz <= 1; dz++)
                for (int dx = -1; dx <= 1; dx++)
                    init(cx + dx, cy, cz + dz, (dx | dz) != 0 || extrudeCenter, true);
        return found;
    }
    void prepareEdges(int cx, int cz) {
        resetChecks();
        rewrite();
        for (int sy = engine.maxLightSection; sy >= engine.minLightSection; sy--)
            checkNull(cx, sy, cz, true);
    }
    /**
     * Direct sky reaching (x, y, z): full white above the column, reduced by each
     * filter it passes (stained glass and other blocks with scalar opacity 0) and
     * stopped where vanilla stops direct sky. Like SuperNova, a filtered column keeps
     * its reduced color all the way down instead of fading by one per block.
     * Weaker light from water or partial geometry still uses the shared BFS.
     */
    int directAt(int x, int y, int z) {
        long key = (long) x << 32 | z & 0xFFFFFFFFL;
        int[] profile = key == lastColumn ? lastProfile : profiles.get(key);
        if (profile == null) {
            profile = profile(x, z);
            profiles.put(key, profile);
        }
        lastColumn = key;
        lastProfile = profile;
        int value = PackedRgbLight.ALL_CHANNELS;
        for (int i = 0; i < profile.length && profile[i] >= y; i += 2)
            value = profile[i + 1];
        return value;
    }
    /**
     * Channels of direct sky below 15. Full channels are recognized from stored values
     * exactly as before (direct sky is the only light that reaches 15), so untinted
     * columns behave as they always have.
     */
    int tintedDirectAt(int x, int y, int z) {
        int value = directAt(x, y, z);
        return value == PackedRgbLight.ALL_CHANNELS ? 0 : value & ~fullMask(value);
    }
    /** Block states may change between operations; never reuse a column across them. */
    void clearProfiles() {
        profiles.clear();
        lastColumn = Long.MIN_VALUE;
        lastProfile = null;
    }
    private boolean hasCachedSection(int cx, int cz) {
        for (int sy = engine.minLightSection; sy <= engine.maxLightSection; sy++)
            if (engine.getChunkSection(cx, sy, cz) != null)
                return true;
        return false;
    }
    // Pairs of (y, value): cells at y and below, down to the next pair, receive value.
    private int[] profile(int x, int z) {
        if (engine.getChunkInCache(x >> 4, z >> 4) == null && !hasCachedSection(x >> 4, z >> 4))
            return NO_DIRECT_SKY; // Unknown terrain must not claim direct sky.
        it.unimi.dsi.fastutil.ints.IntArrayList out = new it.unimi.dsi.fastutil.ints.IntArrayList(4);
        int value = PackedRgbLight.ALL_CHANNELS;
        int aboveInfo = AIR_INFO;
        for (int y = engine.maxLightSection << 4 | 15; y >= engine.minLightSection << 4; y--) {
            var section = engine.getChunkSection(x >> 4, y >> 4, z >> 4);
            if (section == null || section.isEmpty()) {
                aboveInfo = AIR_INFO;
                y &= ~15;
                continue;
            }
            var state = engine.getBlockState(x, y, z);
            int info = engine.lightInfoAt(state, x, y, z);
            int next = LightInfo.canExtrudeDirectSky(15, aboveInfo, info)
                ? PackedRgbLight.packedSubRGB(value,
                    RgbLightAccess.packedAbsorption(engine.world, state, engine.fluid(x, y, z), x, y, z, 0))
                : 0;
            if (next != value) {
                out.add(y);
                out.add(next);
                value = next;
                if (value == 0)
                    break;
            }
            aboveInfo = info;
        }
        return out.toIntArray();
    }
    private void direct(int x, int startY, int z, boolean extrude, boolean delayed) {
        if (directAt(x, startY + 1, z) == 0)
            return;
        checkNull(x >> 4, startY >> 4, z >> 4, extrude);
        long directions = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        for (int y = startY; y >= engine.minLightSection << 4; y--) {
            if ((y & 15) == 15)
                checkNull(x >> 4, y >> 4, z >> 4, extrude);
            int value = directAt(x, y, z);
            if (value == 0)
                break;
            int info = engine.lightInfoAt(engine.getBlockState(x, y, z), x, y, z);
            // Write on increase: the column's own old values may be cleared by its decrease.
            boolean appended = engine.appendToIncreaseQueue(engine.entry(x, y, z, value, directions,
                PackedRgbChannelEngine.sided(info) | PulsarEngine.FLAG_WRITE_LEVEL));
            if (engine.getNibbleFromCache(x >> 4, y >> 4, z >> 4) == null) {
                if (appended)
                    --engine.increaseQueueInitialLength;
                y &= ~15;
            } else if (!delayed)
                engine.setLightLevel(x, y, z, PackedRgbLight.packedMax(engine.getLightLevel(x, y, z), value));
        }
    }
    /**
     * Removes the column's old light below a change. Old direct values can have any color
     * now, so they are not recognizable by value; remove everything the old column could
     * have reached, i.e. down to the first unchanged block that stops direct sky. The
     * direct pass and the decrease seeds restore whatever is still lit.
     */
    private void decreaseColumn(int x, int top, int bottom, int z, IntSet positions) {
        // Everything above the highest change is unchanged, so without direct sky there now,
        // the column had none before either. Scattered light is left to checkBlock.
        if (directAt(x, top + 1, z) == 0)
            return;
        long directions = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        int aboveInfo = engine.lightInfoAt(engine.getBlockState(x, top + 1, z), x, top + 1, z);
        boolean aboveChanged = false;
        for (int y = top; y >= engine.minLightSection << 4; y--) {
            checkNull(x >> 4, y >> 4, z >> 4, true);
            int idx = index(x >> 4, y >> 4, z >> 4);
            if (engine.nibbleCache[idx] == null) {
                aboveInfo = AIR_INFO;
                aboveChanged = false;
                y &= ~15;
                continue;
            }
            int info = engine.lightInfoAt(engine.getBlockState(x, y, z), x, y, z);
            boolean changed = positions.contains(y << 8 | (z & 15) << 4 | x & 15);
            // A boundary involving a changed block may have passed direct sky before the change.
            if (!changed && !aboveChanged && !LightInfo.canExtrudeDirectSky(15, aboveInfo, info))
                break;
            aboveChanged = changed;
            int current = engine.getLightLevel(x, y, z);
            if (current == 0)
                break;
            // Stored light covers the old direct value. Channels no brighter than the new direct
            // value need no decrease; direct() raises them.
            int stale = changed ? current : current & PackedRgbLight.maskWhereGreater(current, directAt(x, y, z));
            if (stale == 0) {
                // Below every change the old and new columns pass the same blocks, so old
                // direct sky stays at or below the new value from here down.
                if (y < bottom)
                    break;
                aboveInfo = info;
                aboveChanged = changed;
                continue;
            }
            // A changed cell can also have lit cells above it, as checkBlock would have decreased.
            engine.appendToDecreaseQueue(engine.entry(x, y, z, stale,
                changed ? PulsarEngine.ALL_DIRECTIONS_BITSET : directions, 0));
            aboveInfo = info;
        }
    }
    private void applyDelayed() {
        for (int i = 0; i < engine.increaseQueueInitialLength; i++) {
            long entry = engine.increaseQueue[i];
            int x = ((int) entry & 63) - engine.encodeOffsetX;
            int z = ((int) (entry >> 6) & 63) - engine.encodeOffsetZ,
                y = ((int) (entry >> 12) & 0xFFFF) - engine.encodeOffsetY;
            engine.setLightLevel(x, y, z,
                PackedRgbLight.packedMax(engine.getLightLevel(x, y, z), PackedRgbLight.decodeQueueLevel(entry)));
        }
        for (int i = 0; i < engine.decreaseQueueInitialLength; i++) {
            long entry = engine.decreaseQueue[i];
            int x = ((int) entry & 63) - engine.encodeOffsetX;
            int z = ((int) (entry >> 6) & 63) - engine.encodeOffsetZ,
                y = ((int) (entry >> 12) & 0xFFFF) - engine.encodeOffsetY;
            int mask = PackedRgbLight.channelPresenceMask(PackedRgbLight.decodeQueueLevel(entry));
            engine.setLightLevel(x, y, z, engine.getLightLevel(x, y, z) & ~mask);
        }
    }
    void changes(int cx, int cz, IntSet positions) {
        resetChecks();
        rewrite();
        Arrays.fill(columnY, Integer.MIN_VALUE);
        Arrays.fill(columnMinY, Integer.MAX_VALUE);
        var it = positions.iterator();
        while (it.hasNext()) {
            int p = it.nextInt(), y = p >> 8;
            if (engine.heightContext.containsBlockY(y)) {
                columnY[p & 255] = Math.max(columnY[p & 255], y);
                columnMinY[p & 255] = Math.min(columnMinY[p & 255], y);
            }
        }
        for (int col = 0; col < 256; col++)
            if (columnY[col] != Integer.MIN_VALUE) {
                int x = cx << 4 | col & 15, z = cz << 4 | col >> 4;
                direct(x, columnY[col], z, true, true);
                decreaseColumn(x, columnY[col], columnMinY[col], z, positions);
            }
        applyDelayed();
        it = positions.iterator();
        while (it.hasNext()) {
            int p = it.nextInt(), y = p >> 8;
            if (engine.heightContext.containsBlockY(y)) {
                engine.lastPositionsProcessed++;
                engine.checkBlock(cx << 4 | p & 15, y, cz << 4 | p >> 4 & 15);
            }
        }
        engine.performLightDecrease();
    }
    void light(Chunk chunk, boolean edges) {
        resetChecks();
        rewrite();
        int highest = engine.maxSection;
        var sections = chunk.getBlockStorageArray();
        for (; highest >= engine.minSection; highest--) {
            int slot = engine.heightContext.getStorageIndex(highest);
            if (slot >= 0 && slot < sections.length && sections[slot] != null && !sections[slot].isEmpty())
                break;
            checkNull(chunk.x, highest, chunk.z, false);
            for (var dir : PulsarEngine.ONLY_HORIZONTAL_DIRECTIONS) {
                if (engine.getNibbleFromCache(chunk.x + dir.x, highest, chunk.z + dir.z) == null)
                    continue;
                int sx = chunk.x << 4 | (dir.x > 0 ? 15 : 0), sz = chunk.z << 4 | (dir.z > 0 ? 15 : 0);
                for (int y = highest << 4; y <= (highest << 4 | 15); y++)
                    for (int i = 0; i < 16; i++)
                        engine.appendToIncreaseQueue(engine.entry(sx + (dir.x == 0 ? i : 0), y,
                            sz + (dir.z == 0 ? i : 0), PackedRgbLight.ALL_CHANNELS, 1L << dir.ordinal(), 0));
            }
        }
        if (highest >= engine.minSection)
            for (int z = chunk.z << 4; z < (chunk.z + 1) << 4; z++)
                for (int x = chunk.x << 4; x < (chunk.x + 1) << 4; x++)
                    direct(x, (highest << 4 | 15) + 1, z, false, false);
        if (edges)
            engine.performLightIncrease();
        for (int y = highest; y >= engine.minLightSection; y--)
            checkNull(chunk.x, y, chunk.z, false);
        if (edges)
            engine.checkPackedEdges(chunk, engine.minLightSection, highest);
        else {
            engine.propagateNeighbourLevels(chunk, engine.minLightSection, highest);
            engine.performLightIncrease();
        }
    }

}
