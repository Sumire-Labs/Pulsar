/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ByteArraysTest {

    /** The selected strategy and the portable one, so both are checked on any test JVM. */
    private static List<ByteArrays.Words> strategies() {
        final List<ByteArrays.Words> words = new ArrayList<>();
        words.add(ByteArrays.Words.create());
        if (!(words.get(0) instanceof ByteArrays.BufferWords))
            words.add(new ByteArrays.BufferWords());
        return words;
    }

    private static int referenceMismatch(final byte[] a, final int aFrom, final byte[] b, final int bFrom,
        final int length) {
        for (int i = 0; i < length; i++)
            if (a[aFrom + i] != b[bFrom + i])
                return i;
        return -1;
    }

    @Test
    void java8UsesUnsafeWords() {
        final boolean java8 = System.getProperty("java.specification.version").startsWith("1.");
        assertEquals(java8, ByteArrays.WORDS instanceof ByteArrays.UnsafeWords);
    }

    @Test
    void wordsAreLittleEndianAndBoundsChecked() {
        final Random random = new Random(7);
        for (final ByteArrays.Words words : strategies()) {
            final byte[] data = new byte[37];
            random.nextBytes(data);
            for (int offset = 0; offset + Long.BYTES <= data.length; offset++) {
                long expected = 0L;
                for (int i = Long.BYTES - 1; i >= 0; i--)
                    expected = expected << 8 | data[offset + i] & 0xFF;
                assertEquals(expected, words.getLongLE(data, offset));
            }
            final byte[] target = new byte[16];
            words.putLongLE(target, 3, 0x0807060504030201L);
            assertTrue(Arrays.equals(new byte[] { 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0, 0 }, target));
            assertThrows(IndexOutOfBoundsException.class, () -> words.getLongLE(data, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> words.getLongLE(data, data.length - 7));
            assertThrows(IndexOutOfBoundsException.class, () -> words.putLongLE(target, 9, 0L));
        }
    }

    @Test
    void mismatchFindsTheFirstDifferenceInEveryWordAndTailPosition() {
        final Random random = new Random(11);
        for (final ByteArrays.Words words : strategies()) {
            for (final int length : new int[] { 0, 1, 7, 8, 9, 15, 16, 17, 40, 2048 }) {
                final byte[] a = new byte[length + 5];
                random.nextBytes(a);
                final int aFrom = random.nextInt(6), bFrom = random.nextInt(4);
                final byte[] b = new byte[length + 3];
                System.arraycopy(a, aFrom, b, bFrom, length);
                assertEquals(-1, words.mismatch(a, aFrom, b, bFrom, length));
                for (int at = 0; at < length; at += length > 64 ? 61 : 1) {
                    final byte[] changed = b.clone();
                    changed[bFrom + at] ^= 0x10;
                    assertEquals(referenceMismatch(a, aFrom, changed, bFrom, length),
                        words.mismatch(a, aFrom, changed, bFrom, length));
                }
            }
        }
    }

    @Test
    void contentEqualsMatchesArraysEquals() {
        final byte[] plane = new byte[2048];
        new Random(3).nextBytes(plane);
        for (final ByteArrays.Words words : strategies()) {
            assertTrue(words.contentEquals(null, null));
            assertTrue(words.contentEquals(plane, plane));
            assertTrue(words.contentEquals(plane, plane.clone()));
            assertFalse(words.contentEquals(plane, null));
            assertFalse(words.contentEquals(null, plane));
            assertFalse(words.contentEquals(plane, Arrays.copyOf(plane, 2047)));
            for (final int at : new int[] { 0, 7, 8, 1023, 2047 }) {
                final byte[] changed = plane.clone();
                changed[at]++;
                assertFalse(words.contentEquals(plane, changed));
            }
        }
    }

    @Test
    void isAllZeroChecksEveryByte() {
        for (final ByteArrays.Words words : strategies()) {
            for (final int length : new int[] { 0, 1, 7, 8, 9, 23, 2048 }) {
                final byte[] data = new byte[length];
                assertTrue(words.isAllZero(data));
                for (int at = 0; at < length; at += length > 64 ? 97 : 1) {
                    data[at] = (byte) 0x80;
                    assertFalse(words.isAllZero(data));
                    data[at] = 0;
                }
                if (length > 0) {
                    data[length - 1] = 1;
                    assertFalse(words.isAllZero(data));
                }
            }
        }
    }

    @Test
    void publicMismatchFollowsTheJava9Contract() {
        final byte[] abc = { 1, 2, 3 };
        assertEquals(-1, ByteArrays.mismatch(abc, abc));
        assertEquals(-1, ByteArrays.mismatch(abc, new byte[] { 1, 2, 3 }));
        assertEquals(1, ByteArrays.mismatch(abc, new byte[] { 1, 9, 3 }));
        assertEquals(3, ByteArrays.mismatch(abc, new byte[] { 1, 2, 3, 4 }));
        assertEquals(0, ByteArrays.mismatch(new byte[0], abc));
        assertThrows(NullPointerException.class, () -> ByteArrays.mismatch(abc, null));
        assertThrows(NullPointerException.class, () -> ByteArrays.mismatch(null, null));
    }

    @Test
    void rangeEqualsFollowsTheJava9Contract() {
        final byte[] layers = new byte[256];
        final byte[] layer = new byte[128];
        Arrays.fill(layer, (byte) 0x37);
        Arrays.fill(layers, 128, 256, (byte) 0x37);
        assertFalse(ByteArrays.equals(layers, 0, 128, layer, 0, 128));
        assertTrue(ByteArrays.equals(layers, 128, 256, layer, 0, 128));
        assertFalse(ByteArrays.equals(layers, 128, 256, layer, 0, 127));
        assertTrue(ByteArrays.equals(layers, 5, 5, layer, 9, 9));
        assertThrows(IllegalArgumentException.class, () -> ByteArrays.equals(layers, 2, 1, layer, 0, 0));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ByteArrays.equals(layers, -1, 1, layer, 0, 2));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ByteArrays.equals(layers, 0, 1, layer, 0, 129));
        assertThrows(NullPointerException.class, () -> ByteArrays.equals(null, 0, 0, layer, 0, 0));
    }
}
