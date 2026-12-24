/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.engine.LightInfo;

import net.minecraft.block.BlockSlab;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * Light for the cells that block changes have opened on a client whose light the server computes.
 *
 * <p>That light arrives some ticks after the blocks. Until then an opened cell is as dark as the solid block was: a
 * broken block leaves a black hole, and a machine is black all over for the moment after it is put together. This
 * spreads the light around such cells into them by the engines' rules. Light only passes through opened cells, so
 * the result never exceeds the server's, whose next snapshot replaces it. Client thread only.
 */
final class RgbOpenedCells {

    interface Views {

        /** The light of a chunk as drawn now, or null. */
        RgbClient.View get(int chunkX, int chunkZ);

    }

    interface Install {

        /** Draws a chunk with other light. */
        void accept(Chunk chunk, RgbSnapshot next, boolean sky);

    }

    // A server that refuses or never hears of a change sends no light for it.
    static final long LIFETIME_NANOS = 3_000_000_000L;
    private static final int LIMIT = 4096;
    /** By the ordinal of an engine direction: +x, -x, +z, -z, +y, -y. The opposite is the other one of a pair. */
    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DY = {0, 0, 0, 0, 1, -1}, DZ = {0, 0, 1, -1, 0, 0};
    private static final int UP = 4;

    private static final class Cell {

        final BlockPos pos;
        long expires;
        /** What light passes on its way in, read once for each spread. */
        IBlockState state;
        int info, filter;
        /** Block and sky light as {@link RgbSnapshot#levels}: from the server, and with what comes in. */
        final int[] sent = new int[2], levels = new int[2];

        Cell(BlockPos pos) {
            this.pos = pos;
        }

        /** Whether what passes depends on more than the block state. */
        boolean contextual() {
            return (info & LightInfo.CONTEXT_MASK) != 0;
        }

        /** @return whether light from the neighbour at a face makes this cell brighter */
        boolean enter(int lane, int light, IBlockState from, int neighbour, int face) {
            if (light == 0 || (neighbour & LightInfo.SIDED) != 0 && LightInfo.isFaceSolid(neighbour, face ^ 1)
                || face < UP && oppositeSlabs(state, info, from, neighbour))
                return false;
            int absorption = LightInfo.absorption(info, state, face);
            if (absorption >= 15)
                return false;
            int loss = absorption << 24 | RgbLightAccess.withFilter(filter, absorption);
            if (lane == 1 && face == UP && LightInfo.canExtrudeDirectSky(15, neighbour, info)) {
                // Full skylight falls straight down without fading.
                int full = (light & light >>> 1 & light >>> 2 & light >>> 3 & 0x01010101) * 15;
                loss = loss & ~full | filter & full;
            }
            int next = brighter(levels[lane], fade(light, loss));
            if (next == levels[lane])
                return false;
            levels[lane] = next;
            return true;
        }

    }

    private final Map<BlockPos, Cell> cells = new LinkedHashMap<>();
    private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
    private boolean stale;

    void clear() {
        cells.clear();
        stale = false;
    }

    /** A block changed how light passes a cell. */
    void add(BlockPos pos, long now) {
        // Cells stay in the order they expire.
        Cell cell = cells.remove(pos);
        if (cell == null) {
            if (cells.size() >= LIMIT)
                return;
            cell = new Cell(pos);
        }
        cell.expires = now + LIFETIME_NANOS;
        cells.put(cell.pos, cell);
        stale = true;
    }

    /** The server's light for a chunk replaced what was spread there. It may be older than the last changes. */
    void received(int chunkX, int chunkZ) {
        if (stale)
            return;
        for (BlockPos pos : cells.keySet())
            if (pos.getX() >> 4 == chunkX && pos.getZ() >> 4 == chunkZ) {
                stale = true;
                return;
            }
    }

    /** Lights the opened cells anew when something changed since the last time, and returns whether it did. */
    boolean light(World world, Views views, Install install, long now) {
        if (cells.isEmpty() || !stale && now - cells.values().iterator().next().expires < 0)
            return false;
        stale = false;
        boolean projected = RgbSettings.projectsGameplayLight();
        Map<Chunk, RgbSnapshot.Prediction[]> chunks = new IdentityHashMap<>();
        for (var iterator = cells.values().iterator(); iterator.hasNext();) {
            Cell cell = iterator.next();
            var view = views.get(cell.pos.getX() >> 4, cell.pos.getZ() >> 4);
            if (view != null)
                // Also for a cell that is over: its chunk returns to the server's light.
                chunks.computeIfAbsent(view.chunk(), chunk -> new RgbSnapshot.Prediction[]{
                    RgbSnapshot.Prediction.of(view.rgb()), RgbSnapshot.Prediction.of(view.skyRgb())});
            if (view == null || now - cell.expires >= 0)
                iterator.remove();
            else
                read(world, cell, view);
        }
        spread(world, views);
        for (var iterator = cells.values().iterator(); iterator.hasNext();) {
            Cell cell = iterator.next();
            var view = views.get(cell.pos.getX() >> 4, cell.pos.getZ() >> 4);
            var predictions = chunks.get(view.chunk());
            boolean known = (cell.sent[0] | cell.sent[1]) != 0 && !cell.contextual();
            for (int lane = 0; lane < 2; lane++) {
                int levels = cell.levels[lane];
                if (projected) // The brightest color is the brightness.
                    levels = brighter(cell.sent[lane],
                        levels & PackedRgbLight.ALL_CHANNELS | PackedRgbLight.maxComponent(levels) << 24);
                if (predictions[lane] == null || levels == cell.sent[lane])
                    continue;
                predictions[lane].set(cell.pos.getX(), cell.pos.getY(), cell.pos.getZ(), levels);
                known = false;
            }
            // The server's light for this change is here. A dark cell may still be waiting for it.
            if (known)
                iterator.remove();
        }
        chunks.forEach((chunk, predictions) -> {
            for (int lane = 0; lane < 2; lane++)
                if (predictions[lane] != null)
                    install.accept(chunk, predictions[lane].snapshot(), lane == 1);
        });
        return true;
    }

