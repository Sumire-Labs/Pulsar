/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RgbSnapshotMaxNibblesTest {

    private static byte[] reference(byte[] r, byte[] g, byte[] b) {
        byte[] result = new byte[2048];
        for (int i = 0; i < result.length; i++) {
            int rv = r == null ? 0 : r[i] & 255, gv = g == null ? 0 : g[i] & 255, bv = b == null ? 0 : b[i] & 255;
            result[i] = (byte) (Math.max(rv & 15, Math.max(gv & 15, bv & 15))
                | Math.max(rv & 240, Math.max(gv & 240, bv & 240)));
        }
        return result;
    }

    private static byte[] plane(Random random, int kind) {
        if (kind == 0)
            return null;
        byte[] bytes = new byte[2048];
        if (kind == 1)
            random.nextBytes(bytes);
        else if (kind == 2)
            java.util.Arrays.fill(bytes, (byte) 0xFF);
        else
            for (int i = 0; i < bytes.length; i++) // sparse light, as around a few sources
                bytes[i] = random.nextInt(8) == 0 ? (byte) random.nextInt(256) : 0;
        return bytes;
    }

    @Test
    void matchesThePerCellMaximumForEveryPlaneCombination() {
        Random random = new Random(20261213L);
        for (int round = 0; round < 200; round++)
            for (int kinds = 0; kinds < 64; kinds++) {
                byte[] r = plane(random, kinds & 3), g = plane(random, kinds >> 2 & 3), b = plane(random, kinds >> 4);
                assertArrayEquals(reference(r, g, b), RgbSnapshot.maxNibbles(r, g, b), "kinds=" + kinds);
            }
    }

    @Test
    void comparesEveryNibblePairIndependently() {
        // All 256 value pairs in each nibble position of each byte of a word.
        for (int a = 0; a < 16; a++)
            for (int b = 0; b < 16; b++)
                for (int position = 0; position < 16; position++) {
                    byte[] left = new byte[2048], right = new byte[2048];
                    java.util.Arrays.fill(left, (byte) 0x5A);
                    java.util.Arrays.fill(right, (byte) 0xA5);
                    int at = 1024 + (position >> 1), shift = (position & 1) * 4;
                    left[at] = (byte) (left[at] & ~(15 << shift) | a << shift);
                    right[at] = (byte) (right[at] & ~(15 << shift) | b << shift);
                    assertArrayEquals(reference(left, right, null), RgbSnapshot.maxNibbles(left, right, null));
                }
    }

}
