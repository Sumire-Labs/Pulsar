/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.light.engine;

/** Test specification: plain integer relaxation, independent of engine queues,
 * LightInfo, packed arithmetic, cached face tables and vanilla light getters. */
final class ReferenceLightSolver {

    enum Kind {
        AIR, STONE, WATER, GLASS, RED_GLASS, BLUE_GLASS, TINTED, TOP_SLAB, BOTTOM_SLAB, STRONG, WEAK, GREEN,
        DIRECTIONAL, TRAY
    }
    static final int WIDTH = 32, HEIGHT = 16, SIZE = WIDTH * WIDTH * HEIGHT;
    private static final int[][] STEPS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    static int index(int x, int y, int z) {
        return x + WIDTH * (z + WIDTH * y);
    }
    static int emission(Kind kind, int channel, boolean scalar, boolean sky) {
        if (kind == Kind.GREEN && !sky)
            return scalar || channel == 1 ? 10 : 0;
        if (kind != Kind.STRONG && kind != Kind.WEAK)
            return 0;
        if (sky)
            return 15; // Explicit, fixed sky-source cells, not a model of sky-column creation.
        if (scalar)
            return kind == Kind.STRONG ? 15 : 6;
        int color = kind == Kind.STRONG ? 0xF24 : 0x161;
        return color >> (8 - channel * 4) & 15;
    }
    static int absorption(Kind kind, int channel, boolean scalar) {
        if (kind == Kind.STONE)
            return 15;
        if (kind == Kind.WATER)
            return 3;
        if (!scalar && (kind == Kind.RED_GLASS && channel != 0 || kind == Kind.BLUE_GLASS && channel != 2))
            return 15;
        return !scalar && kind == Kind.TINTED && channel != 0 ? 4 : 1;
    }
    /** What light loses on a step from one cell into the next, or 16 where a closed face stops it. */
    static int loss(Kind source, Kind dest, int dx, int dy, int dz, int channel, boolean scalar) {
        if (closed(dest, -dy) || blocksExit(source, dy)
            || dz != 0 && (dest == Kind.DIRECTIONAL || source == Kind.DIRECTIONAL)
            || dy == 0 && slab(dest) && slab(source) && dest != source)
            return 16;
        if (dest == Kind.DIRECTIONAL && dx > 0)
            return 5;
        return dest == Kind.TRAY && dy > 0 ? 2 : absorption(dest, channel, scalar);
    }
    private static boolean closed(Kind kind, int dy) {
        return kind == Kind.TOP_SLAB && dy > 0 || kind == Kind.BOTTOM_SLAB && dy < 0;
    }
    /** Light from below enters a tray through its solid bottom, at the cost of its opacity. None leaves there. */
    private static boolean blocksExit(Kind kind, int dy) {
        return closed(kind, dy) || kind == Kind.TRAY && dy < 0;
    }
    private static boolean slab(Kind kind) {
        return kind == Kind.TOP_SLAB || kind == Kind.BOTTOM_SLAB;
    }

    static int[][] solve(Kind[] cells, boolean scalar, boolean sky) {
        int[][] light = new int[scalar ? 1 : 3][SIZE];
        for (int pass = 0; pass < 64; pass++) {
            boolean changed = false;
            for (int y = 0; y < HEIGHT; y++)
                for (int z = 0; z < WIDTH; z++)
                    for (int x = 0; x < WIDTH; x++) {
                        int p = index(x, y, z);
                        Kind dest = cells[p];
                        for (int c = 0; c < light.length; c++) {
                            int level = emission(dest, c, scalar, sky);
                            for (int[] step : STEPS) {
                                int nx = x + step[0], ny = y + step[1], nz = z + step[2];
                                if (nx < 0 || nx >= WIDTH || ny < 0 || ny >= HEIGHT || nz < 0 || nz >= WIDTH)
                                    continue;
                                int loss = loss(cells[index(nx, ny, nz)], dest, -step[0], -step[1], -step[2], c, scalar);
                                level = Math.max(level, light[c][index(nx, ny, nz)] - loss);
                            }
                            if (level != light[c][p]) {
                                light[c][p] = level;
                                changed = true;
                            }
                        }
                    }
            if (!changed)
                return light;
        }
        throw new AssertionError("Reference relaxation did not converge");
    }

}
