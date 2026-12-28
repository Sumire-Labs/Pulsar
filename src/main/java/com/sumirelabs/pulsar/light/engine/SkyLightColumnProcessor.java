/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;
import java.util.BitSet;

import com.sumirelabs.pulsar.light.SWMRNibbleArray;

import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Handles skylight-specific vertical extrusion and batched changed-column
 * seeding. Horizontal BFS remains in {@link ScalarSkyEngine}.
 */
final class SkyLightColumnProcessor {

    private static final int COLUMN_COUNT = 16 * 16;
    private static final int COLUMN_MASK_WORDS = COLUMN_COUNT / Long.SIZE;

    private final ScalarSkyEngine engine;
    private final boolean[] nullPropagationChecks;
    private final SWMRNibbleArray[] removedNibbleCache;
    /** Cache indices of the sections to unset at the end of a task. */
    private final BitSet unneededSections = new BitSet();
    private final int[] columnMaxY = new int[COLUMN_COUNT];
    private final long[] changedColumnMask = new long[COLUMN_MASK_WORDS];
    private final IntOpenHashSet wrongCells = new IntOpenHashSet();

    SkyLightColumnProcessor(final ScalarSkyEngine engine) {
        this.engine = engine;
        this.nullPropagationChecks = new boolean[engine.heightContext.getTotalLightSections()];
        this.removedNibbleCache = new SWMRNibbleArray[engine.nibbleCache.length];
    }

    void initNibble(final int chunkX, final int chunkY, final int chunkZ,
        final boolean extrude, final boolean initRemovedNibbles) {
        final ScalarSkyEngine engine = this.engine;
        if (chunkY < engine.minLightSection || chunkY > engine.maxLightSection
            || engine.getChunkInCache(chunkX, chunkZ) == null) {
            return;
        }
        SWMRNibbleArray nibble = engine.getNibbleFromCache(chunkX, chunkY, chunkZ);
        if (nibble == null) {
            final int cacheIndex = chunkX + 5 * chunkZ + (5 * 5) * chunkY + engine.chunkSectionIndexOffset;
            nibble = NibbleArrayPublication.takeRemovedNibble(
                this.removedNibbleCache, cacheIndex, initRemovedNibbles);
            if (nibble == null)
                return;
            engine.setNibbleInCache(chunkX, chunkY, chunkZ, nibble);
        }
        this.initSkyNibble(nibble, chunkX, chunkY, chunkZ, extrude);
    }

    private void initSkyNibble(final SWMRNibbleArray nibble,
        final int chunkX, final int chunkY, final int chunkZ,
        final boolean extrude) {
        this.engine.assertWriteChunk(chunkX, chunkZ);
        final ScalarSkyEngine engine = this.engine;
        if (!nibble.isNullNibbleUpdating()) {
            return;
        }
        if (chunkY > engine.maxSection) {
            nibble.setFull();
            return;
        }
        if (chunkY < engine.minSection) {
            nibble.setNonNull();
            nibble.setZero();
            return;
        }

        if (extrude) {
            // The section gets light of its own, but still what it has shown until now: anything else would also
            // have to spread to the cells around it.
            final SWMRNibbleArray above = this.sectionAbove(
                chunkX + 5 * chunkZ + (5 * 5) * chunkY + engine.chunkSectionIndexOffset);
            nibble.setNonNull();
            if (above == null) {
                nibble.setFull();
            } else {
                nibble.extrudeLower(above);
            }
            return;
        }

        final boolean[] emptinessMap = engine.getEmptinessMap(chunkX, chunkZ);
        int lowestNonEmpty = engine.minSection - 1;
        for (int sectionY = engine.maxSection; sectionY >= engine.minSection; --sectionY) {
            if (emptinessMap != null) {
                if (emptinessMap[sectionY - engine.minSection]) {
                    continue;
                }
            } else {
                final ExtendedBlockStorage section = engine.getChunkSection(chunkX, sectionY, chunkZ);
                if (section == null || section.isEmpty()) {
                    continue;
                }
            }
            lowestNonEmpty = sectionY;
            break;
        }

        nibble.setNonNull();
        if (chunkY > lowestNonEmpty) {
            nibble.setFull();
        }
    }

    void setNibbleNull(final int chunkX, final int chunkY, final int chunkZ) {
        this.engine.assertWriteChunk(chunkX, chunkZ);
        this.unneededSections.set(chunkX + 5 * chunkZ + (5 * 5) * chunkY + this.engine.chunkSectionIndexOffset);
    }

