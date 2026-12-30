/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;
import java.util.BitSet;

import javax.annotation.Nullable;

import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.ContextualLightPalette;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.state.IBlockState;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Scalar block-light engine. BFS propagation with per-block emission and
 * directional opacity. Mirrors {@code ScalarBlockEngine} from SuperNova
 * (1.7.10), with block-id lookups replaced by {@link IBlockState}.
 *
 * <p>For blocks that inherit Forge's context methods, opacity and emission
 * are memoised per state via {@link LightInfo}: the BFS hot loops read one
 * packed field instead of making virtual calls and hash lookups per visit.
 * Mod blocks that override the context-aware methods are detected once per
 * block class and queried with the engine's reusable mutable position, so
 * world/position-dependent light remains correct without per-visit garbage.
 */
@SuppressWarnings("deprecation")
public class ScalarBlockEngine extends PulsarEngine {

    private static final int PACKET_SECTION_HAS_LIGHT = 1 << 6;
    private static final byte[] SECTION_BOUNDARY_DIRECTIONS = sectionBoundaryDirections();
    private final int[] packetClearMasks;

    public ScalarBlockEngine(final World world, final WorldHeightContext heightContext) {
        super(false, world, heightContext);
        this.packetClearMasks = world.isRemote ? new int[heightContext.getTotalSections()] : null;
    }

    @Override
    protected boolean[] getEmptinessMap(final Chunk chunk) {
        return ((PulsarChunk) chunk).pulsar$getBlockEmptinessMap();
    }

    @Override
    protected void setEmptinessMap(final Chunk chunk, final boolean[] to) {
        ((PulsarChunk) chunk).pulsar$setBlockEmptinessMap(to);
    }

    @Override
    protected SWMRNibbleArray[] getNibblesOnChunk(final Chunk chunk) {
        return ((PulsarChunk) chunk).pulsar$getBlockNibbles();
    }

    @Override
    protected void setNibbles(final Chunk chunk, final SWMRNibbleArray[] to) {
        ((PulsarChunk) chunk).pulsar$setBlockNibbles(to);
    }

    @Override
    protected boolean canUseChunk(final Chunk chunk) {
        return ((PulsarChunk) chunk).pulsar$isLightUsable();
    }

    @Override
    protected void initNibble(final int chunkX, final int chunkY, final int chunkZ, final boolean extrude,
        final boolean initRemovedNibbles) {
        if (chunkY < this.minLightSection || chunkY > this.maxLightSection
            || this.getChunkInCache(chunkX, chunkZ) == null) {
            return;
        }
        final SWMRNibbleArray nib = this.nibbleCache[chunkX + 5 * chunkZ + (5 * 5) * chunkY
            + this.chunkSectionIndexOffset];
        if (nib == null) {
            if (!initRemovedNibbles) {
                return;
            }
            this.setNibbleInCache(chunkX, chunkY, chunkZ, new SWMRNibbleArray());
        } else {
            this.assertWriteChunk(chunkX, chunkZ);
            nib.setNonNull();
        }
    }

    @Override
    protected void setNibbleNull(final int chunkX, final int chunkY, final int chunkZ) {
        // Block light uses setHidden() — maintains data for decrease propagation
        final SWMRNibbleArray nib = this.nibbleCache[chunkX + 5 * chunkZ + (5 * 5) * chunkY
            + this.chunkSectionIndexOffset];
        if (nib != null) {
            this.assertWriteChunk(chunkX, chunkZ);
            nib.setHidden();
        }
    }

    @Override
    protected void checkBlock(final int worldX, final int worldY, final int worldZ) {
        this.checkBlock(worldX, worldY, worldZ, false);
    }

