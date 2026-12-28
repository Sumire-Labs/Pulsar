/* SPDX-License-Identifier: LGPL-3.0-only
 * Packed RGB propagation adapted from GTNewHorizons/SuperNova at
 * 22d8559c3064d77d115e58523c58cde824f4e214, with Pulsar's 1.12.2 state,
 * fluid/context snapshots and independent scalar gameplay lighting.
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Set;

import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.rgb.*;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntSet;

/** Packed block-light source scanning and change seeding. */
final class RgbPackedBlockChannelEngine extends PackedRgbChannelEngine {

    RgbPackedBlockChannelEngine(World world, WorldHeightContext height, Set<Chunk> touched) {
        super(false, world, height, touched);
    }
    @Override
    protected void checkBlock(int x, int y, int z) {
        checkBlock(x, y, z, false);
    }
    /**
     * @param changedBlock the block at this position changed. Only then may a brighter result skip
     *        the decrease; other rechecks keep it, since they may be repairing inconsistent light.
     */
    private void checkBlock(int x, int y, int z, boolean changedBlock) {
        int previous = getLightLevel(x, y, z);
        IBlockState state = getBlockState(x, y, z);
        int info = lightInfoAt(state, x, y, z), source = emission(state, x, y, z);
        setLightLevel(x, y, z, source);
        if (source != 0)
            appendToIncreaseQueue(entry(x, y, z, source, ALL_DIRECTIONS_BITSET, sided(info) | FLAG_WRITE_LEVEL));
        if (changedBlock
            && !PackedRgbLight.anyComponentGreater(previous, PackedRgbLight.packedSubRGB(source, MIN_ABSORPTION))
            && (info & BLOCKS_OUTGOING_LIGHT) == 0) {
            // No channel can get darker: light that passed through this cell left it below the source, and
            // the cell now sends out that on every face. Only light flowing into it is new.
            // A channel that already has its own level was lit by the task of a neighbour chunk. That task
            // stopped at the edge of its area, so the light has to spread from here once more.
            reseedInto(x, y, z, source);
            return;
        }
        // A zero old value is still useful: the decrease phase re-seeds adjacent sources
        // after an opaque block becomes transparent. Never mask this with the new faces.
        appendToDecreaseQueue(entry(x, y, z, previous, ALL_DIRECTIONS_BITSET, 0));
    }
    /** Queues each neighbour bright enough to raise this cell in some channel, propagating only into it. */
    private void reseedInto(int x, int y, int z, int level) {
        for (AxisDirection direction : AXIS_DIRECTIONS) {
            int nx = x + direction.x, ny = y + direction.y, nz = z + direction.z, idx = section(nx, ny, nz);
            if (idx < 0 || idx >= nibbleCache.length || nibbleCache[idx] == null)
                continue;
            int neighbour = getLightLevel(idx, cell(nx, ny, nz));
            if (!PackedRgbLight.anyComponentGreater(PackedRgbLight.packedSubRGB(neighbour, MIN_ABSORPTION), level))
                continue;
            appendToIncreaseQueue(entry(nx, ny, nz, neighbour, 1L << direction.oppositeOrdinal,
                FLAG_RECHECK_LEVEL | FLAG_HAS_SIDED_TRANSPARENT_BLOCKS));
        }
    }
    @Override
    protected int calculateLightValue(int x, int y, int z, int expect) {
        IBlockState state = getBlockState(x, y, z);
        int info = lightInfoAt(state, x, y, z);
        int level = emission(state, x, y, z);
        // Edge reconciliation only compares the result with expect. Once a channel exceeds it,
        // the answer cannot match, because the level only grows.
        if (PackedRgbLight.anyComponentGreater(level, expect))
            return level;
        int filter = -1;
        for (AxisDirection direction : AXIS_DIRECTIONS) {
            if (blocksSlabBoundary(info, state, direction.ordinal(), x, y, z))
                continue;
            int nx = x + direction.x, ny = y + direction.y, nz = z + direction.z;
            int neighbour = getLightLevel(nx, ny, nz);
            if (!PackedRgbLight.anyComponentGreater(neighbour, level))
                continue; // Absorption only lowers it, so this face cannot raise any channel.
            if (filter == -1)
                filter = filter(state, x, y, z);
            int candidate = PackedRgbLight.packedSubRGB(neighbour,
                absorption(info, state, direction.ordinal(), filter));
            if (PackedRgbLight.anyComponentGreater(candidate, level)
                && !blocksSourceFace(nx, ny, nz, direction.oppositeOrdinal, LightInfo.SIDED)) {
                level = PackedRgbLight.packedMax(level, candidate);
                if (PackedRgbLight.anyComponentGreater(level, expect))
                    return level;
            }
        }
        return level;
    }
    @Override
    protected void propagateBlockChanges(Chunk chunk, int x, int y, int z) {
        checkBlock(x, y, z, true);
        performLightDecrease();
    }
    @Override
    protected void processBlockPositionChanges(Chunk chunk, int cx, int cz, IntSet positions) {
        IntIterator it = positions.iterator();
        while (it.hasNext()) {
            int packed = it.nextInt(), y = packed >> 8;
            if (!heightContext.containsBlockY(y))
                continue;
            ++lastPositionsProcessed;
            checkBlock((cx << 4) | packed & 15, y, (cz << 4) | packed >> 4 & 15, true);
        }
        performLightDecrease();
    }
    @Override
    protected void lightChunk(Chunk chunk, boolean needsEdgeChecks) {
        var sections = chunk.getBlockStorageArray();
        Object capability = fluidCapCache[chunk.x + 5 * chunk.z + chunkIndexOffset];
        int fluidSections = FluidLightBridge.sourceScanSections(capability, minSection, maxSection);
        for (int sy = minSection; sy <= maxSection; sy++) {
            int index = heightContext.getStorageIndex(sy);
            var section = index < 0 || index >= sections.length ? null : sections[index];
            boolean fluids = fluidSections == -1
                ? FluidLightBridge.mayHaveFluidStates(capability, sy, sy)
                : (fluidSections & (1 << (sy & 15))) != 0;
            boolean absolute = section != null
                && (!(section.getData() instanceof RgbFilterPalette palette) || palette.pulsar$mayEmitAbsoluteRgb());
            if (!fluids && !absolute && (section == null || section.isEmpty()
                || section.getData() instanceof com.sumirelabs.pulsar.light.ContextualLightPalette palette
                    && (palette.pulsar$lightPaletteFlags()
                        & com.sumirelabs.pulsar.light.ContextualLightPalette.MAY_EMIT) == 0))
                continue;
            int idx = chunk.x + 5 * chunk.z + 25 * sy + chunkSectionIndexOffset;
            for (int local = 0; local < 4096; local++) {
                int x = chunk.x * 16 + (local & 15), y = sy * 16 + (local >> 8), z = chunk.z * 16 + (local >> 4 & 15);
                IBlockState state = getBlockStateFast(idx, x & 15, y & 15, z & 15);
                int source = emission(state, x, y, z);
                if (source == 0)
                    continue;
                int current = getLightLevel(idx, local);
                if (!PackedRgbLight.anyComponentGreater(source, current))
                    continue;
                int merged = PackedRgbLight.packedMax(current, source);
                setLightLevel(x, y, z, merged);
                appendToIncreaseQueue(
                    entry(x, y, z, merged, ALL_DIRECTIONS_BITSET, sided(lightInfoAt(state, x, y, z))));
            }
        }
        if (needsEdgeChecks) {
            performLightIncrease();
            checkChunkEdges(chunk, minLightSection, maxLightSection);
        } else {
            propagateNeighbourLevels(chunk, minLightSection, maxLightSection);
            performLightIncrease();
        }
    }

}