    /**
     * Unsets the sections without blocks around them. From then on, they show the light of the section above. This
     * waits for the end of a task: where blocks were just removed, the new light has to spread first. A section whose
     * light still differs from the one above keeps it until a later task.
     */
    void unsetUnneededSections() {
        final SWMRNibbleArray[] cache = this.engine.nibbleCache;
        int index = this.unneededSections.length();
        while ((index = this.unneededSections.previousSetBit(index - 1)) >= 0) {
            final SWMRNibbleArray nibble = cache[index];
            if (nibble == null || nibble.isNullNibbleUpdating())
                continue;
            if (nibble.isExtrudedFrom(this.sectionAbove(index))) {
                nibble.setNull();
                this.engine.publishCacheNibble(index, nibble, false);
            }
        }
        this.unneededSections.clear();
    }

    /** The section whose bottom layer shows in the unset ones below it, or null where that is the open sky. */
    private SWMRNibbleArray sectionAbove(final int cacheIndex) {
        final SWMRNibbleArray[] cache = this.engine.nibbleCache;
        for (int index = cacheIndex + 5 * 5; index < cache.length; index += 5 * 5) {
            if (cache[index] != null && !cache[index].isNullNibbleUpdating())
                return cache[index];
        }
        return null;
    }

    /**
     * Gives the sections around new blocks light of their own. The task for those blocks may come later, but the
     * light that spreads now already meets them.
     */
    private void initAroundNewBlocks() {
        final ScalarSkyEngine engine = this.engine;
        final int minX = 1 - engine.chunkOffsetX, minZ = 1 - engine.chunkOffsetZ;
        for (int chunkZ = minZ; chunkZ < minZ + 3; ++chunkZ) {
            for (int chunkX = minX; chunkX < minX + 3; ++chunkX) {
                final boolean[] emptinessMap = engine.getEmptinessMap(chunkX, chunkZ);
                if (emptinessMap == null)
                    continue;
                for (int sectionY = engine.minSection; sectionY <= engine.maxSection; ++sectionY) {
                    final ExtendedBlockStorage section = engine.getChunkSection(chunkX, sectionY, chunkZ);
                    if (section != null && emptinessMap[sectionY - engine.minSection] && !section.isEmpty())
                        this.initAround(chunkX, sectionY, chunkZ, minX, minZ);
                }
            }
        }
    }

    private void initAround(final int chunkX, final int chunkY, final int chunkZ, final int minX, final int minZ) {
        for (int z = Math.max(chunkZ - 1, minZ); z <= Math.min(chunkZ + 1, minZ + 2); ++z) {
            for (int x = Math.max(chunkX - 1, minX); x <= Math.min(chunkX + 1, minX + 2); ++x) {
                for (int y = chunkY - 1; y <= chunkY + 1; ++y)
                    this.initNibble(x, y, z, true, false);
            }
        }
    }

    void rewriteNibbleCache() {
        this.initAroundNewBlocks();
        final SWMRNibbleArray[] cache = this.engine.nibbleCache;
        for (int index = 0; index < cache.length; ++index) {
            final SWMRNibbleArray nibble = cache[index];
            if (nibble != null && nibble.isNullNibbleUpdating()) {
                this.removedNibbleCache[index] = nibble;
                cache[index] = null;
                // A stable NULL nibble has no visible bytes to publish or copy.
                // Avoid a chunk lock and map lookup for every empty section.
                if (nibble.isDirty()) {
                    this.engine.publishCacheNibble(index, nibble, false);
                }
            }
        }
    }

    void clearCaches() {
        Arrays.fill(this.removedNibbleCache, null);
        this.unneededSections.clear();
    }

    void resetNullPropagationChecks() {
        Arrays.fill(this.nullPropagationChecks, false);
    }

    void prepareBatchedEdgeChecks(final int chunkX, final int chunkZ) {
        final ScalarSkyEngine engine = this.engine;
        this.resetNullPropagationChecks();
        this.rewriteNibbleCache();
        for (int sectionY = engine.maxLightSection; sectionY >= engine.minLightSection; --sectionY) {
            this.checkNullSection(chunkX, sectionY, chunkZ, true);
        }
    }

