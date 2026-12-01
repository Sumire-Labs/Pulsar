/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.concurrent.Future;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.SnapshotChunkMap;

import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Coordinates the two phases of initial chunk lighting.
 *
 * <p>Sky and block propagation may finish on different workers. A chunk is
 * made usable after every active lane finishes propagation, and is published
 * as light-ready only after every lane also finishes edge reconciliation for
 * the same generation. This class owns the generation lock and keeps those
 * transitions out of {@link WorldLightManager}'s queue orchestration code.
 */
final class InitialLightCoordinator {

    static final int MAX_RELIGHT_ATTEMPTS = 2;
    private static final long[] EMPTY_KEYS = new long[0];

    private final SnapshotChunkMap loadedChunks;
    private final LightQueue skyQueue;
    private final LightQueue blockQueue;

    private final Object lock = new Object();
    private final Long2ObjectOpenHashMap<ChunkLightCompletion> completions = new Long2ObjectOpenHashMap<>();
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet failedChunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(
        0);
    private volatile int failedCount;
    // Published after giving up; their light must not be saved as valid. Guarded by lock.
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet bestEffortChunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(
        0);
    private volatile int bestEffortCount;
    private long nextGeneration;

    InitialLightCoordinator(final SnapshotChunkMap loadedChunks,
        final LightQueue skyQueue,
        final LightQueue blockQueue) {
        this.loadedChunks = loadedChunks;
        this.skyQueue = skyQueue;
        this.blockQueue = blockQueue;
        if (skyQueue != null)
            skyQueue.setFailureHandler(this::fail);
        if (blockQueue != null)
            blockQueue.setFailureHandler(this::fail);
    }

    ChunkLightCompletion queue(final int chunkX, final int chunkZ, final Chunk chunk) {
        return this.queue(chunkX, chunkZ, chunk, 0, false);
    }

    ChunkLightCompletion queueDeferred(final Chunk chunk) {
        return this.queue(chunk.x, chunk.z, chunk, 0, false, false);
    }

    boolean isCurrent(final long key, final long generation) {
        synchronized (this.lock) {
            final ChunkLightCompletion completion = this.completions.get(key);
            return completion != null && completion.generation == generation;
        }
    }

    /** Preserve edits drained by one lane while the other lane is still initializing the chunk. */
    boolean prepareTask(final ChunkTasks task, final boolean sky) {
        final long generation = task.initialLightChunk != null
            ? task.initialLightGeneration
            : task.initialLightEdgeGeneration;
        if (generation == 0L) {
            if (task.changedPositions == null && task.changedSectionSet == null)
                return true;
            final Chunk chunk = this.loadedChunks.get(task.chunkCoordinate);
            if (chunk == null || ((PulsarChunk) chunk).pulsar$isLightReady())
                return true;
        }
        synchronized (this.lock) {
            final ChunkLightCompletion completion = this.completions.get(task.chunkCoordinate);
            if (generation > 0L && (completion == null || completion.generation != generation))
                return false;
            if (completion == null || task.initialLightChunk != null)
                return true;

            final boolean edgePass = task.initialLightEdgeGeneration > 0L;
            if (!edgePass && completion.state.hasCompletedEdges(
                sky ? InitialLightCompletionState.SKY : InitialLightCompletionState.BLOCK)) {
                task.editDuringPublication = completion;
                return true;
            }
            final ChunkTasks earlier = sky ? completion.deferredSkyChanges : completion.deferredBlockChanges;
            if (earlier != null)
                task.prependChanges(earlier);
            // Only this generation's edge pass consumes the accumulated changes.
            // A failed replay then fails or retries this generation before publication.
            if (sky)
                completion.deferredSkyChanges = edgePass ? null : task;
            else
                completion.deferredBlockChanges = edgePass ? null : task;
            return edgePass;
        }
    }

    /**
     * Starts a replacement generation after overflow and chains the old
     * completion to the replacement so existing waiters observe its result.
     */
    ChunkLightCompletion queueRecovery(final int chunkX, final int chunkZ, final Chunk chunk,
        final int edgeRecoveryAttempts) {
        return this.queue(chunkX, chunkZ, chunk, edgeRecoveryAttempts, true);
    }

