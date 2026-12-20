/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Eight-bytes-at-a-time scans and comparisons for light planes and other byte arrays.
 *
 * <p>Java 8 has no array view handles, does not intrinsify {@link Arrays#equals(byte[], byte[])}, and
 * assembles {@link ByteBuffer#getLong(int)} on heap buffers one byte at a time, so it reads words through
 * {@code sun.misc.Unsafe}. Newer runtimes keep the JDK paths, which are intrinsics there, and never touch
 * {@code Unsafe}, whose memory access methods warn from Java 24.
 */
public final class ByteArrays {

    static final Words WORDS = Words.create();

    private ByteArrays() {}

    /** The eight bytes at {@code offset} as a little-endian long. */
    public static long getLongLE(final byte[] array, final int offset) {
        return WORDS.getLongLE(array, offset);
    }

    /** Store {@code value} little-endian in the eight bytes at {@code offset}. */
    public static void putLongLE(final byte[] array, final int offset, final long value) {
        WORDS.putLongLE(array, offset, value);
    }

    /** Same contract as {@link Arrays#equals(byte[], byte[])}: {@code null} equals only {@code null}. */
    public static boolean equals(final byte[] a, final byte[] b) {
        return WORDS.contentEquals(a, b);
    }

    /** Same contract as Java 9's {@code Arrays.equals(byte[], int, int, byte[], int, int)}. */
    public static boolean equals(final byte[] a, final int aFrom, final int aTo,
        final byte[] b, final int bFrom, final int bTo) {
        checkRange(a.length, aFrom, aTo);
        checkRange(b.length, bFrom, bTo);
        final int length = aTo - aFrom;
        return length == bTo - bFrom && WORDS.mismatch(a, aFrom, b, bFrom, length) < 0;
    }

    /** Same contract as Java 9's {@code Arrays.mismatch(byte[], byte[])}. */
    public static int mismatch(final byte[] a, final byte[] b) {
        final int length = Math.min(a.length, b.length);
        if (a == b)
            return -1;
        final int index = WORDS.mismatch(a, 0, b, 0, length);
        return index >= 0 || a.length == b.length ? index : length;
    }

    /** Whether every byte is zero. */
    public static boolean isAllZero(final byte[] array) {
        return WORDS.isAllZero(array);
    }

    private static void checkRange(final int length, final int from, final int to) {
        if (from > to)
            throw new IllegalArgumentException("fromIndex(" + from + ") > toIndex(" + to + ")");
        if (from < 0)
            throw new ArrayIndexOutOfBoundsException(from);
        if (to > length)
            throw new ArrayIndexOutOfBoundsException(to);
    }

    /** Word access, chosen once per runtime so the JIT can inline it through the constant {@link #WORDS}. */
    abstract static class Words {

        static Words create() {
            // Java 8 reports "1.8"; later runtimes report "9", "10", ...
            if (System.getProperty("java.specification.version", "").startsWith("1.")) {
                try {
                    return new UnsafeWords();
                } catch (final LinkageError | RuntimeException unavailable) {
                    // Without a usable Unsafe, the portable path is still correct, only slower.
                }
            }
            return new BufferWords();
        }

        abstract long getLongLE(byte[] array, int offset);

        abstract void putLongLE(byte[] array, int offset, long value);

        abstract boolean contentEquals(byte[] a, byte[] b);

        /** Index of the first differing byte in the two ranges of {@code length}, or -1. Ranges are checked. */
        abstract int mismatch(byte[] a, int aFrom, byte[] b, int bFrom, int length);

        abstract boolean isAllZero(byte[] array);
    }

    /** Java 8: {@code Unsafe.getLong} is an intrinsic there and reads a whole word. */
    @SuppressWarnings("removal")
    static final class UnsafeWords extends Words {

        private static final sun.misc.Unsafe UNSAFE;
        private static final long BASE;
        private static final boolean BIG_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN;

        static {
            final sun.misc.Unsafe unsafe;
            try {
                final Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                field.setAccessible(true);
                unsafe = (sun.misc.Unsafe) field.get(null);
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException("sun.misc.Unsafe is unavailable", e);
            }
            if (unsafe.arrayIndexScale(byte[].class) != 1)
                throw new IllegalStateException("Unexpected byte[] layout");
            UNSAFE = unsafe;
            BASE = unsafe.arrayBaseOffset(byte[].class);
        }

        @Override
        long getLongLE(final byte[] array, final int offset) {
            checkWord(array.length, offset);
            final long value = UNSAFE.getLong(array, BASE + offset);
            return BIG_ENDIAN ? Long.reverseBytes(value) : value;
        }

        @Override
        void putLongLE(final byte[] array, final int offset, final long value) {
            checkWord(array.length, offset);
            UNSAFE.putLong(array, BASE + offset, BIG_ENDIAN ? Long.reverseBytes(value) : value);
        }

        @Override
        boolean contentEquals(final byte[] a, final byte[] b) {
            if (a == b)
                return true;
            if (a == null || b == null || a.length != b.length)
                return false;
            return this.mismatch(a, 0, b, 0, a.length) < 0;
        }

        @Override
        int mismatch(final byte[] a, final int aFrom, final byte[] b, final int bFrom, final int length) {
            final long aBase = BASE + aFrom, bBase = BASE + bFrom;
            final int words = length & -Long.BYTES;
            int i = 0;
            for (; i < words; i += Long.BYTES)
                if (UNSAFE.getLong(a, aBase + i) != UNSAFE.getLong(b, bBase + i))
                    break;
            // Find the byte inside the differing word, or compare the tail.
            for (; i < length; i++)
                if (a[aFrom + i] != b[bFrom + i])
                    return i;
            return -1;
        }

        @Override
        boolean isAllZero(final byte[] array) {
            final int words = array.length & -Long.BYTES;
            int i = 0;
            for (; i < words; i += Long.BYTES)
                if (UNSAFE.getLong(array, BASE + i) != 0L)
                    return false;
            for (; i < array.length; i++)
                if (array[i] != 0)
                    return false;
            return true;
        }

        private static void checkWord(final int length, final int offset) {
            if (offset < 0 || offset > length - Long.BYTES)
                throw new ArrayIndexOutOfBoundsException(offset);
        }
    }

    /** Java 9+: heap buffer words and {@link Arrays#equals(byte[], byte[])} are intrinsics there. */
    static final class BufferWords extends Words {

        @Override
        long getLongLE(final byte[] array, final int offset) {
            return ByteBuffer.wrap(array).order(ByteOrder.LITTLE_ENDIAN).getLong(offset);
        }

        @Override
        void putLongLE(final byte[] array, final int offset, final long value) {
            ByteBuffer.wrap(array).order(ByteOrder.LITTLE_ENDIAN).putLong(offset, value);
        }

        @Override
        boolean contentEquals(final byte[] a, final byte[] b) {
            return Arrays.equals(a, b);
        }

        @Override
        int mismatch(final byte[] a, final int aFrom, final byte[] b, final int bFrom, final int length) {
            final ByteBuffer aWords = ByteBuffer.wrap(a).order(ByteOrder.nativeOrder());
            final ByteBuffer bWords = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder());
            final int words = length & -Long.BYTES;
            int i = 0;
            for (; i < words; i += Long.BYTES)
                if (aWords.getLong(aFrom + i) != bWords.getLong(bFrom + i))
                    break;
            for (; i < length; i++)
                if (a[aFrom + i] != b[bFrom + i])
                    return i;
            return -1;
        }

        @Override
        boolean isAllZero(final byte[] array) {
            final ByteBuffer view = ByteBuffer.wrap(array).order(ByteOrder.nativeOrder());
            final int words = array.length & -Long.BYTES;
            int i = 0;
            for (; i < words; i += Long.BYTES)
                if (view.getLong(i) != 0L)
                    return false;
            for (; i < array.length; i++)
                if (array[i] != 0)
                    return false;
            return true;
        }
    }
}
