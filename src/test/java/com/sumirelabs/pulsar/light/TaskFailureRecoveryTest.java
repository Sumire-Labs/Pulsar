/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.light.engine.*;
import com.sumirelabs.pulsar.util.*;

import net.minecraft.init.Bootstrap;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import static org.junit.jupiter.api.Assertions.*;

/** Fault injection into the real scalar task and completion paths. */
class TaskFailureRecoveryTest {

    @org.junit.jupiter.api.BeforeAll
    static void initializeLoader() throws Exception {
        Bootstrap.register();
        var mods = net.minecraftforge.fml.common.Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(net.minecraftforge.fml.common.Loader.instance()) == null)
            mods.set(net.minecraftforge.fml.common.Loader.instance(), new java.util.HashMap<>());
    }

    static class BrokenWorld extends WorldServer implements ExtendedWorld {

        boolean fail;
        int calls;
        BrokenWorld() {
            super(null, null, null, 0, null);
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            calls++;
            if (fail)
                throw new IllegalStateException("INJECTED_LIGHT_FAILURE");
            return null;
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return false;
        }
        public void pulsar$flushLightUpdates() {}

    }
    static class AuditChunk extends Chunk implements PulsarChunk {

        boolean ready, usable, saved;
        int publications;
        AuditChunk() {
            super(null, 0, 0);
        }
        public boolean pulsar$isLightReady() {
            return ready;
        }
        public void pulsar$setLightReady(boolean v) {
            ready = v;
        }
        public boolean pulsar$isLightUsable() {
            return usable;
        }
        public void pulsar$setLightUsable(boolean v) {
            usable = v;
        }
        public void pulsar$markLightDirty() {}
        public void pulsar$clearLightDirty() {}
        private net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections;
        @Override
        public net.minecraft.world.chunk.storage.ExtendedBlockStorage[] getBlockStorageArray() {
            if (sections == null)
                sections = new net.minecraft.world.chunk.storage.ExtendedBlockStorage[16];
            return sections;
        }
        public void pulsar$syncLightToVanilla() {
            publications++;
        }
        public void pulsar$setSavedLightValid(boolean v) {
            saved = v;
        }
        public boolean pulsar$hasSavedLightValid() {
            return false;
        }
        public int pulsar$getSectionsRead() {
            return 0;
        }
        public SWMRNibbleArray[] pulsar$getBlockNibbles() {
            return null;
        }
        public void pulsar$setBlockNibbles(SWMRNibbleArray[] v) {}
        public SWMRNibbleArray[] pulsar$getSkyNibbles() {
            return null;
        }
        public void pulsar$setSkyNibbles(SWMRNibbleArray[] v) {}
        public boolean[] pulsar$getBlockEmptinessMap() {
            return null;
        }
        public void pulsar$setBlockEmptinessMap(boolean[] v) {}
        public boolean[] pulsar$getSkyEmptinessMap() {
            return null;
        }
        public void pulsar$setSkyEmptinessMap(boolean[] v) {}

    }
    @Test
    void deferredEditsMergeInOrderAndAReplacementGenerationDropsOldEdits() throws Exception {
        var chunk = allocate(AuditChunk.class);
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var sky = new LightQueue(WorldHeightContext.VANILLA);
        var block = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, sky, block);
        for (boolean replace : new boolean[]{true, false}) {
            coordinator.queue(0, 0, chunk);
            var initial = block.removeFirstTask();
            coordinator.completeInitial(initial, InitialLightCompletionState.BLOCK);
            block.completeTask(initial);
            for (int position : new int[]{1, 2}) {
                block.queueBlockChange(position, 64, 0);
                block.queueSectionChange(0, 4, 0, position == 1);
                var edits = block.removeFirstTask();
                assertFalse(coordinator.prepareTask(edits, false));
                block.completeTask(edits);
            }
            if (replace) {
                coordinator.queueRecovery(0, 0, chunk, 1);
                initial = block.removeFirstTask();
                coordinator.completeInitial(initial, InitialLightCompletionState.BLOCK);
                block.completeTask(initial);
            }
            initial = sky.removeFirstTask();
            coordinator.completeInitial(initial, InitialLightCompletionState.SKY);
            sky.completeTask(initial);
            var edge = block.removeFirstTask();
            assertTrue(coordinator.prepareTask(edge, false));
            if (replace) {
                assertNull(edge.changedPositions);
                assertNull(edge.changedSectionSet);
            } else {
                assertEquals(2, edge.changedPositions.size());
                assertTrue(edge.changedPositions.contains((64 << 8) | 1));
                assertTrue(edge.changedPositions.contains((64 << 8) | 2));
                assertEquals(Boolean.FALSE, edge.changedSectionSet[4]);
            }
            coordinator.completeEdges(edge, InitialLightCompletionState.BLOCK);
            block.completeTask(edge);
            edge = sky.removeFirstTask();
            assertTrue(coordinator.prepareTask(edge, true));
            assertNull(edge.changedPositions);
            coordinator.completeEdges(edge, InitialLightCompletionState.SKY);
            sky.completeTask(edge);
            assertTrue(chunk.ready);
        }
    }

    @Test
    void editFailureAfterThisLanesEdgeInvalidatesItsOwnChunkBeforeOrAfterPublication() throws Exception {
        for (boolean partnerAlreadyFinished : new boolean[]{false, true}) {
            var phase = editAfterBlockEdge();
            if (partnerAlreadyFinished)
                phase.finishSky();
            phase.coordinator.fail(phase.edit, new IllegalStateException("INJECTED_EDIT_FAILURE"));
            phase.block.completeTask(phase.edit);
            if (!partnerAlreadyFinished)
                phase.finishSky();
            assertTrue(phase.coordinator.hasFailed(0));
            assertFalse(phase.chunk.ready);
            assertFalse(phase.chunk.usable);
            assertFalse(phase.chunk.saved);
            if (!partnerAlreadyFinished)
                assertThrows(java.util.concurrent.ExecutionException.class, phase.generation.future::get);
        }
    }

    @Test
    void lateEditFailureCannotInvalidateAReplacementChunkOrGeneration() throws Exception {
        for (boolean replaceChunk : new boolean[]{false, true}) {
            var phase = editAfterBlockEdge();
            phase.finishSky();
            if (replaceChunk) {
                phase.coordinator.removeChunk(0, 0);
                var replacement = allocate(AuditChunk.class);
                replacement.ready = replacement.usable = replacement.saved = true;
                phase.loaded.put(0, replacement);
                phase.coordinator.fail(phase.edit, new IllegalStateException("Detached edit"));
                assertTrue(replacement.ready);
            } else {
                var replacement = phase.coordinator.queue(0, 0, phase.chunk);
                phase.coordinator.fail(phase.edit, new IllegalStateException("Superseded edit"));
                assertTrue(phase.coordinator.isCurrent(0, replacement.generation));
                assertFalse(replacement.future.isDone());
            }
            phase.block.completeTask(phase.edit);
            assertFalse(phase.coordinator.hasFailed(0));
        }
    }

    private record PublishingEdit(AuditChunk chunk, SnapshotChunkMap loaded, LightQueue block, LightQueue sky,
        InitialLightCoordinator coordinator, ChunkLightCompletion generation, ChunkTasks edit) {

        void finishSky() {
            var edge = sky.removeFirstTask();
            coordinator.completeEdges(edge, InitialLightCompletionState.SKY);
            sky.completeTask(edge);
        }

    }

    private static PublishingEdit editAfterBlockEdge() throws Exception {
        var chunk = allocate(AuditChunk.class);
        chunk.saved = true;
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var block = new LightQueue(WorldHeightContext.VANILLA);
        var sky = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, sky, block);
        var generation = coordinator.queue(0, 0, chunk);
        var blockInitial = block.removeFirstTask();
        coordinator.completeInitial(blockInitial, InitialLightCompletionState.BLOCK);
        block.completeTask(blockInitial);
        var skyInitial = sky.removeFirstTask();
        coordinator.completeInitial(skyInitial, InitialLightCompletionState.SKY);
        sky.completeTask(skyInitial);
        var blockEdge = block.removeFirstTask();
        coordinator.completeEdges(blockEdge, InitialLightCompletionState.BLOCK);
        block.completeTask(blockEdge);
        block.queueBlockChange(8, 65, 8);
        var edit = block.removeFirstTask();
        assertTrue(coordinator.prepareTask(edit, false));
        return new PublishingEdit(chunk, loaded, block, sky, coordinator, generation, edit);
    }

    @Test
    void failedEdgeTasksAreNeverPublished() throws Exception {
        for (boolean sky : new boolean[]{false, true})
            run(sky, false);
    }
    @Test
    void exhaustedEdgeRetriesAreNeverPublished() throws Exception {
        for (boolean sky : new boolean[]{false, true})
            run(sky, true);
    }
    @Test
    void staleFailureCannotInvalidateANewerGenerationAndRecoveryCanPublish() throws Exception {
        Bootstrap.register();
        var chunk = allocate(AuditChunk.class);
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var queue = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, null, queue);
        var first = coordinator.queue(0, 0, chunk);
        var stale = queue.removeFirstTask();
        var replacement = coordinator.queue(0, 0, chunk);
        coordinator.fail(stale, new IllegalStateException("Old failure"));
        queue.completeTask(stale);
        assertTrue(coordinator.isCurrent(0, replacement.generation));
        assertFalse(replacement.future.isDone());
        var retry = queue.removeFirstTask();
        coordinator.completeInitial(retry, 2);
        queue.completeTask(retry);
        var edge = queue.removeFirstTask();
        coordinator.completeEdges(edge, 2);
        queue.completeTask(edge);
        assertTrue(chunk.ready);
        assertTrue(replacement.published);
        assertFalse(first.published);
        var failing = coordinator.queue(0, 0, chunk);
        var task = queue.removeFirstTask();
        chunk.saved = true;
        var failure = new IllegalStateException("Current failure");
        var currentTask = task;
        assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.runClaimedTask(currentTask,
            ignored -> {
                throw failure;
            })));
        assertFalse(chunk.ready);
        assertFalse(chunk.usable);
        assertFalse(chunk.saved);
        assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
            () -> failing.future.get(2, java.util.concurrent.TimeUnit.SECONDS)).getCause());
        assertSame(failure, assertThrows(java.util.concurrent.ExecutionException.class,
            currentTask.onComplete::get).getCause());
        var recovered = coordinator.queue(0, 0, chunk);
        task = queue.removeFirstTask();
        coordinator.completeInitial(task, 2);
        queue.completeTask(task);
        edge = queue.removeFirstTask();
        coordinator.completeEdges(edge, 2);
        queue.completeTask(edge);
        assertTrue(chunk.ready);
        assertTrue(recovered.published);
    }

    @Test
    void replacementFailureReachesWaitersFromThePreviousRecoveryGeneration() throws Exception {
        Bootstrap.register();
        var chunk = allocate(AuditChunk.class);
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var queue = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, null, queue);
        var original = coordinator.queue(0, 0, chunk);
        var recovered = coordinator.queueRecovery(0, 0, chunk, 1);
        var task = queue.removeFirstTask();
        var cause = new IllegalStateException("Recovery failed");
        coordinator.fail(task, cause);
        queue.completeTask(task);
        assertSame(cause,
            assertThrows(java.util.concurrent.ExecutionException.class,
                () -> original.future.get(2, java.util.concurrent.TimeUnit.SECONDS)).getCause());
        assertSame(cause,
            assertThrows(java.util.concurrent.ExecutionException.class,
                () -> recovered.future.get(2, java.util.concurrent.TimeUnit.SECONDS)).getCause());
        assertFalse(original.published);
        assertFalse(chunk.ready);
    }

    @Test
    void rgbDispatchFailuresTerminateTheirGenerationInsteadOfLeavingWaitersHanging() throws Exception {
        Bootstrap.register();
        LightStats.enabled = false;
        var enabled = com.sumirelabs.pulsar.core.RgbMixinSelection.class.getDeclaredField("enabled");
        enabled.setAccessible(true);
        boolean old = enabled.getBoolean(null);
        enabled.setBoolean(null, true);
        try {
            for (boolean sky : new boolean[]{false, true}) {
                var world = allocate(BrokenWorld.class);
                world.fail = true;
                var chunk = allocate(AuditChunk.class);
                var loaded = new SnapshotChunkMap();
                loaded.put(0, chunk);
                var queue = new LightQueue(WorldHeightContext.VANILLA);
                var coordinator = new InitialLightCoordinator(loaded, sky ? queue : null, sky ? null : queue);
                var completion = coordinator.queue(0, 0, chunk);
                var initial = queue.removeFirstTask();
                coordinator.completeInitial(initial, sky ? 1 : 2);
                queue.completeTask(initial);
                var edge = queue.removeFirstTask();
                var manager = allocate(WorldLightManager.class);
                set(manager, "world", world);
                set(manager, "loadedChunkMap", loaded);
                set(manager, "initialLighting", coordinator);
                set(manager, "skyQueue", sky ? queue : null);
                set(manager, "blockQueue", sky ? null : queue);
                set(manager, "lightingGate", new java.util.concurrent.locks.ReentrantReadWriteLock());
                PulsarEngine engine = sky
                    ? new RgbSkyEngine(world, WorldHeightContext.VANILLA)
                    : new RgbBlockEngine(world, WorldHeightContext.VANILLA);
                var process = WorldLightManager.class.getDeclaredMethod("processWithGate", ChunkTasks.class,
                    PulsarEngine.class, boolean.class);
                process.setAccessible(true);
                assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> process.invoke(manager, edge, engine, sky));
                queue.completeTask(edge);
                assertFalse(chunk.ready);
                assertFalse(completion.published);
                assertNull(coordinator.getPendingFuture(0));
                assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> completion.future.get(2, java.util.concurrent.TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> edge.onComplete.get(2, java.util.concurrent.TimeUnit.SECONDS));
            }
        } finally {
            enabled.setBoolean(null, old);
        }
    }

    @Test
    void initialPropagationExceptionsFailTheGenerationBeforeItBecomesUsable() throws Exception {
        Bootstrap.register();
        LightStats.enabled = false;
        for (boolean sky : new boolean[]{false, true}) {
            var world = allocate(BrokenWorld.class);
            world.fail = true;
            var chunk = allocate(AuditChunk.class);
            var loaded = new SnapshotChunkMap();
            loaded.put(0, chunk);
            var queue = new LightQueue(WorldHeightContext.VANILLA);
            var coordinator = new InitialLightCoordinator(loaded, sky ? queue : null, sky ? null : queue);
            var completion = coordinator.queue(0, 0, chunk);
            var task = queue.removeFirstTask();
            var manager = allocate(WorldLightManager.class);
            set(manager, "loadedChunkMap", loaded);
            set(manager, "initialLighting", coordinator);
            PulsarEngine engine = sky
                ? new ScalarSkyEngine(world, WorldHeightContext.VANILLA)
                : new ScalarBlockEngine(world, WorldHeightContext.VANILLA);
            var process = WorldLightManager.class.getDeclaredMethod(sky ? "processSkyTask" : "processBlockTask",
                ChunkTasks.class, PulsarEngine.class);
            process.setAccessible(true);
            process.invoke(manager, task, engine);
            queue.completeTask(task);
            assertTrue(world.calls > 0);
            assertFalse(chunk.ready);
            assertFalse(chunk.usable);
            assertFalse(completion.published);
            assertEquals("INJECTED_LIGHT_FAILURE",
                assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> completion.future.get(2, java.util.concurrent.TimeUnit.SECONDS)).getCause()
                    .getMessage());
            assertThrows(java.util.concurrent.ExecutionException.class,
                () -> task.onComplete.get(2, java.util.concurrent.TimeUnit.SECONDS));
            assertNull(coordinator.getPendingFuture(0));
        }
    }

    @Test
    void rgbEdgeRetryBudgetCannotResetAcrossReplacementGenerations() throws Exception {
        Bootstrap.register();
        var chunk = allocate(AuditChunk.class);
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var queue = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, null, queue);
        var original = coordinator.queue(0, 0, chunk);
        var initial = queue.removeFirstTask();
        coordinator.completeInitial(initial, 2);
        queue.completeTask(initial);
        var manager = allocate(WorldLightManager.class);
        set(manager, "loadedChunkMap", loaded);
        set(manager, "initialLighting", coordinator);
        var retry = WorldLightManager.class.getDeclaredMethod("requeueAfterOverflow", LightQueue.class,
            ChunkTasks.class, int.class, int.class, String.class);
        retry.setAccessible(true);
        for (int attempt = 0; attempt <= InitialLightCoordinator.MAX_RELIGHT_ATTEMPTS; attempt++) {
            var edge = queue.removeFirstTask();
            assertNotNull(edge);
            assertEquals(attempt, edge.edgeCheckAttempts);
            boolean scheduled = (boolean) retry.invoke(manager, queue, edge, 0, 0, "RGB");
            queue.completeTask(edge);
            assertEquals(attempt < InitialLightCoordinator.MAX_RELIGHT_ATTEMPTS, scheduled);
            assertFalse(chunk.ready);
            assertFalse(original.published);
            if (scheduled) {
                assertFalse(original.future.isDone());
                initial = queue.removeFirstTask();
                assertNotNull(initial);
                coordinator.completeInitial(initial, 2);
                queue.completeTask(initial);
            } else {
                assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> original.future.get(2, java.util.concurrent.TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> edge.onComplete.get(2, java.util.concurrent.TimeUnit.SECONDS));
            }
        }
        assertNull(coordinator.getPendingFuture(0));
        assertFalse(queue.hasWork());
    }

    @Test
    void failureOfAnOrdinaryEditInvalidatesReadyAndSavedLighting() throws Exception {
        Bootstrap.register();
        var chunk = allocate(AuditChunk.class);
        chunk.ready = chunk.usable = chunk.saved = true;
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var queue = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, null, queue);
        queue.queueBlockChange(0, 64, 0);
        var task = queue.removeFirstTask();
        coordinator.fail(task, new IllegalStateException("Edit failed"));
        queue.completeTask(task);
        assertFalse(chunk.ready);
        assertFalse(chunk.usable);
        assertFalse(chunk.saved);
        assertThrows(java.util.concurrent.ExecutionException.class,
            () -> task.onComplete.get(2, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(coordinator.hasFailed(0));
        var manager = allocate(WorldLightManager.class);
        set(manager, "initialLighting", coordinator);
        assertTrue(manager.hasFailedLightWorkNear(1, 1));
        assertFalse(manager.hasFailedLightWorkNear(2, 0));
        coordinator.queue(0, 0, chunk);
        assertFalse(coordinator.hasFailed(0));
        var next = queue.removeFirstTask();
        coordinator.fail(next, new IllegalStateException("Another failure"));
        queue.completeTask(next);
        assertTrue(coordinator.hasFailed(0));
        coordinator.removeChunk(0, 0);
        assertFalse(coordinator.hasFailed(0));
    }

    @Test
    void abandonedFailuresPublishBestEffortLightButNeverOverARelight() throws Exception {
        Bootstrap.register();
        var chunk = allocate(AuditChunk.class);
        chunk.ready = chunk.usable = chunk.saved = true;
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var queue = new LightQueue(WorldHeightContext.VANILLA);
        var coordinator = new InitialLightCoordinator(loaded, null, queue);
        queue.queueBlockChange(0, 64, 0);
        var task = queue.removeFirstTask();
        coordinator.fail(task, new IllegalStateException("Edit failed"));
        queue.completeTask(task);
        assertArrayEquals(new long[]{0}, coordinator.failedKeys());

        coordinator.queue(0, 0, chunk); // A relight owns the chunk again.
        assertFalse(coordinator.publishFailedAnyway(0, chunk));
        var relight = queue.removeFirstTask();
        coordinator.fail(relight, new IllegalStateException("Relight failed"));
        queue.completeTask(relight);
        assertFalse(coordinator.publishFailedAnyway(0, allocate(AuditChunk.class)), "Published a replaced chunk");

        assertTrue(coordinator.publishFailedAnyway(0, chunk));
        assertTrue(chunk.ready);
        assertTrue(chunk.usable);
        assertFalse(chunk.saved, "Best-effort light must be recalculated after a reload");
        assertTrue(coordinator.isBestEffort(0), "Best-effort light must not be saved as valid");
        assertEquals(1, chunk.publications);
        assertFalse(coordinator.hasFailed(0));
        assertEquals(0, coordinator.failedKeys().length);
        assertFalse(coordinator.publishFailedAnyway(0, chunk));
        coordinator.queue(0, 0, chunk);
        assertFalse(coordinator.isBestEffort(0), "A new generation replaces the best-effort light");
    }

    private static void run(boolean sky, boolean overflow) throws Exception {
        Bootstrap.register();
        LightStats.enabled = false;
        var world = allocate(BrokenWorld.class);
        world.fail = !overflow;
        var chunk = allocate(AuditChunk.class);
        var loaded = new SnapshotChunkMap();
        loaded.put(0, chunk);
        var skyQueue = new LightQueue(WorldHeightContext.VANILLA);
        var blockQueue = new LightQueue(WorldHeightContext.VANILLA);
        var queue = sky ? skyQueue : blockQueue;
        var other = sky ? blockQueue : skyQueue;
        var coordinator = new InitialLightCoordinator(loaded, skyQueue, blockQueue);
        var completion = coordinator.queue(0, 0, chunk);
        var initial = queue.removeFirstTask();
        coordinator.completeInitial(initial, sky ? 1 : 2);
        queue.completeTask(initial);
        var otherInitial = other.removeFirstTask();
        coordinator.completeInitial(otherInitial, sky ? 2 : 1);
        other.completeTask(otherInitial);
        var otherEdge = other.removeFirstTask();
        coordinator.completeEdges(otherEdge, sky ? 2 : 1);
        other.completeTask(otherEdge);
        var edge = queue.removeFirstTask();
        assertNotNull(edge);
        edge.edgeCheckAttempts = InitialLightCoordinator.MAX_RELIGHT_ATTEMPTS;
        var manager = allocate(WorldLightManager.class);
        set(manager, "loadedChunkMap", loaded);
        set(manager, "initialLighting", coordinator);
        set(manager, "skyQueue", skyQueue);
        set(manager, "blockQueue", blockQueue);
        PulsarEngine engine = sky ? new ScalarSkyEngine(world, WorldHeightContext.VANILLA) {

            public boolean wasQueueOverflowed() {
                return overflow;
            }

        }
            : new ScalarBlockEngine(world, WorldHeightContext.VANILLA) {

                public boolean wasQueueOverflowed() {
                    return overflow;
                }

            };
        var process = WorldLightManager.class.getDeclaredMethod(sky ? "processSkyTask" : "processBlockTask",
            ChunkTasks.class, PulsarEngine.class);
        process.setAccessible(true);
        process.invoke(manager, edge, engine);
        queue.completeTask(edge);
        assertTrue(world.calls > 0);
        assertFalse(chunk.ready, "Failed lighting became ready");
        assertFalse(chunk.usable);
        assertFalse(completion.published);
        assertTrue(completion.future.isDone());
        assertThrows(java.util.concurrent.ExecutionException.class,
            () -> completion.future.get(2, java.util.concurrent.TimeUnit.SECONDS));
        assertThrows(java.util.concurrent.ExecutionException.class,
            () -> edge.onComplete.get(2, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(queue.hasWork());
        assertFalse(other.hasWork());
        System.out.println("FAILURE_REJECTED sky=" + sky + " overflow=" + overflow + " ready=" + chunk.ready
            + " published=" + completion.published);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
    private static <T> T allocate(Class<T> type) throws Exception {
        var cls = Class.forName("sun.misc.Unsafe");
        var f = cls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return type.cast(cls.getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
    }

}