    private ChunkLightCompletion queue(final int chunkX, final int chunkZ, final Chunk chunk,
        final int edgeRecoveryAttempts,
        final boolean handoffSupersededCompletion) {
        return this.queue(chunkX, chunkZ, chunk, edgeRecoveryAttempts,
            handoffSupersededCompletion, true);
    }

    private ChunkLightCompletion queue(final int chunkX, final int chunkZ, final Chunk chunk,
        final int edgeRecoveryAttempts,
        final boolean handoffSupersededCompletion, final boolean enqueue) {
        if (edgeRecoveryAttempts < 0 || edgeRecoveryAttempts > MAX_RELIGHT_ATTEMPTS) {
            throw new IllegalArgumentException("Invalid edge-recovery attempt: " + edgeRecoveryAttempts);
        }

        final long key = CoordinateUtils.getChunkKey(chunkX, chunkZ);
        final ChunkLightCompletion completion;
        final ChunkLightCompletion superseded;

        synchronized (this.lock) {
            if (this.nextGeneration == Long.MAX_VALUE) {
                throw new IllegalStateException("Initial-light generation counter exhausted");
            }
            final long generation = ++this.nextGeneration;
            final int requiredLanes = (this.skyQueue != null ? InitialLightCompletionState.SKY : 0)
                | (this.blockQueue != null ? InitialLightCompletionState.BLOCK : 0);
            completion = new ChunkLightCompletion(generation, requiredLanes, chunk, edgeRecoveryAttempts);
            superseded = this.completions.put(key, completion);
            this.failedChunks.remove(key);
            this.failedCount = this.failedChunks.size();
            this.bestEffortChunks.remove(key);
            this.bestEffortCount = this.bestEffortChunks.size();

            // Queue both lanes while holding the generation lock so a newer
            // request cannot be followed by an older task insertion.
            final PulsarChunk pulsarChunk = (PulsarChunk) chunk;
            pulsarChunk.pulsar$setLightReady(false);
            pulsarChunk.pulsar$setLightUsable(false);
            if (!enqueue) {
                // The full batch covers queued edits; later edits need a fresh task,
                // rather than being absorbed into a superseded initial generation.
                if (this.skyQueue != null)
                    this.skyQueue.removeChunk(chunkX, chunkZ);
                if (this.blockQueue != null)
                    this.blockQueue.removeChunk(chunkX, chunkZ);
            }
            if (enqueue && this.skyQueue != null) {
                this.skyQueue.queueChunkLight(chunkX, chunkZ, chunk, generation);
            }
            if (enqueue && this.blockQueue != null) {
                this.blockQueue.queueChunkLight(chunkX, chunkZ, chunk, generation);
            }
        }

        if (superseded != null) {
            if (handoffSupersededCompletion) {
                completion.future.addListener(
                    () -> {
                        try {
                            com.google.common.util.concurrent.Futures.getDone(completion.future);
                            superseded.finish(completion.published);
                        } catch (java.util.concurrent.ExecutionException failure) {
                            superseded.fail(failure.getCause());
                        } catch (java.util.concurrent.CancellationException cancelled) {
                            superseded.finish(false);
                        }
                    }, Runnable::run);
            } else {
                superseded.finish(false);
            }
        }
        return completion;
    }

    void removeChunk(final int chunkX, final int chunkZ) {
        final long key = CoordinateUtils.getChunkKey(chunkX, chunkZ);
        final ChunkLightCompletion removed;
        synchronized (this.lock) {
            removed = this.completions.remove(key);
            this.failedChunks.remove(key);
            this.failedCount = this.failedChunks.size();
            this.bestEffortChunks.remove(key);
            this.bestEffortCount = this.bestEffortChunks.size();
            if (this.skyQueue != null) {
                this.skyQueue.removeChunk(chunkX, chunkZ);
            }
            if (this.blockQueue != null) {
                this.blockQueue.removeChunk(chunkX, chunkZ);
            }
        }
        if (removed != null) {
            removed.finish(false);
        }
    }

