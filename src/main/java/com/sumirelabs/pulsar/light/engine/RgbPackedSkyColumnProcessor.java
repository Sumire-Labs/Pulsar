/* SPDX-License-Identifier: LGPL-3.0-only
 * Pulsar's 1.12.2 sky-column rules, generalized to one packed RGB traversal.
 * Shared-queue design follows GTNewHorizons/SuperNova. Each component retains
 * Vanilla's full-strength direct-sky rule; weaker components use the shared BFS.
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;
import java.util.BitSet;

import com.sumirelabs.pulsar.api.RgbStateProperties;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.rgb.PackedRgbLight;
import com.sumirelabs.pulsar.rgb.RgbLightAccess;

import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.IntSet;

final class RgbPackedSkyColumnProcessor {

    private final RgbPackedSkyChannelEngine engine;
    private final boolean[] checked;
    private final SWMRNibbleArray[][] removed;
    /** Cache indices of the sections to unset at the end of a task. */
    private final BitSet unneeded = new BitSet();
    private static final int[] NO_DIRECT_SKY = {Integer.MAX_VALUE, 0};
    private static final net.minecraft.block.state.IBlockState AIR = net.minecraft.init.Blocks.AIR.getDefaultState();
    private static final int AIR_INFO = LightInfo.of(AIR);
    private final int[] columnY = new int[256], columnMinY = new int[256], whiteStops = new int[256];
    // One slot per column of the 5x5 chunk cache, with the filled slots listed for a cheap clear.
    private static final int PROFILE_SPAN = 5 * 16;
    private final int[][] profiles = new int[PROFILE_SPAN * PROFILE_SPAN][];
    private final int[] profileSlots = new int[PROFILE_SPAN * PROFILE_SPAN];
    private int profileCount;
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
        unneeded.clear();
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
        engine.assertWriteChunk(cx, cz);
        engine.rgb.discardPacked(idx);
        int highest = engine.minSection - 1;
        boolean[] empty = engine.getEmptinessMap(cx, cz);
        for (int sy = engine.maxSection; sy >= engine.minSection; sy--) {
            // New blocks count even if the task for them comes later.
            var section = engine.getChunkSection(cx, sy, cz);
            if (empty != null && !empty[sy - engine.minSection] || section != null && !section.isEmpty()) {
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
        unneeded.set(index(cx, cy, cz));
    }
    /** Unsets the sections without blocks around them once the light has spread, as the scalar sky engine does. */
    void unsetUnneeded() {
        for (int idx = unneeded.length(); (idx = unneeded.previousSetBit(idx - 1)) >= 0;)
            if (engine.rgb.present(idx) && isExtruded(idx))
                for (int c = 0; c < 3; c++)
                    if (engine.rgb.plane(c, idx) != null)
                        engine.rgb.plane(c, idx).setNull();
        unneeded.clear();
    }
    /** Whether a section would show the same light in every color without its own. */
    private boolean isExtruded(int idx) {
        engine.rgb.discardPacked(idx);
        for (int c = 0; c < 3; c++) {
            SWMRNibbleArray nib = engine.rgb.plane(c, idx), above = null;
            if (nib == null || nib.isNullNibbleUpdating())
                continue;
            for (int next = idx + 25; above == null && next < engine.nibbleCache.length; next += 25) {
                SWMRNibbleArray plane = engine.rgb.plane(c, next);
                if (plane != null && !plane.isNullNibbleUpdating()) {
                    engine.rgb.discardPacked(next);
                    above = plane;
                }
            }
            if (!nib.isExtrudedFrom(above))
                return false;
        }
        return true;
    }
    /**
     * Gives the sections around new blocks light of their own while it still is that of the section above. The blocks
     * can be in a chunk whose own task comes later, but light that spreads now already meets them.
     */
    private void initAroundNewBlocks() {
        for (int cz = -engine.chunkOffsetZ; cz < 5 - engine.chunkOffsetZ; cz++)
            for (int cx = -engine.chunkOffsetX; cx < 5 - engine.chunkOffsetX; cx++) {
                boolean[] empty = engine.getEmptinessMap(cx, cz);
                if (empty == null)
                    continue;
                for (int sy = engine.minSection; sy <= engine.maxSection; sy++) {
                    var section = empty[sy - engine.minSection] ? engine.getChunkSection(cx, sy, cz) : null;
                    if (section != null && !section.isEmpty())
                        initAround(cx, sy, cz);
                }
            }
    }
    private void initAround(int cx, int sy, int cz) {
        for (int z = Math.max(cz - 1, 1 - engine.chunkOffsetZ); z <= Math.min(cz + 1, 3 - engine.chunkOffsetZ); z++)
            for (int x = Math.max(cx - 1, 1 - engine.chunkOffsetX); x <= Math.min(cx + 1, 3 - engine.chunkOffsetX); x++)
                for (int y = sy + 1; y >= sy - 1; y--)
                    init(x, y, z, true, false);
    }
    void rewrite() {
        initAroundNewBlocks();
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
        int[] profile = columnProfile(x, z);
        int value = PackedRgbLight.ALL_CHANNELS;
        for (int i = 0; i < profile.length && profile[i] >= y; i += 2)
            value = profile[i + 1];
        return value;
    }
    private int[] columnProfile(int x, int z) {
        int lx = x + (engine.chunkOffsetX << 4), lz = z + (engine.chunkOffsetZ << 4);
        if ((lx | lz) < 0 || lx >= PROFILE_SPAN || lz >= PROFILE_SPAN)
            return profile(x, z);
        int slot = lx + PROFILE_SPAN * lz;
        int[] profile = profiles[slot];
        if (profile == null) {
            profile = profiles[slot] = profile(x, z);
            profileSlots[profileCount++] = slot;
        }
        return profile;
    }
    /** The highest y whose direct sky is not full white; every cell above it in the column is. */
    private int whiteStop(int x, int z) {
        int[] profile = columnProfile(x, z);
        return profile.length == 0 ? Integer.MIN_VALUE : profile[0];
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
        for (int i = 0; i < profileCount; i++)
            profiles[profileSlots[i]] = null;
        profileCount = 0;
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
        // Most of a column above the terrain is plain air under plain air, which passes direct sky
        // unchanged; skip the per-cell lookups for it unless air itself has been given a filter.
        int airProperties = RgbStateProperties.of(AIR);
        boolean airPasses = (airProperties & RgbStateProperties.DYNAMIC) == 0
            && RgbStateProperties.filter(airProperties) == 0 && LightInfo.canExtrudeDirectSky(15, AIR_INFO, AIR_INFO);
        for (int y = engine.maxLightSection << 4 | 15; y >= engine.minLightSection << 4; y--) {
            int idx = index(x >> 4, y >> 4, z >> 4);
            var section = engine.sectionCache[idx];
            if (section == null || section.isEmpty()) {
                aboveInfo = AIR_INFO;
                y &= ~15;
                continue;
            }
            var state = section.get(x & 15, y & 15, z & 15);
            if (airPasses && aboveInfo == AIR_INFO && engine.isPlainAir(state, idx))
                continue;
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
        // Walk the column profile alongside y instead of looking each cell up from the top.
        int[] profile = columnProfile(x, z);
        int value = PackedRgbLight.ALL_CHANNELS, next = 0;
        for (; next < profile.length && profile[next] > startY; next += 2)
            value = profile[next + 1];
        if (value == 0)
            return;
        checkNull(x >> 4, startY >> 4, z >> 4, extrude);
        long directions = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        for (int y = startY; y >= engine.minLightSection << 4; y--) {
            if ((y & 15) == 15)
                checkNull(x >> 4, y >> 4, z >> 4, extrude);
            for (; next < profile.length && profile[next] >= y; next += 2)
                value = profile[next + 1];
            if (value == 0)
                break;
            var state = engine.getBlockState(x, y, z);
            long sided = engine.isPlainAir(state, index(x >> 4, y >> 4, z >> 4))
                ? 0
                : PackedRgbChannelEngine.sided(engine.lightInfoAt(state, x, y, z));
            // Write on increase: the column's own old values may be cleared by its decrease.
            boolean appended = engine
                .appendToIncreaseQueue(engine.entry(x, y, z, value, directions, sided | PulsarEngine.FLAG_WRITE_LEVEL));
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
     * now, so they are not recognizable by value; remove every lit cell. The walk must not
     * stop at a block that stops direct sky: block states are read live, so that block can be
     * a replacement whose own notification is still queued, with the old direct light stored
     * in and below it. The direct pass and the decrease seeds restore whatever is still lit.
     *
     * For the same reason, a neighbour chunk's task can already have darkened a part of the
     * column. Old light may be left below that part, so the walk goes on past dark cells and
     * removes light that comes from nowhere.
     */
    private void decreaseColumn(int x, int top, int bottom, int z, IntSet positions) {
        // Everything above the highest change is unchanged, so without direct sky there now,
        // the column had none before either, unless what stops it is new as well and its own
        // task comes later. Scattered light is left to checkBlock.
        boolean hadSky = directAt(x, top + 1, z) != 0 || isStopNew(x, z);
        if (!hadSky)
            return;
        long directions = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        for (int y = top; y >= engine.minLightSection << 4; y--) {
            checkNull(x >> 4, y >> 4, z >> 4, true);
            int idx = index(x >> 4, y >> 4, z >> 4);
            if (engine.nibbleCache[idx] == null) {
                y &= ~15;
                continue;
            }
            boolean changed = positions.contains(y << 8 | (z & 15) << 4 | x & 15);
            int current = engine.getLightLevel(x, y, z), direct = directAt(x, y, z);
            // Stored light covers the old direct value. Channels no brighter than the new direct
            // value need no decrease; direct() raises them.
            int stale = changed ? current : current & PackedRgbLight.maskWhereGreater(current, direct);
            if (stale == 0) {
                // Nothing old is left below full white sky, nor below a block that stops all light.
                if (y < bottom && direct == PackedRgbLight.ALL_CHANNELS
                    || current == 0 && !changed && stopsLight(x, y, z))
                    break;
                // Below every change the old and new columns pass the same blocks, so old
                // direct sky stays at or below the new value from here down.
                hadSky &= current != 0 && y >= bottom;
                continue;
            }
            // Without old direct sky, only what no neighbour gives is left over.
            if (!hadSky && !changed)
                stale &= PackedRgbLight.maskWhereGreater(current, engine.neighbourLight(x, y, z, direct, current));
            // A changed cell can also have lit cells above it, as checkBlock would have decreased.
            if (stale != 0)
                engine.appendToDecreaseQueue(engine.entry(x, y, z, stale,
                    changed || !hadSky ? PulsarEngine.ALL_DIRECTIONS_BITSET : directions, 0));
        }
    }
    /** Whether the block that keeps direct sky out of a column still has the light from before it was there. */
    private boolean isStopNew(int x, int z) {
        int[] profile = columnProfile(x, z);
        int y = profile[profile.length - 2], light = engine.getLightLevel(x, y, z);
        return light != 0 && PackedRgbLight.anyComponentGreater(light, engine.neighbourLight(x, y, z, 0, light));
    }
    private boolean stopsLight(int x, int y, int z) {
        return LightInfo.opacity(engine.lightInfoAt(engine.getBlockState(x, y, z), x, y, z)) >= 15;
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
    /** Whether full white sky beside this cell could still brighten it. */
    private boolean whiteCouldRaise(int x, int y, int z) {
        return engine.couldRaise(PackedRgbLight.ALL_CHANNELS, engine.getLightLevel(x, y, z));
    }
    /**
     * Drops the directions of a full white direct seed that lead to a cell it cannot brighten, as the scalar
     * engine does: one that direct() already set to full white, or one that a neighbour chunk has lit. An open
     * column above the terrain otherwise visits every air cell once per neighbour only to find nothing to
     * raise. Tinted and sided seeds and the bottom of each white run keep their directions, so attenuation
     * starts exactly where it did.
     */
    private void trimWhiteSeeds(int firstSeed) {
        long[] queue = engine.increaseQueue;
        int shift = PackedRgbChannelEngine.RGB_DIRECTION_SHIFT, write = firstSeed;
        for (int read = firstSeed; read < engine.increaseQueueInitialLength; read++) {
            long seed = queue[read];
            if ((seed & PulsarEngine.FLAG_HAS_SIDED_TRANSPARENT_BLOCKS) != 0
                || PackedRgbLight.decodeQueueLevel(seed) != PackedRgbLight.ALL_CHANNELS) {
                queue[write++] = seed;
                continue;
            }
            int worldX = ((int) seed & 63) - engine.encodeOffsetX,
                worldZ = ((int) (seed >> 6) & 63) - engine.encodeOffsetZ;
            int x = worldX & 15, z = worldZ & 15;
            int y = ((int) (seed >> 12) & 0xFFFF) - engine.encodeOffsetY, column = x | z << 4;
            int directions = (int) (seed >>> shift) & 63;
            if (x < 15 ? y > whiteStops[column + 1] : !whiteCouldRaise(worldX + 1, y, worldZ))
                directions &= ~(1 << PulsarEngine.AxisDirection.POSITIVE_X.ordinal());
            if (x > 0 ? y > whiteStops[column - 1] : !whiteCouldRaise(worldX - 1, y, worldZ))
                directions &= ~(1 << PulsarEngine.AxisDirection.NEGATIVE_X.ordinal());
            if (z < 15 ? y > whiteStops[column + 16] : !whiteCouldRaise(worldX, y, worldZ + 1))
                directions &= ~(1 << PulsarEngine.AxisDirection.POSITIVE_Z.ordinal());
            if (z > 0 ? y > whiteStops[column - 16] : !whiteCouldRaise(worldX, y, worldZ - 1))
                directions &= ~(1 << PulsarEngine.AxisDirection.NEGATIVE_Z.ordinal());
            if (y - 1 > whiteStops[column])
                directions &= ~(1 << PulsarEngine.AxisDirection.NEGATIVE_Y.ordinal());
            if (directions != 0)
                queue[write++] = seed & ~(63L << shift) | (long) directions << shift;
        }
        engine.increaseQueueInitialLength = write;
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
                if (engine.getNibbleFromCache(chunk.x + dir.x, highest, chunk.z + dir.z) == null
                    || engine.rgb.full(index(chunk.x + dir.x, highest, chunk.z + dir.z)))
                    continue;
                int sx = chunk.x << 4 | (dir.x > 0 ? 15 : 0), sz = chunk.z << 4 | (dir.z > 0 ? 15 : 0);
                for (int y = highest << 4; y <= (highest << 4 | 15); y++)
                    for (int i = 0; i < 16; i++) {
                        int x = sx + (dir.x == 0 ? i : 0), z = sz + (dir.z == 0 ? i : 0);
                        if (whiteCouldRaise(x + dir.x, y, z + dir.z))
                            engine.appendToIncreaseQueue(
                                engine.entry(x, y, z, PackedRgbLight.ALL_CHANNELS, 1L << dir.ordinal(), 0));
                    }
            }
        }
        if (highest >= engine.minSection) {
            int firstSeed = engine.increaseQueueInitialLength;
            for (int z = chunk.z << 4; z < (chunk.z + 1) << 4; z++)
                for (int x = chunk.x << 4; x < (chunk.x + 1) << 4; x++) {
                    direct(x, (highest << 4 | 15) + 1, z, false, false);
                    whiteStops[x & 15 | (z & 15) << 4] = whiteStop(x, z);
                }
            trimWhiteSeeds(firstSeed);
        }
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