    boolean checkNullSection(final int chunkX, final int chunkY, final int chunkZ,
        final boolean extrudeInitialised) {
        final ScalarSkyEngine engine = this.engine;
        if (chunkY < engine.minLightSection || chunkY > engine.maxLightSection
            || this.nullPropagationChecks[chunkY - engine.minLightSection]) {
            return false;
        }
        this.nullPropagationChecks[chunkY - engine.minLightSection] = true;

        boolean needInitNeighbours = false;
        neighbourSearch : for (int deltaZ = -1; deltaZ <= 1; ++deltaZ) {
            for (int deltaX = -1; deltaX <= 1; ++deltaX) {
                final SWMRNibbleArray nibble = engine.getNibbleFromCache(chunkX + deltaX, chunkY, chunkZ + deltaZ);
                if (nibble != null && !nibble.isNullNibbleUpdating()) {
                    needInitNeighbours = true;
                    break neighbourSearch;
                }
            }
        }

        if (needInitNeighbours) {
            for (int deltaZ = -1; deltaZ <= 1; ++deltaZ) {
                for (int deltaX = -1; deltaX <= 1; ++deltaX) {
                    this.initNibble(
                        chunkX + deltaX, chunkY, chunkZ + deltaZ,
                        (deltaX | deltaZ) != 0 || extrudeInitialised, true);
                }
            }
        }
        return needInitNeighbours;
    }

    private int getLightLevelExtruded(final int worldX, final int worldY, final int worldZ) {
        final ScalarSkyEngine engine = this.engine;
        final int chunkX = worldX >> 4;
        int chunkY = worldY >> 4;
        final int chunkZ = worldZ >> 4;

        final int cacheIndex = chunkX + 5 * chunkZ + (5 * 5) * chunkY
            + engine.chunkSectionIndexOffset;
        if (engine.nibbleCache[cacheIndex] != null) {
            return engine.getLightLevel(
                cacheIndex,
                (worldX & 15) | ((worldZ & 15) << 4) | ((worldY & 15) << 8));
        }

        while (++chunkY <= engine.maxLightSection) {
            final int nextCacheIndex = chunkX + 5 * chunkZ + (5 * 5) * chunkY
                + engine.chunkSectionIndexOffset;
            if (engine.nibbleCache[nextCacheIndex] != null) {
                return engine.getLightLevel(
                    nextCacheIndex, (worldX & 15) | ((worldZ & 15) << 4));
            }
        }
        return 15;
    }

    int tryPropagateSkylight(final int worldX, int startY, final int worldZ,
        final boolean extrudeInitialised, final boolean delayLightSet) {
        final ScalarSkyEngine engine = this.engine;
        final int encodeOffset = engine.coordinateOffset;
        final long propagateDirection = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;

        final int extrudedLevel = this.getLightLevelExtruded(worldX, startY + 1, worldZ);
        if (extrudedLevel != 15) {
            return startY;
        }

        this.checkNullSection(worldX >> 4, startY >> 4, worldZ >> 4, extrudeInitialised);
        final int currentSky = 15;
        int aboveInfo = engine.lightInfoAt(
            engine.getBlockState(worldX, startY + 1, worldZ),
            worldX, startY + 1, worldZ);

        for (; startY >= (engine.minLightSection << 4); --startY) {
            if ((startY & 15) == 15) {
                this.checkNullSection(worldX >> 4, startY >> 4, worldZ >> 4, extrudeInitialised);
            }
            final int currentInfo = engine.lightInfoAt(
                engine.getBlockState(worldX, startY, worldZ), worldX, startY, worldZ);

            // Seed only full-strength direct sky. At water/partial geometry,
            // the preceding 15-valued seed hands propagation to normal BFS.
            // Seeding weakened values here disagreed with BFS through water
            // and could copy non-15 sky unchanged through empty sections.
            if (!LightInfo.canExtrudeDirectSky(currentSky, aboveInfo, currentInfo)) {
                break;
            }

            final long speculativeValue = PulsarEngine.encodeCoords(
                worldX, worldZ, startY, encodeOffset)
                | engine.encodeQueueLevel(currentSky)
                | (propagateDirection << PulsarEngine.DIRECTION_SHIFT)
                | PulsarEngine.sidedFlag(currentInfo);
            final boolean appended = engine.appendToIncreaseQueue(speculativeValue);

            if (engine.getNibbleFromCache(worldX >> 4, startY >> 4, worldZ >> 4) == null) {
                if (appended) {
                    --engine.increaseQueueInitialLength;
                }
                startY &= ~15;
                aboveInfo = LightInfo.of(Blocks.AIR.getDefaultState());
            } else {
                if (!delayLightSet) {
                    engine.setLightLevel(worldX, startY, worldZ, currentSky);
                }
                aboveInfo = currentInfo;
            }
        }
        return startY;
    }