    /** Reject only this generation. A late failure must not invalidate newer lighting. */
    void fail(final ChunkTasks task, final Throwable failure) {
        task.failure = failure;
        final long generation = task.initialLightChunk != null
            ? task.initialLightGeneration
            : task.initialLightEdgeGeneration;
        final ChunkLightCompletion failed;
        synchronized (this.lock) {
            final ChunkLightCompletion current = this.completions.get(task.chunkCoordinate);
            final ChunkLightCompletion editOwner = task.editDuringPublication;
            final Chunk chunk = this.loadedChunks.get(task.chunkCoordinate);
            if (generation > 0L && (current == null || current.generation != generation)
                || generation == 0L && current != null && editOwner != current)
                return;
            if (editOwner != null && (chunk != editOwner.chunk || current == null && !this.isInFlight(task)))
                return;
            // If the partner has just published, this lane still owns its queue slot.
            // A replacement generation cannot finish on this chunk until that slot is released.
            failed = current == null ? editOwner : current;
            if (current != null)
                this.completions.remove(task.chunkCoordinate);
            if (chunk != null && (failed == null || failed.chunk == chunk)) {
                this.failedChunks.add(task.chunkCoordinate);
                this.failedCount = this.failedChunks.size();
                PulsarChunk pc = (PulsarChunk) chunk;
                pc.pulsar$setLightReady(false);
                pc.pulsar$setLightUsable(false);
                pc.pulsar$setSavedLightValid(false);
            }
        }
        if (failed != null)
            failed.fail(failure);
    }

    private boolean isInFlight(final ChunkTasks task) {
        return this.skyQueue != null && this.skyQueue.isInFlight(task)
            || this.blockQueue != null && this.blockQueue.isInFlight(task);
    }

    /**
     * Restarts coordinated lighting after final edge reconciliation overflows.
     * A fresh generation is required because an edge-only retry cannot recover
     * updates dropped after propagation moved away from the seam.
     */
    boolean restartAfterEdgeOverflow(final ChunkTasks task, final int chunkX, final int chunkZ,
        final String engineName) {
        if (task.initialLightEdgeGeneration <= 0L) {
            return false;
        }
        if (task.edgeCheckAttempts >= MAX_RELIGHT_ATTEMPTS) {
            Pulsar.LOGGER.error(
                "{} engine: chunk ({}, {}) overflowed final edge reconciliation {} times - giving up.",
                engineName, chunkX, chunkZ, task.edgeCheckAttempts + 1);
            this.fail(task, new IllegalStateException("Final light edge reconciliation exhausted its retries"));
            return false;
        }

        synchronized (this.lock) {
            final ChunkLightCompletion completion = this.completions.get(task.chunkCoordinate);
            if (completion == null || completion.generation != task.initialLightEdgeGeneration) {
                // A newer generation already superseded this edge pass.
                return true;
            }
            if (this.loadedChunks.get(task.chunkCoordinate) == completion.chunk) {
                this.queueRecovery(
                    chunkX, chunkZ, completion.chunk, task.edgeCheckAttempts + 1);
                return true;
            }
        }
        this.fail(task, new java.util.concurrent.CancellationException("Chunk unloaded during edge retry"));
        return false;
    }