    /**
     * @param changedBlock the block at this position changed. Only then may a brighter result skip
     *        the decrease; other rechecks keep it, since they may be repairing inconsistent light.
     */
    private void checkBlock(final int worldX, final int worldY, final int worldZ, final boolean changedBlock) {
        final int encodeOffset = this.coordinateOffset;
        final int currentLevel = this.getLightLevel(worldX, worldY, worldZ);

        final IBlockState state = this.getBlockState(worldX, worldY, worldZ);
        final int info = this.lightInfoAt(state, worldX, worldY, worldZ);
        final int emission = LightInfo.emission(info);

        // No "level unchanged" early-out (upstream): an equal level cannot
        // prove the propagation DIRECTIONS are unchanged — a slab swap can
        // keep this cell's level while flipping which faces it feeds.
        this.setLightLevel(worldX, worldY, worldZ, emission);

        if (emission > 0) {
            this.appendToIncreaseQueue(encodeCoords(worldX, worldZ, worldY, encodeOffset)
                | this.encodeQueueLevel(emission)
                | (((long) ALL_DIRECTIONS_BITSET) << DIRECTION_SHIFT)
                | sidedFlag(info));
        }

        if (changedBlock && (emission > currentLevel || currentLevel == 0) && (info & BLOCKS_OUTGOING_LIGHT) == 0) {
            // Nothing can get darker: light that passed through this cell left it below the emission, and
            // the cell now sends out that on every face. Only light flowing into the cell is new.
            // A cell that already has its own level was lit by the task of a neighbour chunk. That task
            // stopped at the edge of its area, so the light has to spread from here once more.
            this.reseedInto(worldX, worldY, worldZ, emission, encodeOffset);
            return;
        }

        // No sided flag on the decrease (upstream): the flag would mask
        // decrease directions with the NEW block's occlusion, but the light
        // being erased flowed through the OLD block.
        this.appendToDecreaseQueue(encodeCoords(worldX, worldZ, worldY, encodeOffset)
            | this.encodeQueueLevel(currentLevel)
            | (((long) ALL_DIRECTIONS_BITSET) << DIRECTION_SHIFT));
    }

    /**
     * Queues each neighbour bright enough to raise this cell, propagating only into it. This replaces a
     * level-zero decrease, which would queue every lit neighbour.
     */
    private void reseedInto(final int worldX, final int worldY, final int worldZ, final int level,
        final int encodeOffset) {
        for (final AxisDirection direction : AXIS_DIRECTIONS) {
            final int x = worldX + direction.x;
            final int y = worldY + direction.y;
            final int z = worldZ + direction.z;
            final int neighbour = this.getLightLevel(x, y, z);
            if (neighbour - 1 <= level) {
                continue;
            }
            this.appendToIncreaseQueue(encodeCoords(x, z, y, encodeOffset)
                | this.encodeQueueLevel(neighbour)
                | ((1L << direction.oppositeOrdinal) << DIRECTION_SHIFT)
                | FLAG_RECHECK_LEVEL | FLAG_HAS_SIDED_TRANSPARENT_BLOCKS);
        }
    }

    @Override
    protected int calculateLightValue(final int worldX, final int worldY, final int worldZ, final int expect) {
        final IBlockState state = this.getBlockState(worldX, worldY, worldZ);
        return this.calculateLightValueWithInfo(worldX, worldY, worldZ, expect,
            state, this.lightInfoAt(state, worldX, worldY, worldZ));
    }

    private int calculateLightValueWithInfo(final int worldX, final int worldY, final int worldZ,
        final int expect, final IBlockState state, final int info) {
        int level = LightInfo.emission(info);

        if (level >= 14 || level > expect) {
            return level;
        }

        final int sectionOffset = this.chunkSectionIndexOffset;

        for (final AxisDirection direction : AXIS_DIRECTIONS) {
            final int offX = worldX + direction.x;
            final int offY = worldY + direction.y;
            final int offZ = worldZ + direction.z;

            final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;
            final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);

            final int neighbourLevel = this.getLightLevel(sectionIndex, localIndex);
            if (neighbourLevel <= level + 1)
                continue;
            if (blocksSourceFace(offX, offY, offZ, direction.oppositeOrdinal, LightInfo.REGISTRY)
                || blocksSlabBoundary(info, state, direction.ordinal(), worldX, worldY, worldZ))
                continue;

            final int absorption = LightInfo.absorption(info, state, direction.ordinal());
            final int attenuated = neighbourLevel - absorption;
            if (attenuated > level) {
                level = attenuated;
            }

            if (level > expect) {
                return level;
            }
        }

