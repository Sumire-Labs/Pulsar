/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.time.Duration;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import static org.junit.jupiter.api.Assertions.*;

class LightQueueTest {

    @Test
    void drainingOrRemovingTheLastBatchReleasesStalePriorityEntries() throws Exception {
        for (int path = 0; path < 5; path++) {
            final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
            for (int round = 0; round < 32; round++) {
                queue.queueBlockChange(0, 64, 0);
                queue.queueEdgeCheck(0, 0, 0, true);
                queue.queueChunkLight(0, 0, new net.minecraft.world.chunk.Chunk(null, 0, 0), 1L);
                final Future<Void> completion = queue.getPendingWorkFuture(0L);
                if (path == 4) {
                    queue.removeChunk(0, 0);
                } else {
                    final ChunkTasks task = switch (path) {
                        case 0 -> queue.claimChunk(0L);
                        case 1 -> queue.removeFirstBlockChangeTask();
                        case 2 -> queue.removeFirstInitialLightTask();
                        default -> queue.removeFirstTask();
                    };
                    assertNotNull(task);
                    assertFalse(completion.isDone());
                    assertTrue(queue.hasWork());
                    queue.completeTask(task);
                }
                assertTrue(completion.isDone());
                assertFalse(queue.hasWork());
            }
            // Lazy indexes must not retain completed ChunkTasks (and their chunks)
            // indefinitely after another dequeue path drained the actual queue.
            for (String name : new String[]{"maintenanceTasks", "blockChangeKeys", "initialLightKeys"}) {
                var field = LightQueue.class.getDeclaredField(name);
                field.setAccessible(true);
                Object index = field.get(queue);
                assertEquals(0, index.getClass().getMethod("size").invoke(index), "path=" + path + " " + name);
            }
        }
    }