    /**
     * Records one lane's initial propagation. Once every required lane is
     * complete, the chunk becomes usable and generation-tagged edge passes are
     * queued. Public light-ready state remains false during this phase.
     */
    void completeInitial(final ChunkTasks task, final int lane) {
        if (task.initialLightGeneration <= 0L) {
            return;
        }

        final long chunkCoordinate = task.chunkCoordinate;
        ChunkLightCompletion failedCompletion = null;
        Throwable transitionFailure = null;

        synchronized (this.lock) {
            final ChunkLightCompletion completion = this.completions.get(chunkCoordinate);
            if (completion == null) {
                return;
            }
            final InitialLightCompletionState.Result result = completion.state
                .completeInitial(task.initialLightGeneration, lane);
            if (result != InitialLightCompletionState.Result.INITIAL_COMPLETE) {
                return;
            }

            final PulsarChunk pulsarChunk = (PulsarChunk) completion.chunk;
            if (this.loadedChunks.get(chunkCoordinate) != completion.chunk) {
                this.completions.remove(chunkCoordinate);
                pulsarChunk.pulsar$setLightReady(false);
                pulsarChunk.pulsar$setLightUsable(false);
                failedCompletion = completion;
            } else {
                try {
                    pulsarChunk.pulsar$setLightUsable(true);
                    final int chunkX = CoordinateUtils.getChunkX(chunkCoordinate);
                    final int chunkZ = CoordinateUtils.getChunkZ(chunkCoordinate);
                    final boolean skyQueued = this.skyQueue == null
                        || this.skyQueue.queueInitialLightEdgeCheckAllSections(
                            chunkX, chunkZ, true, completion.generation, completion.edgeRecoveryAttempts);
                    final boolean blockQueued = this.blockQueue == null
                        || this.blockQueue.queueInitialLightEdgeCheckAllSections(
                            chunkX, chunkZ, false, completion.generation, completion.edgeRecoveryAttempts);
                    if (!skyQueued || !blockQueued) {
                        throw new IllegalStateException("A newer light task occupied the edge queue");
                    }
                } catch (final Throwable t) {
                    this.completions.remove(chunkCoordinate);
                    this.failedChunks.add(chunkCoordinate);
                    this.failedCount = this.failedChunks.size();
                    try {
                        pulsarChunk.pulsar$setLightReady(false);
                        pulsarChunk.pulsar$setLightUsable(false);
                    } catch (final Throwable suppressed) {
                        t.addSuppressed(suppressed);
                    }
                    failedCompletion = completion;
                    transitionFailure = t;
                }
            }
        }

        if (failedCompletion != null) {
            if (transitionFailure == null)
                failedCompletion.finish(false);
            else {
                task.failure = transitionFailure;
                failedCompletion.fail(transitionFailure);
            }
        }
        if (transitionFailure != null) {
            Pulsar.LOGGER.error("Failed to start edge reconciliation for chunk ({}, {})",
                CoordinateUtils.getChunkX(chunkCoordinate), CoordinateUtils.getChunkZ(chunkCoordinate),
                transitionFailure);
        }
    }

    /**
     * Records one generation-tagged edge pass. The final required lane copies
     * reconciled light into vanilla storage and publishes the chunk.
     */
    void completeEdges(final ChunkTasks task, final int lane) {
        if (task.initialLightEdgeGeneration <= 0L) {
            return;
        }

        final long chunkCoordinate = task.chunkCoordinate;
        final ChunkLightCompletion completion;

        synchronized (this.lock) {
            completion = this.completions.get(chunkCoordinate);
            if (completion == null) {
                return;
            }
            final InitialLightCompletionState.Result result = completion.state
                .completeEdges(task.initialLightEdgeGeneration, lane);
            if (result != InitialLightCompletionState.Result.COMPLETE) {
                return;
            }
        }

        boolean published = false;
        Throwable publishFailure = null;
        // Serialize publication only against another generation of this chunk.
        // Generation checks around the copy prevent stale publication.
        synchronized (completion.chunk) {
            boolean currentGeneration;
            synchronized (this.lock) {
                currentGeneration = this.completions.get(chunkCoordinate) == completion
                    && this.loadedChunks.get(chunkCoordinate) == completion.chunk;
            }

            try {
                if (currentGeneration) {
                    ((PulsarChunk) completion.chunk).pulsar$syncLightToVanilla();
                }
            } catch (final Throwable t) {
                publishFailure = t;
            }

            synchronized (this.lock) {
                if (this.completions.get(chunkCoordinate) == completion) {
                    this.completions.remove(chunkCoordinate);
                    currentGeneration = this.loadedChunks.get(chunkCoordinate) == completion.chunk;
                    try {
                        if (currentGeneration && publishFailure == null) {
                            ((PulsarChunk) completion.chunk).pulsar$setLightReady(true);
                            published = true;
                        } else if (currentGeneration) {
                            this.failedChunks.add(chunkCoordinate);
                            this.failedCount = this.failedChunks.size();
                            ((PulsarChunk) completion.chunk).pulsar$setLightReady(false);
                            ((PulsarChunk) completion.chunk).pulsar$setLightUsable(false);
                        }
                    } catch (final Throwable t) {
                        this.failedChunks.add(chunkCoordinate);
                        this.failedCount = this.failedChunks.size();
                        if (publishFailure == null) {
                            publishFailure = t;
                        } else {
                            publishFailure.addSuppressed(t);
                        }
                        try {
                            ((PulsarChunk) completion.chunk).pulsar$setLightReady(false);
                            ((PulsarChunk) completion.chunk).pulsar$setLightUsable(false);
                        } catch (final Throwable suppressed) {
                            publishFailure.addSuppressed(suppressed);
                        }
                        published = false;
                    }
                }
            }
        }

        if (publishFailure == null)
            completion.finish(published);
        else {
            task.failure = publishFailure;
            completion.fail(publishFailure);
        }
        if (publishFailure != null) {
            Pulsar.LOGGER.error("Failed to publish edge-reconciled light for chunk ({}, {})",
                CoordinateUtils.getChunkX(chunkCoordinate), CoordinateUtils.getChunkZ(chunkCoordinate),
                publishFailure);
        }
    }