    private void read(World world, Cell cell, RgbClient.View view) {
        int x = cell.pos.getX(), y = cell.pos.getY(), z = cell.pos.getZ(), before = cell.info;
        cell.state = view.chunk().getBlockState(cell.pos);
        cell.info = info(world, view.chunk(), cell.state, x, y, z);
        // Some blocks look different once their block entity has its data, and rely on the light that changes with
        // it to be drawn again. The server's light can be here before that data.
        if (cell.info != before && cell.contextual())
            world.markBlockRangeForRenderUpdate(x, y, z, x, y, z);
        cell.filter = RgbLightAccess.packedFilter(world, cell.state,
            FluidLightBridge.rgbState(FluidLightBridge.capabilityOf(view.chunk()), x, y, z), x, y, z);
        for (int lane = 0; lane < 2; lane++)
            cell.levels[lane] = cell.sent[lane] = sent(view, lane, x, y, z);
    }

    private int info(World world, Chunk chunk, IBlockState state, int x, int y, int z) {
        int info = LightInfo.resolveContextual(LightInfo.of(state), state, world, at, x, y, z);
        Object fluids = FluidLightBridge.capabilityOf(chunk);
        return fluids == null ? info : FluidLightBridge.merge(info, fluids, x, y, z, world, at);
    }

    private static int sent(RgbClient.View view, int lane, int x, int y, int z) {
        RgbSnapshot snapshot = lane == 0 ? view.rgb() : view.skyRgb();
        return snapshot == null ? 0 : snapshot.fromServer().levels(x, y, z);
    }

    private void spread(World world, Views views) {
        // First what comes in from outside, then on from cell to cell.
        for (Cell cell : cells.values())
            for (int face = 0; face < 6; face++) {
                int x = cell.pos.getX() + DX[face], y = cell.pos.getY() + DY[face], z = cell.pos.getZ() + DZ[face];
                var view = cells.containsKey(at.setPos(x, y, z)) ? null : views.get(x >> 4, z >> 4);
                if (view == null)
                    continue;
                int block = sent(view, 0, x, y, z), sky = sent(view, 1, x, y, z);
                if ((block | sky) == 0)
                    continue;
                IBlockState state = view.chunk().getBlockState(at);
                int info = info(world, view.chunk(), state, x, y, z);
                cell.enter(0, block, state, info, face);
                cell.enter(1, sky, state, info, face);
            }
        for (int lane = 0; lane < 2; lane++) {
            var queue = new ArrayDeque<>(cells.values());
            for (Cell cell; (cell = queue.poll()) != null;)
                for (int side = 0; side < 6; side++) {
                    Cell next = cells.get(at.setPos(cell.pos.getX() + DX[side], cell.pos.getY() + DY[side],
                        cell.pos.getZ() + DZ[side]));
                    if (next != null && next.enter(lane, cell.levels[lane], cell.state, cell.info, side ^ 1))
                        queue.add(next);
                }
        }
    }

    /** Two opposite opaque half slabs side by side let nothing through, as in the engines. */
    private static boolean oppositeSlabs(IBlockState a, int infoA, IBlockState b, int infoB) {
        return LightInfo.opacity(infoA) >= 15 && LightInfo.opacity(infoB) >= 15
            && a.getBlock() instanceof BlockSlab first && !first.isDouble()
            && b.getBlock() instanceof BlockSlab second && !second.isDouble()
            && a.getValue(BlockSlab.HALF) != b.getValue(BlockSlab.HALF);
    }

    private static final int GUARD = 0x10101010;

    /** Four levels at once, one in each byte: what is left of {@code light} after {@code loss}. */
    private static int fade(int light, int loss) {
        int rest = (light | GUARD) - loss;
        return rest & (rest & GUARD) - ((rest & GUARD) >>> 4);
    }
    /** The brighter of two for each level. */
    private static int brighter(int a, int b) {
        int wins = (a | GUARD) - b & GUARD;
        int mask = wins - (wins >>> 4);
        return a & mask | b & ~mask;
    }

}
