/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import it.unimi.dsi.fastutil.HashCommon;

/**
 * White tints the client thread computed this frame, by the block whose eight cells they sample. Block entities
 * sample the corners they share with their neighbours, and particles in one block sample the same cells, so a
 * frame takes most tints many times. Light, dynamic lights and the ambient floor change between frames only.
 */
public final class RgbFrameTints {

    static final int NONE = -1;
    private static final int SIZE = 1 << 12;
    private static final int[] XS = new int[SIZE], YS = new int[SIZE], ZS = new int[SIZE];
    private static final int[] FRAMES = new int[SIZE], VALUES = new int[SIZE];
    private static volatile Thread owner;
    private static int frame = 1;

    private RgbFrameTints() {}
    /** Starts a frame on the client thread. Tints from earlier frames no longer count. */
    public static void beginFrame() {
        owner = Thread.currentThread();
        if (++frame == 0) {
            java.util.Arrays.fill(FRAMES, 0);
            frame = 1;
        }
    }
    /** Whether this thread draws the frames, the only one that may use this cache. */
    static boolean owns() {
        return Thread.currentThread() == owner;
    }
    /**
     * @return the slot of this frame's tint for block x, y, z, or for a miss {@code -2 - slot}, the slot
     *         {@link #put} fills
     */
    static int find(int x, int y, int z) {
        int slot = HashCommon.mix(x * 0x9E3779B1 ^ y * 0x85EBCA6B ^ z * 0xC2B2AE35) & (SIZE - 1);
        return FRAMES[slot] == frame && XS[slot] == x && YS[slot] == y && ZS[slot] == z ? slot : -2 - slot;
    }
    static int value(int slot) {
        return VALUES[slot];
    }
    /** Stores a tint at the slot of a miss from {@link #find}. */
    static void put(int miss, int x, int y, int z, int tint) {
        int slot = -2 - miss;
        XS[slot] = x;
        YS[slot] = y;
        ZS[slot] = z;
        VALUES[slot] = tint;
        FRAMES[slot] = frame;
    }

}
