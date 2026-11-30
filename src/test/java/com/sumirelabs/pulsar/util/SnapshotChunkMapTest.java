/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import net.minecraft.world.chunk.Chunk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SnapshotChunkMapTest {

    @Test
    void distinctCoordinatesWithTheSameRawLongHashRemainIndependent() throws Exception {
        final SnapshotChunkMap chunks = new SnapshotChunkMap();
        final long firstKey = CoordinateUtils.getChunkKey(-7, -7);
        final long secondKey = CoordinateUtils.getChunkKey(0, 0);
        final long thirdKey = CoordinateUtils.getChunkKey(12, 12);
        final Chunk first = allocateChunk();
        final Chunk second = allocateChunk();
        final Chunk third = allocateChunk();

        assertEquals(Long.hashCode(firstKey), Long.hashCode(secondKey));
        assertEquals(Long.hashCode(secondKey), Long.hashCode(thirdKey));
        assertNotEquals(Long.hashCode(CoordinateUtils.mixChunkKey(firstKey)),
            Long.hashCode(CoordinateUtils.mixChunkKey(secondKey)));
        assertNotEquals(Long.hashCode(CoordinateUtils.mixChunkKey(secondKey)),
            Long.hashCode(CoordinateUtils.mixChunkKey(thirdKey)));

        chunks.put(firstKey, first);
        chunks.put(secondKey, second);
        chunks.put(thirdKey, third);
        assertSame(first, chunks.get(firstKey));
        assertSame(second, chunks.get(secondKey));
        assertSame(third, chunks.get(thirdKey));

        assertSame(second, chunks.remove(secondKey));
        assertNull(chunks.get(secondKey));
        assertSame(first, chunks.get(firstKey));
        assertSame(third, chunks.get(thirdKey));
    }

    @Test
    void readersObserveRemovalAndReplacementAtTheSameNegativeAndPositiveCoordinates() throws Exception {
        final SnapshotChunkMap chunks = new SnapshotChunkMap();
        final Chunk[] original = new Chunk[2049];
        final Chunk[] replacement = new Chunk[original.length];
        for (int index = 0; index < original.length; ++index) {
            original[index] = allocateChunk();
            replacement[index] = allocateChunk();
            chunks.put(key(index), original[index]);
        }
        final CyclicBarrier start = new CyclicBarrier(2);
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (boolean removing : new boolean[]{true, false}) {
                final var writer = executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    for (int index = 0; index < original.length; ++index) {
                        if (removing)
                            assertSame(original[index], chunks.remove(key(index)));
                        else
                            chunks.put(key(index), replacement[index]);
                    }
                    return null;
                });
                start.await(5, TimeUnit.SECONDS);
                for (int index = original.length - 1; index >= 0; --index) {
                    Chunk seen = chunks.get(key(index));
                    if (seen != null)
                        assertSame(removing ? original[index] : replacement[index], seen);
                }
                writer.get(5, TimeUnit.SECONDS);
                // Observe the detached state before scheduling re-registration at the same coordinates.
                for (int index = 0; index < original.length; ++index)
                    assertSame(removing ? null : replacement[index], chunks.get(key(index)));
            }
        }
    }

    private static long key(int index) {
        return CoordinateUtils.getChunkKey(index - 1024, index - 1024);
    }

    private static Chunk allocateChunk() throws Exception {
        final Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        final Field singleton = unsafeType.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        final Object unsafe = singleton.get(null);
        final Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
        return (Chunk) allocateInstance.invoke(unsafe, Chunk.class);
    }

}
