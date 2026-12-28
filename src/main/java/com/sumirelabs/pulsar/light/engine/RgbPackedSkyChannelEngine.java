/* SPDX-License-Identifier: LGPL-3.0-only
 * SuperNova-style packed propagation with Pulsar's tested 1.12.2 sky-source rules.
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Set;

import com.sumirelabs.pulsar.rgb.PackedRgbLight;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.IntSet;

final class RgbPackedSkyChannelEngine extends PackedRgbChannelEngine {

    private final RgbPackedSkyColumnProcessor columns;
    RgbPackedSkyChannelEngine(World world, WorldHeightContext height, Set<Chunk> touched) {
        super(true, world, height, touched);
        columns = new RgbPackedSkyColumnProcessor(this);
    }
    @Override
    protected void initNibble(int cx, int cy, int cz, boolean extrude, boolean initRemoved) {
        columns.init(cx, cy, cz, extrude, initRemoved);
    }
    @Override
    protected void setNibbleNull(int cx, int cy, int cz) {
        columns.setNull(cx, cy, cz);
    }
    @Override
    protected void updateVisible() {
        releaseSections();
        super.updateVisible();
    }
    @Override
    protected void releaseSections() {
        columns.unsetUnneeded();
    }
    @Override
    protected void onDestroyCaches() {
        super.onDestroyCaches();
        columns.clear();
    }
    @Override
    protected void prepareBatchedEdgeChecks(int cx, int cz) {
        columns.prepareEdges(cx, cz);
    }
    // Null sections are checked across the task's 3x3, as the scalar sky engine checks them. The check runs
    // once per section y, so it must not depend on which cell reaches that y first. Centred on a cell in a
    // neighbouring chunk, it would initialise sections in the read-only halo.
    @Override
    protected void beforePropagation(int x, int y, int z) {
        columns.checkNull(2 - chunkOffsetX, y >> 4, 2 - chunkOffsetZ, true);
    }
    @Override
    protected void processBlockPositionChanges(Chunk chunk, int cx, int cz, IntSet positions) {
        columns.changes(cx, cz, positions);
    }
    @Override
    protected void propagateBlockChanges(Chunk chunk, int x, int y, int z) {
        var positions = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        positions.add(y << 8 | (z & 15) << 4 | x & 15);
        columns.changes(chunk.x, chunk.z, positions);
    }
    @Override
    protected void lightChunk(Chunk chunk, boolean edges) {
        columns.light(chunk, edges);
    }
    void checkPackedEdges(Chunk chunk, int from, int to) {
        super.checkChunkEdges(chunk, from, to);
    }
    // A decrease passing a tinted direct cell must restore it like a source; it is not 15,
    // so the decrease does not keep it on its own. A cell with less light is in a column that
    // just changed: the task for that column brings the new light, and spreads it.
    @Override
    protected int decreaseSource(IBlockState state, boolean air, int level, int x, int y, int z) {
        int direct = columns.tintedDirectAt(x, y, z);
        return direct & ~PackedRgbLight.maskWhereGreater(direct, level);
    }
    @Override
    protected void checkBlock(int x, int y, int z) {
        int current = getLightLevel(x, y, z);
        // Stored full channels stay sources, as before; tinted direct sky is recognized from the column.
        int sources = current & RgbPackedSkyColumnProcessor.fullMask(current) | columns.tintedDirectAt(x, y, z);
        setLightLevel(x, y, z, sources);
        if (sources != 0)
            appendToIncreaseQueue(entry(x, y, z, sources, ALL_DIRECTIONS_BITSET, FLAG_HAS_SIDED_TRANSPARENT_BLOCKS));
        // Equal/full source values do not prove the set of open faces is unchanged.
        appendToDecreaseQueue(entry(x, y, z, current, ALL_DIRECTIONS_BITSET, 0));
    }
    @Override
    protected int calculateLightValue(int x, int y, int z, int expect) {
        int level = expect & RgbPackedSkyColumnProcessor.fullMask(expect) | columns.tintedDirectAt(x, y, z);
        if (level == PackedRgbLight.ALL_CHANNELS || PackedRgbLight.anyComponentGreater(level, expect))
            return level;
        return neighbourLight(x, y, z, level, expect);
    }
    /** The brightest of {@code level} and what the cells around give, or the first value above {@code expect}. */
    int neighbourLight(int x, int y, int z, int level, int expect) {
        var state = getBlockState(x, y, z);
        int info = lightInfoAt(state, x, y, z);
        int filter = -1;
        for (var direction : AXIS_DIRECTIONS) {
            if (blocksSlabBoundary(info, state, direction.ordinal(), x, y, z))
                continue;
            int nx = x + direction.x, ny = y + direction.y, nz = z + direction.z, idx = section(nx, ny, nz);
            if (idx < 0 || idx >= nibbleCache.length)
                continue;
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
                // Edge reconciliation only compares with expect; a higher channel already differs.
                if (PackedRgbLight.anyComponentGreater(level, expect))
                    return level;
            }
        }
        return level;
    }

}