    void processBlockPositionChanges(final int chunkX, final int chunkZ,
        final IntSet changedPositions) {
        final ScalarSkyEngine engine = this.engine;
        this.rewriteNibbleCache();
        Arrays.fill(this.nullPropagationChecks, false);

        final int minBlockY = engine.heightContext.getMinBlockY();
        final int maxBlockY = engine.heightContext.getMaxBlockY();
        Arrays.fill(this.changedColumnMask, 0L);

        IntIterator iterator = changedPositions.iterator();
        while (iterator.hasNext()) {
            final int packed = iterator.nextInt();
            final int worldY = packed >> 8;
            if (worldY < minBlockY || worldY > maxBlockY) {
                continue;
            }
            // Unset sections beside the change could not give their light back to it.
            this.checkNullSection(chunkX, worldY >> 4, chunkZ, true);
            final int column = packed & 255;
            final int wordIndex = column >>> 6;
            final long columnBit = 1L << (column & 63);
            if ((this.changedColumnMask[wordIndex] & columnBit) == 0L) {
                this.columnMaxY[column] = worldY;
                this.changedColumnMask[wordIndex] |= columnBit;
            } else if (worldY > this.columnMaxY[column]) {
                this.columnMaxY[column] = worldY;
            }
        }

        final long propagateDirection = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        final int encodeOffset = engine.coordinateOffset;
        // Bit order keeps the prior ascending-column queue seed order while
        // skipping untouched columns in sparse bulk edits.
        for (int wordIndex = 0; wordIndex < COLUMN_MASK_WORDS; ++wordIndex) {
            long columns = this.changedColumnMask[wordIndex];
            while (columns != 0L) {
                final int column = (wordIndex << 6) + Long.numberOfTrailingZeros(columns);
                columns &= columns - 1;
                final int maximumY = this.columnMaxY[column];
                final int worldX = (chunkX << 4) | (column & 15);
                final int worldZ = (chunkZ << 4) | (column >> 4);
                final int maximumPropagationY = this.tryPropagateSkylight(worldX, maximumY, worldZ, true, true);
                this.seedFullColumnDecrease(
                    worldX, maximumPropagationY, worldZ, propagateDirection, encodeOffset);
            }
        }

        this.applyDelayedQueue(engine.increaseQueue, engine.increaseQueueInitialLength, true);
        this.applyDelayedQueue(engine.decreaseQueue, engine.decreaseQueueInitialLength, false);

        iterator = changedPositions.iterator();
        while (iterator.hasNext()) {
            final int packed = iterator.nextInt();
            final int worldY = packed >> 8;
            if (worldY < minBlockY || worldY > maxBlockY) {
                continue;
            }
            ++engine.lastPositionsProcessed;
            engine.checkBlock(
                (chunkX << 4) | (packed & 15),
                worldY,
                (chunkZ << 4) | ((packed >> 4) & 15));
        }
        engine.performLightDecrease();
    }

    /**
     * Treats the cells in some layers of a chunk like changed blocks where their light is wrong. Goes from the top
     * down, since the sky above decides what is right below.
     */
    void checkLayers(final int chunkX, final int chunkZ, final BitSet layers) {
        final ScalarSkyEngine engine = this.engine;
        this.rewriteNibbleCache();
        for (int layer = layers.length(); (layer = layers.previousSetBit(layer - 1)) >= 0;) {
            final int worldY = engine.heightContext.getMinBlockY() + layer;
            if (engine.getNibbleFromCache(chunkX, worldY >> 4, chunkZ) == null)
                continue;
            this.wrongCells.clear();
            for (int column = 0; column < COLUMN_COUNT; ++column) {
                final int worldX = chunkX << 4 | (column & 15);
                final int worldZ = chunkZ << 4 | (column >> 4);
                if (this.isLightRight(worldX, worldY, worldZ))
                    continue;
                this.wrongCells.add(column | worldY << 8);
                // Direct sky that is gone takes back its light in all directions but up. Here the cell above may have
                // some, if a neighbour chunk was lit again before this one.
                if (engine.getLightLevel(worldX, worldY, worldZ) == 15) {
                    engine.appendToDecreaseQueue(
                        PulsarEngine.encodeCoords(worldX, worldZ, worldY, engine.coordinateOffset)
                            | engine.encodeQueueLevel(15)
                            | (1L << PulsarEngine.AxisDirection.POSITIVE_Y.ordinal() << PulsarEngine.DIRECTION_SHIFT));
                }
            }
            if (!this.wrongCells.isEmpty())
                this.processBlockPositionChanges(chunkX, chunkZ, this.wrongCells);
        }
    }