    @Test
    void coalescesWakeSignalsWhileLaneIsActive() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);

        queue.queueBlockChange(1, 64, 1);
        queue.queueBlockChange(2, 64, 2);
        queue.queueBlockChange(2, 64, 2);
        queue.queueEdgeCheck(0, 0, 0, true);
        queue.queueBlockChange(32, 64, 0);

        assertEquals(1, queue.clearWorkSignal());
        assertEquals(0, queue.clearWorkSignal());
        assertEquals(2, queue.size());
    }

    @Test
    void inFlightTaskKeepsLaneActiveWithoutAnotherSignal() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        queue.queueBlockChange(1, 64, 1);
        assertEquals(1, queue.clearWorkSignal());

        final ChunkTasks first = queue.removeFirstBlockChangeTask();
        assertNotNull(first);
        assertTrue(queue.isEmpty());
        assertTrue(queue.hasWork());

        queue.queueBlockChange(17, 64, 1);

        assertFalse(queue.isEmpty());
        assertTrue(queue.hasWork());
        assertEquals(0, queue.clearWorkSignal());

        queue.completeTask(first);
        final ChunkTasks second = queue.removeFirstBlockChangeTask();
        assertNotNull(second);
        queue.completeTask(second);
        assertFalse(queue.hasWork());
    }

    @Test
    void idleLaneSignalsWorkQueuedAfterWorkerEmptyCheck() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        queue.queueBlockChange(1, 64, 1);
        assertTimeoutPreemptively(Duration.ofSeconds(5), queue::waitForWork);

        final ChunkTasks first = queue.removeFirstBlockChangeTask();
        assertNotNull(first);
        queue.completeTask(first);
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasWork());

        // Models an enqueue between the worker's empty check and acquire.
        queue.queueBlockChange(17, 64, 1);
        assertTimeoutPreemptively(Duration.ofSeconds(5), queue::waitForWork);
        assertEquals(0, queue.clearWorkSignal());

        final ChunkTasks second = queue.removeFirstBlockChangeTask();
        assertNotNull(second);
        queue.completeTask(second);
    }

    @Test
    void removedLastTaskDoesNotSuppressNextIdleTransition() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        final long firstKey = CoordinateUtils.getChunkKey(0, 0);
        queue.queueBlockChange(1, 64, 1);
        final Future<Void> firstCompletion = queue.getPendingWorkFuture(firstKey);
        assertNotNull(firstCompletion);

        queue.removeChunk(0, 0);

        assertTrue(firstCompletion.isDone());
        assertFalse(queue.hasWork());

        queue.queueBlockChange(17, 64, 1);

        // One stale permit remains for the removed task, and the new idle
        // transition must still issue its own permit.
        assertEquals(2, queue.clearWorkSignal());
        final ChunkTasks next = queue.removeFirstBlockChangeTask();
        assertNotNull(next);
        queue.completeTask(next);
        assertFalse(queue.hasWork());
    }

    @Test
    void explicitWakeRemainsUnconditionalWhenLaneIsIdle() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        assertTrue(queue.isEmpty());
        assertFalse(queue.hasWork());

        queue.wakeUp();

        assertEquals(1, queue.clearWorkSignal());
    }

    @Test
    void rejectedGenerationDoesNotAddWakeSignal() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        assertTrue(queue.queueInitialLightEdgeCheckAllSections(0, 0, true, 9L, 0));
        assertEquals(1, queue.clearWorkSignal());

        assertFalse(queue.queueInitialLightEdgeCheckAllSections(0, 0, true, 8L, 1));

        assertEquals(0, queue.clearWorkSignal());
    }

    @Test
    void dequeuedValueTaskRemainsPendingUntilWorkerCompletesIt() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        final long key = CoordinateUtils.getChunkKey(2, -3);
        queue.queueBlockChange(32, 64, -48);

        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        final Future<Void> completion = queue.getPendingWorkFuture(key);

        assertNotNull(task);
        assertNotNull(completion);
        assertTrue(queue.hasWork());
        assertTrue(queue.hasPendingWork(2, -3));
        assertSame(completion, queue.getPendingWorkFuture(key));
        assertFalse(completion.isDone());

        queue.completeTask(task);

        assertFalse(queue.hasPendingWork(2, -3));
        assertFalse(queue.hasWork());
        assertTrue(completion.isDone());
    }

    @Test
    void completingInFlightBatchDoesNotHideNewBatchForSameChunk() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        final long key = CoordinateUtils.getChunkKey(0, 0);
        queue.queueBlockChange(1, 32, 1);
        final ChunkTasks first = queue.removeFirstBlockChangeTask();
        final Future<Void> firstCompletion = queue.getPendingWorkFuture(key);

        queue.queueBlockChange(2, 32, 2);
        queue.completeTask(first);
        final Future<Void> secondCompletion = queue.getPendingWorkFuture(key);

        assertNotNull(firstCompletion);
        assertNotNull(secondCompletion);
        assertTrue(queue.hasPendingWork(0, 0));
        assertNotSame(firstCompletion, secondCompletion);
        assertSame(secondCompletion, queue.getPendingWorkFuture(key));

        final ChunkTasks second = queue.removeFirstBlockChangeTask();
        assertNotNull(second);
        queue.completeTask(second);
        assertFalse(queue.hasPendingWork(0, 0));
    }

    @Test
    void edgeOnlyTaskRemainsPendingFromEnqueueThroughCompletion() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        final long key = CoordinateUtils.getChunkKey(4, 5);
        queue.queueEdgeCheck(4, 5, 0, true);
        final Future<Void> pending = queue.getPendingWorkFuture(key);
        assertNotNull(pending);
        assertFalse(pending.isDone());

        final ChunkTasks task = queue.removeFirstTask();

        assertNotNull(task);
        assertTrue(queue.hasPendingWork(4, 5));
        assertSame(pending, queue.getPendingWorkFuture(key));
        assertFalse(pending.isDone());

        queue.completeTask(task);
        assertFalse(queue.hasPendingWork(4, 5));
        assertNull(queue.getPendingWorkFuture(key));
        assertTrue(pending.isDone());
    }

    @Test
    void finalEdgeTaskKeepsNewestGenerationAndRetryAttempt() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);

        assertTrue(queue.queueInitialLightEdgeCheckAllSections(7, -2, true, 8L, 0));
        assertTrue(queue.queueInitialLightEdgeCheckAllSections(7, -2, true, 8L, 1));
        assertFalse(queue.queueInitialLightEdgeCheckAllSections(7, -2, true, 7L, 2));
        assertTrue(queue.queueInitialLightEdgeCheckAllSections(7, -2, true, 9L, 0));

        final ChunkTasks task = queue.removeFirstTask();
        assertNotNull(task);
        assertEquals(9L, task.initialLightEdgeGeneration);
        assertEquals(0, task.edgeCheckAttempts);

        queue.completeTask(task);
    }

    @Test
    void promotesCompactChangedPositionBatchToDenseStorage() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA, true);
        for (int index = 0; index < AdaptiveChangedPositions.DENSE_THRESHOLD; ++index) {
            queue.queueBlockChange(index & 15, 64 + (index >>> 8), (index >>> 4) & 15);
        }

        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        assertNotNull(task);
        assertTrue(task.changedPositions instanceof AdaptiveChangedPositions);
        assertEquals(AdaptiveChangedPositions.DENSE_THRESHOLD, task.changedPositions.size());
        assertEquals(AdaptiveChangedPositions.DENSE_THRESHOLD, countPositions(task));
        queue.completeTask(task);
    }

    @Test
    void keepsVerticallyScatteredExtendedBatchSparse() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA, true);
        for (int index = 0; index < AdaptiveChangedPositions.DENSE_THRESHOLD; ++index) {
            queue.queueBlockChange(index & 15, index << 4, (index >>> 4) & 15);
        }

        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        assertNotNull(task);
        assertTrue(task.changedPositions instanceof IntOpenHashSet);
        assertEquals(AdaptiveChangedPositions.DENSE_THRESHOLD, task.changedPositions.size());
        queue.completeTask(task);
    }

    private static int countPositions(final ChunkTasks task) {
        int count = 0;
        final it.unimi.dsi.fastutil.ints.IntIterator iterator = task.changedPositions.iterator();
        while (iterator.hasNext()) {
            iterator.nextInt();
            ++count;
        }
        return count;
    }

    @Test
    void skyQueueRetainsHashStorageForDenseBatches() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        for (int index = 0; index < 8192; ++index) {
            queue.queueBlockChange(index & 15, 64 + (index >>> 8), (index >>> 4) & 15);
        }
        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        assertNotNull(task);
        assertTrue(task.changedPositions instanceof IntOpenHashSet);
        assertEquals(8192, task.changedPositions.size());
        queue.completeTask(task);
    }

    @Test
    void heldEditsReachTheWorkerOnlyWhenReleased() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        queue.holdEditsUntilReleased();

        queue.queueBlockChange(1, 64, 1);
        queue.queueBlockChange(2, 64, 2);
        queue.queueBlockChange(17, 64, 1);

        assertEquals(0, queue.clearWorkSignal());
        assertTrue(queue.onlyHeldEdits());
        assertNull(queue.removeFirstBlockChangeTask());
        assertEquals(2, queue.size());

        queue.releaseEdits();

        assertEquals(1, queue.clearWorkSignal());
        assertFalse(queue.onlyHeldEdits());
        final ChunkTasks first = queue.removeFirstBlockChangeTask();
        assertNotNull(first);
        assertEquals(2, countPositions(first));
        // A released task stays claimable while the next tick adds to it; a new task waits again.
        queue.queueBlockChange(18, 64, 1);
        queue.queueBlockChange(1, 65, 1);
        final ChunkTasks second = queue.removeFirstBlockChangeTask();
        assertNotNull(second);
        assertEquals(2, countPositions(second));
        assertNull(queue.removeFirstBlockChangeTask());
        assertTrue(queue.onlyHeldEdits());

        queue.completeTask(first);
        queue.completeTask(second);
        queue.releaseEdits();
        final ChunkTasks third = queue.removeFirstBlockChangeTask();
        assertNotNull(third);
        assertEquals(1, countPositions(third));
        queue.completeTask(third);
        assertFalse(queue.hasWork());
    }

    @Test
    void otherWorkWakesALaneThatWaitsBesideHeldEdits() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        queue.holdEditsUntilReleased();
        queue.queueBlockChange(1, 64, 1);
        assertEquals(0, queue.clearWorkSignal());

        // Other work for the same chunk travels with the held edit, in block order.
        queue.queueEdgeCheck(0, 0, 0, true);
        assertEquals(1, queue.clearWorkSignal());
        assertTrue(queue.onlyHeldEdits());
        assertNull(queue.removeFirstMaintenanceTask());
        queue.releaseEdits();
        assertEquals(1, queue.clearWorkSignal());
        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        assertNotNull(task);
        assertEquals(1, countPositions(task));
        queue.completeTask(task);

        queue.queueChunkLight(3, 3, new net.minecraft.world.chunk.Chunk(null, 3, 3), 1L);
        assertEquals(1, queue.clearWorkSignal());
        assertFalse(queue.onlyHeldEdits());
    }

    @Test
    void releasingWithNothingHeldDoesNotWakeTheLane() {
        final LightQueue queue = new LightQueue(WorldHeightContext.VANILLA);
        queue.holdEditsUntilReleased();
        queue.queueEdgeCheck(0, 0, 0, true);
        assertEquals(1, queue.clearWorkSignal());

        queue.releaseEdits();
        assertEquals(0, queue.clearWorkSignal());

        final LightQueue immediate = new LightQueue(WorldHeightContext.VANILLA);
        immediate.queueBlockChange(1, 64, 1);
        assertEquals(1, immediate.clearWorkSignal());
        assertFalse(immediate.onlyHeldEdits());
        immediate.releaseEdits();
        assertEquals(0, immediate.clearWorkSignal());
        assertNotNull(immediate.removeFirstBlockChangeTask());
    }

}