    long[] failedKeys() {
        if (this.failedCount == 0)
            return EMPTY_KEYS;
        synchronized (this.lock) {
            return this.failedChunks.toLongArray();
        }
    }

    /**
     * Last resort after automatic relights keep failing, as upstream SuperNova does:
     * publish the best light available so players are not left without the chunk
     * and its neighbours. The light is not saved (see {@link #isBestEffort}), so it is recalculated after a reload.
     */
    boolean publishFailedAnyway(final long key, final Chunk chunk) {
        synchronized (chunk) {
            synchronized (this.lock) {
                if (!this.isAbandoned(key, chunk))
                    return false;
            }
            try {
                ((PulsarChunk) chunk).pulsar$syncLightToVanilla();
            } catch (final Throwable t) {
                Pulsar.LOGGER.error("Failed to copy best-effort light for chunk ({}, {})", chunk.x, chunk.z, t);
            }
            synchronized (this.lock) {
                // A relight queued meanwhile owns the chunk again.
                if (!this.isAbandoned(key, chunk))
                    return false;
                this.failedChunks.remove(key);
                this.failedCount = this.failedChunks.size();
                final PulsarChunk pulsarChunk = (PulsarChunk) chunk;
                this.bestEffortChunks.add(key);
                this.bestEffortCount = this.bestEffortChunks.size();
                pulsarChunk.pulsar$setSavedLightValid(false);
                pulsarChunk.pulsar$setLightUsable(true);
                pulsarChunk.pulsar$setLightReady(true);
                return true;
            }
        }
    }

    /** Light published by {@link #publishFailedAnyway}; saving it would make the guess permanent. */
    boolean isBestEffort(final long key) {
        if (this.bestEffortCount == 0)
            return false;
        synchronized (this.lock) {
            return this.bestEffortChunks.contains(key);
        }
    }

    private boolean isAbandoned(final long key, final Chunk chunk) {
        return this.failedChunks.contains(key) && !this.completions.containsKey(key)
            && this.loadedChunks.get(key) == chunk;
    }

    boolean hasFailed(final long key) {
        if (this.failedCount == 0)
            return false;
        synchronized (this.lock) {
            return this.failedChunks.contains(key);
        }
    }

    Future<Void> getPendingFuture(final long chunkCoordinate) {
        synchronized (this.lock) {
            final ChunkLightCompletion completion = this.completions.get(chunkCoordinate);
            return completion == null ? null : completion.future;
        }
    }

}