    /** Whether a cell has the light that comes straight down to it or, where none does, from beside it. */
    private boolean isLightRight(final int worldX, final int worldY, final int worldZ) {
        final ScalarSkyEngine engine = this.engine;
        final int level = engine.getLightLevel(worldX, worldY, worldZ);
        if (this.getLightLevelExtruded(worldX, worldY + 1, worldZ) == 15 && LightInfo.canExtrudeDirectSky(15,
            engine.lightInfoAt(engine.getBlockState(worldX, worldY + 1, worldZ), worldX, worldY + 1, worldZ),
            engine.lightInfoAt(engine.getBlockState(worldX, worldY, worldZ), worldX, worldY, worldZ))) {
            return level == 15;
        }
        if (level == 15)
            return false;
        final int expected = engine.calculateLightValue(worldX, worldY, worldZ, level);
        // The rest may come from a chunk that this client does not have.
        return expected == level || expected < level && this.isBesideMissingChunk(worldX, worldZ);
    }

    private boolean isBesideMissingChunk(final int worldX, final int worldZ) {
        for (final PulsarEngine.AxisDirection direction : PulsarEngine.ONLY_HORIZONTAL_DIRECTIONS) {
            if (this.engine.getChunkInCache((worldX + direction.x) >> 4, (worldZ + direction.z) >> 4) == null)
                return true;
        }
        return false;
    }

    void propagateBlockChange(final int blockX, final int blockY, final int blockZ) {
        final ScalarSkyEngine engine = this.engine;
        this.rewriteNibbleCache();
        Arrays.fill(this.nullPropagationChecks, false);

        this.checkNullSection(blockX >> 4, blockY >> 4, blockZ >> 4, true);
        final int maximumPropagationY = this.tryPropagateSkylight(blockX, blockY, blockZ, true, true);
        final long propagateDirection = PulsarEngine.AxisDirection.POSITIVE_Y.everythingButThisDirection;
        this.seedFullColumnDecrease(
            blockX, maximumPropagationY, blockZ,
            propagateDirection, engine.coordinateOffset);

        this.applyDelayedQueue(engine.increaseQueue, engine.increaseQueueInitialLength, true);
        this.applyDelayedQueue(engine.decreaseQueue, engine.decreaseQueueInitialLength, false);
        engine.checkBlock(blockX, blockY, blockZ);
        engine.performLightDecrease();
    }

    private void seedFullColumnDecrease(final int worldX, final int maximumPropagationY,
        final int worldZ, final long propagateDirection,
        final int encodeOffset) {
        final ScalarSkyEngine engine = this.engine;
        if (this.getLightLevelExtruded(worldX, maximumPropagationY, worldZ) != 15) {
            return;
        }
        this.checkNullSection(
            worldX >> 4, maximumPropagationY >> 4, worldZ >> 4, true);
        for (int currentY = maximumPropagationY; currentY >= (engine.minLightSection << 4); --currentY) {
            if ((currentY & 15) == 15) {
                this.checkNullSection(worldX >> 4, currentY >> 4, worldZ >> 4, true);
            }
            final SWMRNibbleArray nibble = engine.nibbleCache[(worldX >> 4) + 5 * (worldZ >> 4)
                + (5 * 5) * (currentY >> 4)
                + engine.chunkSectionIndexOffset];
            if (nibble == null) {
                currentY &= ~15;
                continue;
            }
            if (engine.getLightLevel(worldX, currentY, worldZ) != 15) {
                break;
            }
            engine.appendToDecreaseQueue(
                PulsarEngine.encodeCoords(worldX, worldZ, currentY, encodeOffset)
                    | engine.encodeQueueLevel(15)
                    | (propagateDirection << PulsarEngine.DIRECTION_SHIFT));
        }
    }

    private void applyDelayedQueue(final long[] queue, final int length, final boolean useLevel) {
        final ScalarSkyEngine engine = this.engine;
        final int decodeOffsetX = -engine.encodeOffsetX;
        final int decodeOffsetY = -engine.encodeOffsetY;
        final int decodeOffsetZ = -engine.encodeOffsetZ;
        for (int index = 0; index < length; ++index) {
            final long queueValue = queue[index];
            final int positionX = ((int) queueValue & 63) + decodeOffsetX;
            final int positionZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int positionY = (((int) queueValue >>> 12) & 0xFFFF) + decodeOffsetY;
            final int level = useLevel
                ? (int) ((queueValue >>> PulsarEngine.LIGHT_LEVEL_SHIFT) & 15)
                : 0;
            engine.setLightLevel(positionX, positionY, positionZ, level);
        }
    }

}