        return level;
    }

    @Override
    protected void propagateBlockChanges(final Chunk atChunk, final int blockX, final int blockY, final int blockZ) {
        this.checkBlock(blockX, blockY, blockZ, true);
        this.performLightDecrease();
    }

    @Override
    protected void processBlockPositionChanges(final Chunk chunk, final int chunkX, final int chunkZ,
        final IntSet changedPositions) {
        final int minBlockY = this.heightContext.getMinBlockY();
        final int maxBlockY = this.heightContext.getMaxBlockY();
        final IntIterator it = changedPositions.iterator();
        while (it.hasNext()) {
            final int packed = it.nextInt();
            final int worldY = packed >> 8;
            if (worldY < minBlockY || worldY > maxBlockY) {
                continue;
            }
            final int worldX = (chunkX << 4) | (packed & 15);
            final int worldZ = (chunkZ << 4) | ((packed >> 4) & 15);
            this.lastPositionsProcessed++;
            this.checkBlock(worldX, worldY, worldZ, true);
        }
        this.performLightDecrease();
    }

    /** Fits the light from section packets into its surroundings, which were lit with the sections before them. */
    public final void reconcilePacketBlockLight(final Chunk chunk, final Boolean[] emptySections,
        final BitSet sections, @Nullable final Int2IntOpenHashMap changes) {
        final boolean topologyChanged = this.packetChangesTopology(chunk, emptySections);
        // A decrease can immediately restore the same values. Compute the render
        // range from the dirty nibbles at publication instead of tracking each write.
        this.comparePacketRenderLight = this.isClientSide;
        try {
            // The two-chunk metadata halo is needed only to initialize topology.
            this.setupCaches((chunk.x << 4) + 7, 128, (chunk.z << 4) + 7, true, topologyChanged);
            if (this.getChunkInCache(chunk.x, chunk.z) != chunk)
                return;
            if (topologyChanged) {
                this.initializeLoadedSections(chunk, emptySections);
            }
            if (changes != null) {
                this.queuePacketChanges(chunk, changes);
                this.performLightDecrease();
            }
            for (int i = sections.nextSetBit(0); i >= 0; i = sections.nextSetBit(i + 1)) {
                for (final AxisDirection direction : AXIS_DIRECTIONS) {
                    // The section below checked the face between two new sections.
                    if (direction.y >= 0 || !sections.get(i - 1))
                        this.checkFace(chunk.x, this.minLightSection + i, chunk.z, direction);
                }
            }
            this.performLightDecrease();
            this.updateVisible();
        } finally {
            this.comparePacketRenderLight = false;
            this.destroyCaches();
        }
    }

    /** Carry block-light changes across faces whose old levels were overwritten by a section packet. */
    private void queuePacketChanges(final Chunk chunk, final Int2IntOpenHashMap changes) {
        final boolean darknessOnly = this.packetClearMasks != null
            && packetClearsOnly(changes);
        if (darknessOnly) {
            Arrays.fill(this.packetClearMasks, -1);
        }
        final var entries = changes.int2IntEntrySet().fastIterator();
        while (entries.hasNext()) {
            final var entry = entries.next();
            int pos = entry.getIntKey(), levels = entry.getIntValue();
            int x = (chunk.x << 4) | (pos & 15), y = pos >> 8, z = (chunk.z << 4) | ((pos >> 4) & 15);
            // Since the packet came, tasks of neighbour chunks may have taken light away, which must not come back, or
            // brought some that now has to leave with the old light.
            int present = this.getLightLevel(x, y, z);
            int oldLevel = Math.max(levels >> 4, present), newLevel = Math.min(levels & 15, present);
            long encoded = encodeCoords(x, z, y, this.coordinateOffset);
            if (oldLevel > newLevel) {
                int directions = ALL_DIRECTIONS_BITSET;
                if (darknessOnly) {
                    final int sectionMask = this.packetClearMask(chunk.x, y >> 4, chunk.z);
                    final int exits = SECTION_BOUNDARY_DIRECTIONS[pos & 4095];
                    directions = sectionMask & exits;
                    if ((sectionMask & PACKET_SECTION_HAS_LIGHT) != 0) {
                        this.setLightLevel(x, y, z, 0);
                        directions |= ALL_DIRECTIONS_BITSET & ~exits;
                    }
                } else {
                    this.setLightLevel(x, y, z, newLevel);
                }
                if (directions != 0) {
                    this.appendToDecreaseQueue(encoded | ((long) directions << DIRECTION_SHIFT)
                        | this.encodeQueueLevel(oldLevel));
                }
            }
            if (newLevel > 0) {
                IBlockState state = this.getBlockState(x, y, z);
                this.appendToIncreaseQueue(encoded | ((long) ALL_DIRECTIONS_BITSET << DIRECTION_SHIFT)
                    | this.encodeQueueLevel(newLevel)
                    | sidedFlag(this.lightInfoAt(state, x, y, z)) | FLAG_RECHECK_LEVEL);
            }
        }
    }

    /**
     * Corrects the light on both sides of a face of a new section. Its levels alone do not tell all: a slab can come or
     * go without a change of them, and light that left the section and came back in may have lost its way since.
     */
    private void checkFace(final int chunkX, final int sectionY, final int chunkZ, final AxisDirection out) {
        final int inside = chunkX + 5 * chunkZ + (5 * 5) * sectionY + this.chunkSectionIndexOffset;
        final int outside = inside + out.x + 5 * out.z + (5 * 5) * out.y;
        if (this.nibbleCache[inside] == null || this.nibbleCache[outside] == null
            || this.areBothEdgeSectionsZero(inside, outside))
            return;
        final int edge = out.x + out.y + out.z > 0 ? 15 : 0;
        for (int cell = 0; cell < 256; ++cell) {
            final int x = chunkX << 4 | (out.x != 0 ? edge : cell & 15);
            final int y = sectionY << 4 | (out.y != 0 ? edge : cell >> 4);
            final int z = chunkZ << 4 | (out.z != 0 ? edge : out.x != 0 ? cell & 15 : cell >> 4);
            if (this.getLightLevel(x, y, z) != 0 || this.getLightLevel(x + out.x, y + out.y, z + out.z) != 0) {
                this.correctLight(x, y, z);
                this.correctLight(x + out.x, y + out.y, z + out.z);
            }
        }
    }

    private void correctLight(final int x, final int y, final int z) {
        final int level = this.getLightLevel(x, y, z);
        final IBlockState state = this.getBlockState(x, y, z);
        final int info = this.lightInfoAt(state, x, y, z);
        // The server knows more about a light that depends on more than the state, or in a chunk that is not here.
        if (LightInfo.hasContextualValues(info))
            return;
        final int expected = this.calculateLightValueWithInfo(x, y, z, level, state, info);
        if (expected > level || expected < level && !this.isBesideMissingChunk(x, z))
            this.checkBlock(x, y, z);
    }

    private static boolean packetClearsOnly(final Int2IntOpenHashMap changes) {
        final IntIterator levels = changes.values().iterator();
        while (levels.hasNext()) {
            if ((levels.nextInt() & 15) != 0)
                return false;
        }
        return true;
    }

    /** A decrease cannot enter an already dark section before the increase pass. */
    private int packetClearMask(final int chunkX, final int sectionY, final int chunkZ) {
        final int slot = this.heightContext.getSectionIndex(sectionY);
        int mask = this.packetClearMasks[slot];
        if (mask != -1)
            return mask;
        final int center = chunkX + 5 * chunkZ + 25 * sectionY + this.chunkSectionIndexOffset;
        final SWMRNibbleArray source = this.nibbleCache[center];
        mask = source != null && source.hasUpdatingLight() ? PACKET_SECTION_HAS_LIGHT : 0;
        for (final AxisDirection direction : AXIS_DIRECTIONS) {
            final SWMRNibbleArray neighbour = this.nibbleCache[center + direction.x + 5 * direction.z
                + 25 * direction.y];
            if (neighbour != null && neighbour.hasUpdatingLight())
                mask |= 1 << direction.ordinal();
        }
        this.packetClearMasks[slot] = mask;
        return mask;
    }

    private static byte[] sectionBoundaryDirections() {
        final byte[] directions = new byte[4096];
        for (int cell = 0; cell < directions.length; ++cell) {
            final int x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
            for (final AxisDirection direction : AXIS_DIRECTIONS) {
                if (((x + direction.x) | (y + direction.y) | (z + direction.z)) >>> 4 != 0)
                    directions[cell] |= (byte) (1 << direction.ordinal());
            }
        }
        return directions;
    }

    private boolean packetChangesTopology(final Chunk chunk, final Boolean[] emptySections) {
        final boolean[] known = this.getEmptinessMap(chunk);
        if (known == null)
            return true;
        for (int index = 0; index < emptySections.length; ++index) {
            if (emptySections[index] != null && emptySections[index] != known[index])
                return true;
        }
        return false;
    }

    @Override
    protected void lightChunk(final Chunk chunk, final boolean needsEdgeChecks) {
        final int offX = chunk.x << 4;
        final int offZ = chunk.z << 4;
        final ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
        final Object fluidCapability = this.fluidCapCache[chunk.x + 5 * chunk.z + this.chunkIndexOffset];
        final int fluidSections = FluidLightBridge.sourceScanSections(
            fluidCapability, this.minSection, this.maxSection);

        for (int sectionY = this.minSection; sectionY <= this.maxSection; ++sectionY) {
            final int storageIndex = this.heightContext.getStorageIndex(sectionY);
            final ExtendedBlockStorage section = storageIndex >= 0 && storageIndex < sections.length
                ? sections[storageIndex]
                : null;
            if (section == null || section.isEmpty()) {
                continue;
            }
            // Local palettes can rule out all emitters with a bounded state scan.
            // A possible stored fluid still requires the full scan, even with a dark block palette.
            final Object blockData = section.getData();
            if ((fluidSections & (1 << (sectionY & 15))) == 0 && blockData instanceof ContextualLightPalette
                && ((((ContextualLightPalette) blockData).pulsar$lightPaletteFlags()
                    & ContextualLightPalette.MAY_EMIT) == 0)) {
                continue;
            }

            final int offY = sectionY << 4;
            final int sectionIdx = chunk.x + 5 * chunk.z + (5 * 5) * sectionY + this.chunkSectionIndexOffset;

            for (int index = 0; index < (16 * 16 * 16); ++index) {
                final int lx = index & 15;
                final int ly = index >>> 8;
                final int lz = (index >>> 4) & 15;

                final int worldX = offX | lx;
                final int worldY = offY | ly;
                final int worldZ = offZ | lz;

                final IBlockState state = this.getBlockStateFast(sectionIdx, lx, ly, lz);
                final int info = this.lightInfoAt(state, worldX, worldY, worldZ);
                final int emission = LightInfo.emission(info);
                if (emission <= 0) {
                    continue;
                }

                final int currentLevel = this.getLightLevel(worldX, worldY, worldZ);
                if (emission <= currentLevel) {
                    continue;
                }

                this.appendToIncreaseQueue(encodeCoords(worldX, worldZ, worldY, this.coordinateOffset)
                    | this.encodeQueueLevel(emission)
                    | (((long) ALL_DIRECTIONS_BITSET) << DIRECTION_SHIFT)
                    | sidedFlag(info));

                this.setLightLevel(worldX, worldY, worldZ, emission);
            }
        }

        if (needsEdgeChecks) {
            this.performLightIncrease();
            this.checkChunkEdges(chunk, this.minLightSection, this.maxLightSection);
        } else {
            this.propagateNeighbourLevels(chunk, this.minLightSection, this.maxLightSection);
            this.performLightIncrease();
        }
    }

    @Override
    protected void performLightIncrease() {
        // Render bounds only exist on a client; skip the call per written cell on servers.
        final boolean trackRenderPositions = this.isClientSide && !this.comparePacketRenderLight;
        long[] queue = this.increaseQueue;
        int queueReadIndex = 0;
        int queueLength = this.increaseQueueInitialLength;
        this.increaseQueueInitialLength = 0;
        final int decodeOffsetX = -this.encodeOffsetX;
        final int decodeOffsetY = -this.encodeOffsetY;
        final int decodeOffsetZ = -this.encodeOffsetZ;
        final int encodeOffset = this.coordinateOffset;
        final int sectionOffset = this.chunkSectionIndexOffset;

        while (queueReadIndex < queueLength) {
            final long queueValue = queue[queueReadIndex++];

            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            final int propagatedLevel = (int) ((queueValue >>> LIGHT_LEVEL_SHIFT) & 0xF);
            final AxisDirection[] checkDirections = OLD_CHECK_DIRECTIONS[(int) ((queueValue >>> DIRECTION_SHIFT)
                & 63L)];

            if ((queueValue & FLAG_RECHECK_LEVEL) != 0L) {
                if (this.getLightLevel(posX, posY, posZ) != propagatedLevel) {
                    continue;
                }
            } else if ((queueValue & FLAG_WRITE_LEVEL) != 0L) {
                // A decrease re-seeds an emitter it cleared with its own light. An earlier entry of this
                // pass may already have lit it brighter, and that entry queued its own propagation.
                if (this.getLightLevel(posX, posY, posZ) > propagatedLevel) {
                    continue;
                }
                this.setLightLevel(posX, posY, posZ, propagatedLevel);
            }

            final boolean hasSidedTransparent = (queueValue & FLAG_HAS_SIDED_TRANSPARENT_BLOCKS) != 0L;
            int srcBlockedFaces = 0;
            if (hasSidedTransparent) {
                final int srcIdx = (posX >> 4) + 5 * (posZ >> 4) + (5 * 5) * (posY >> 4) + sectionOffset;
                final IBlockState srcState = this.getBlockStateFast(srcIdx, posX & 15, posY & 15, posZ & 15);
                srcBlockedFaces = LightInfo.faceBits(this.lightInfoAt(srcState, posX, posY, posZ));
            }

            for (final AxisDirection propagate : checkDirections) {
                if ((srcBlockedFaces & (1 << propagate.ordinal())) != 0)
                    continue;

                final int offX = posX + propagate.x;
                final int offY = posY + propagate.y;
                final int offZ = posZ + propagate.z;

                final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;
                final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);

                final SWMRNibbleArray destinationNibble = this.nibbleCache[sectionIndex];
                if (destinationNibble == null) {
                    if (this.isClientSide && this.heightContext.containsBlockY(offY))
                        ((PulsarWorld) this.world).pulsar$getLightManager().continueBlockLight(offX, offY, offZ);
                    continue;
                }

                final int currentLevel = destinationNibble.getUpdating(localIndex);
                // Minimum absorption is 1, so propagatedLevel - 1 is the best
                // this neighbour could reach — skip the palette + LightInfo
                // reads entirely when it is already there (Starlight upstream
                // has the same early-out; ~half of frontier neighbours hit it).
                if (currentLevel >= propagatedLevel - 1) {
                    continue;
                }

                final IBlockState destState = this.getBlockStateFast(sectionIndex, offX & 15, offY & 15, offZ & 15);
                final boolean air = this.isPlainAir(destState, sectionIndex);
                // The earlier level guard proves this write for plain air. Its
                // opacity, emission and sided-source flags are all known zero.
                if (air) {
                    final int targetLevel = propagatedLevel - 1;
                    destinationNibble.set(localIndex, targetLevel);
                    if (trackRenderPositions) {
                        this.postLightUpdate(sectionIndex, offX & 15, offY & 15, offZ & 15);
                    }

                    if (targetLevel > 1) {
                        if (queueLength >= queue.length) {
                            if (queue.length >= MAX_QUEUE_SIZE) {
                                this.queueOverflowed = true;
                                continue;
                            }
                            queue = this.resizeIncreaseQueue();
                        }
                        queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | this.encodeQueueLevel(targetLevel)
                            | (propagate.everythingButTheOppositeDirection << DIRECTION_SHIFT);
                    }
                    continue;
                }
                final int destInfo = this.lightInfoAt(destState, offX, offY, offZ);
                // Only sided blocks can form a slab boundary; test the flag here instead of calling for every block.
                if ((destInfo & LightInfo.SIDED) != 0
                    && blocksSlabBoundary(destInfo, destState, propagate.oppositeOrdinal, offX, offY, offZ))
                    continue;
                final int absorption = LightInfo.absorption(destInfo, destState, propagate.oppositeOrdinal);

                final int targetLevel = propagatedLevel - absorption;
                if (targetLevel <= currentLevel) {
                    continue;
                }

                // Write through the already-resolved nibble: the guards above
                // proved this is a real change, so setLightLevel's no-op check
                // and index recompute would be pure overhead here.
                destinationNibble.set(localIndex, targetLevel);
                if (trackRenderPositions) {
                    this.postLightUpdate(sectionIndex, offX & 15, offY & 15, offZ & 15);
                }

                if (targetLevel > 1) {
                    if (queueLength >= queue.length) {
                        if (queue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        queue = this.resizeIncreaseQueue();
                    }
                    queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                        | this.encodeQueueLevel(targetLevel)
                        | (propagate.everythingButTheOppositeDirection << DIRECTION_SHIFT)
                        | sidedFlag(destInfo);
                }
            }
        }
        this.lastBfsIncreaseTotal += queueLength;
    }

    @Override
    protected void performLightDecrease() {
        // Render bounds only exist on a client; skip the call per written cell on servers.
        final boolean trackRenderPositions = this.isClientSide && !this.comparePacketRenderLight;
        long[] queue = this.decreaseQueue;
        long[] increaseQueue = this.increaseQueue;
        int queueReadIndex = 0;
        int queueLength = this.decreaseQueueInitialLength;
        this.decreaseQueueInitialLength = 0;
        int increaseQueueLength = this.increaseQueueInitialLength;
        final int decodeOffsetX = -this.encodeOffsetX;
        final int decodeOffsetY = -this.encodeOffsetY;
        final int decodeOffsetZ = -this.encodeOffsetZ;
        final int encodeOffset = this.coordinateOffset;
        final int sectionOffset = this.chunkSectionIndexOffset;

        while (queueReadIndex < queueLength) {
            final long queueValue = queue[queueReadIndex++];

            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            final int propagatedLevel = (int) ((queueValue >>> LIGHT_LEVEL_SHIFT) & 0xF);
            final AxisDirection[] checkDirections = OLD_CHECK_DIRECTIONS[(int) ((queueValue >>> DIRECTION_SHIFT) & 63)];

            // Closed faces do not hold the darkness back. The block may be new here, with light behind it that
            // passed before it was placed, and some faces take light in without letting any out.
            for (final AxisDirection propagate : checkDirections) {
                final int offX = posX + propagate.x;
                final int offY = posY + propagate.y;
                final int offZ = posZ + propagate.z;

                final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;

                final SWMRNibbleArray destinationNibble = this.nibbleCache[sectionIndex];
                if (destinationNibble == null) {
                    continue;
                }

                final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);
                final int currentLevel = destinationNibble.getUpdating(localIndex);
                if (currentLevel == 0) {
                    continue;
                }
                // Light that stays goes back only into the cell that just went dark. Every other dark cell
                // visits its own neighbours.
                if (currentLevel > propagatedLevel - 1) {
                    if (increaseQueueLength >= increaseQueue.length) {
                        if (increaseQueue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        increaseQueue = this.resizeIncreaseQueue();
                    }
                    increaseQueue[increaseQueueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                        | this.encodeQueueLevel(currentLevel)
                        | ((1L << propagate.oppositeOrdinal) << DIRECTION_SHIFT)
                        | FLAG_RECHECK_LEVEL | FLAG_HAS_SIDED_TRANSPARENT_BLOCKS;
                    continue;
                }

                final IBlockState state = this.getBlockStateFast(sectionIndex, offX & 15, offY & 15, offZ & 15);
                final boolean air = this.isPlainAir(state, sectionIndex);
                // The earlier level guard proves this write for plain air. Its
                // opacity, emission and sided-source flags are all known zero.
                if (air) {
                    final int targetLevel = propagatedLevel - 1;
                    destinationNibble.set(localIndex, 0);
                    if (trackRenderPositions) {
                        this.postLightUpdate(sectionIndex, offX & 15, offY & 15, offZ & 15);
                    }

                    if (targetLevel > 0) {
                        if (queueLength >= queue.length) {
                            if (queue.length >= MAX_QUEUE_SIZE) {
                                this.queueOverflowed = true;
                                continue;
                            }
                            queue = this.resizeDecreaseQueue();
                        }
                        queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | this.encodeQueueLevel(targetLevel)
                            | (propagate.everythingButTheOppositeDirection << DIRECTION_SHIFT);
                    }
                    continue;
                }
                final int info = this.lightInfoAt(state, offX, offY, offZ);
                final int absorption = LightInfo.absorption(info, state, propagate.oppositeOrdinal);

                final int targetLevel = propagatedLevel - absorption;
                final long sFlag = sidedFlag(info);

                if (currentLevel > targetLevel) {
                    if (increaseQueueLength >= increaseQueue.length) {
                        if (increaseQueue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        increaseQueue = this.resizeIncreaseQueue();
                    }
                    increaseQueue[increaseQueueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                        | this.encodeQueueLevel(currentLevel)
                        | ((1L << propagate.oppositeOrdinal) << DIRECTION_SHIFT)
                        | FLAG_RECHECK_LEVEL
                        | sFlag;
                    continue;
                }

                // currentLevel != 0 was checked above — direct write, no no-op guard needed.
                destinationNibble.set(localIndex, 0);
                if (trackRenderPositions) {
                    this.postLightUpdate(sectionIndex, offX & 15, offY & 15, offZ & 15);
                }

                final int emission = LightInfo.emission(info);
                if (emission > 0) {
                    if (increaseQueueLength >= increaseQueue.length) {
                        if (increaseQueue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        increaseQueue = this.resizeIncreaseQueue();
                    }
                    // The increase writes this light. Written here already, the cell would be cleared again
                    // on every later visit, and each visit would walk on past it once more.
                    increaseQueue[increaseQueueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                        | this.encodeQueueLevel(emission)
                        | (((long) ALL_DIRECTIONS_BITSET) << DIRECTION_SHIFT)
                        | FLAG_WRITE_LEVEL
                        | sFlag;
                }

                // Independent of the emission re-seed (upstream): the decrease
                // must keep walking past emitters, or removing a bright source
                // leaves a permanent ghost region behind any dimmer emitter.
                if (targetLevel > 0) {
                    if (queueLength >= queue.length) {
                        if (queue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        queue = this.resizeDecreaseQueue();
                    }
                    queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                        | this.encodeQueueLevel(targetLevel)
                        | (propagate.everythingButTheOppositeDirection << DIRECTION_SHIFT);
                }
            }
        }

        this.lastBfsDecreaseTotal += queueLength;
        this.increaseQueueInitialLength = increaseQueueLength;
        this.performLightIncrease();
    }

    @Override
    protected void onNibbleVisible(final int cacheIndex, final SWMRNibbleArray nibble) {
        this.copyVisibleNibbleToVanilla(cacheIndex, nibble, false);
    }

}
