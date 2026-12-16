/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayDeque;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongPredicate;

import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;

/**
 * Synchronized insertion-ordered queue of per-chunk light tasks. Main thread
 * enqueues; light worker thread dequeues via {@link WorldLightManager}.
 */
public final class LightQueue {

    private final WorldHeightContext heightContext;
    private final boolean densePositions;
    private final Long2ObjectLinkedOpenHashMap<ChunkTasks> tasksByChunk = new Long2ObjectLinkedOpenHashMap<>();
    // Claims are serialized (one dedicated consumer or the shared dispatcher).
    // A task is moved here while still
    // holding this queue's monitor, closing the observability gap between
    // dequeue and worker completion.
    private final Long2ObjectOpenHashMap<ChunkTasks> inFlightTasks = new Long2ObjectOpenHashMap<>();
    private final Semaphore workAvailable = new Semaphore(0);
    private volatile Runnable parallelWakeup;
    private boolean holdEdits;
    private long editBatch;
    private boolean editsHeld;
    private BiConsumer<ChunkTasks, Throwable> onFailure;

    void setFailureHandler(BiConsumer<ChunkTasks, Throwable> handler) {
        this.onFailure = handler;
    }

    void runClaimedTask(ChunkTasks task, Consumer<ChunkTasks> processor) {
        try {
            processor.accept(task);
        } catch (Throwable failure) {
            if (task.failure == null) {
                task.failure = failure;
                if (onFailure != null)
                    onFailure.accept(task, failure);
            }
            throw failure;
        } finally {
            completeTask(task);
        }
    }

    void setParallelWakeup(final Runnable wakeup) {
        this.parallelWakeup = wakeup;
    }
    // Priority lookup support. The drain loop asks for "first task with block
    // changes" / "first task with initial light" once per task processed, so
    // these must be O(1): keys are enqueued on the transition into each class
    // and validated lazily on pop (an entry may be stale if its task was
    // removed through another path). The counter is exact: incremented on the
    // null->non-null transition, decremented whenever a task holding an
    // initial light leaves the map.
    private final LongArrayFIFOQueue blockChangeKeys = new LongArrayFIFOQueue();
    private final LongArrayFIFOQueue initialLightKeys = new LongArrayFIFOQueue();
    // Identity validation prevents a removed/reloaded chunk's stale entry
    // from consuming its replacement batch. No map scan in the drain loop.
    private final ArrayDeque<ChunkTasks> maintenanceTasks = new ArrayDeque<>();
    private LightStats stats;
    private int initialLightCount;

    public LightQueue(final WorldHeightContext heightContext) {
        this(heightContext, false);
    }

    LightQueue(final WorldHeightContext heightContext, final boolean densePositions) {
        this.heightContext = heightContext;
        this.densePositions = densePositions;
    }

    void setStats(final LightStats stats) {
        this.stats = stats;
    }

    /** Notification only; never take a dispatcher lock under the queue monitor. */
    private void signal() {
        final Runnable wakeup = this.parallelWakeup;
        if (wakeup != null)
            wakeup.run();
        else
            this.workAvailable.release(1);
    }

    /**
     * Keep block changes queued until {@link #releaseEdits()}, so one tick's changes to a chunk
     * reach the worker as one task instead of one task per few changes.
     */
    synchronized void holdEditsUntilReleased() {
        this.holdEdits = true;
    }

    /** Hand every block change queued so far to the worker. Cheap when nothing is held. */
    synchronized void releaseEdits() {
        if (!this.editsHeld)
            return;
        this.editBatch++;
        this.editsHeld = false;
        if (!this.tasksByChunk.isEmpty())
            this.signal();
    }

    private boolean held(final ChunkTasks task) {
        return this.holdEdits && task.editBatch == this.editBatch && task.changedPositions != null
            && !task.changedPositions.isEmpty();
    }

    /** True when a consumer has nothing to claim until {@link #releaseEdits()} or new work. */
    synchronized boolean onlyHeldEdits() {
        if (!this.holdEdits)
            return false;
        for (ChunkTasks task : this.tasksByChunk.values())
            // Edges and section changes queued beside a held edit are claimed with it.
            if (task.initialLightChunk != null || !this.held(task))
                return false;
        return true;
    }

    private ChunkTasks getOrCreate(final long key) {
        return this.getOrCreate(key, false);
    }

    private ChunkTasks getOrCreate(final long key, final boolean edit) {
        ChunkTasks tasks = this.tasksByChunk.get(key);
        if (tasks == null) {
            // Each queue has one consumer. An in-flight task means that
            // consumer is active and will check the queued map again before
            // waiting, so only a fully idle lane needs a wake-up signal.
            // The enqueue caller keeps this monitor until the new task is
            // populated, so waking here cannot expose partial task state.
            final boolean signalWorker = this.tasksByChunk.isEmpty() && this.inFlightTasks.isEmpty();
            tasks = new ChunkTasks(key);
            this.tasksByChunk.put(key, tasks);
            if (!this.holdEdits && (signalWorker || this.parallelWakeup != null))
                this.signal();
            if (this.stats != null && LightStats.enabled) {
                this.stats.chunksQueued.incrementAndGet();
            }
        }
        // A lane that holds edits can be waiting beside a non-empty queue, so every other kind of
        // work announces itself. A held edit is announced by releaseEdits instead.
        if (this.holdEdits && !edit)
            this.signal();
        return tasks;
    }

    private void indexMaintenance(final ChunkTasks tasks) {
        if (!tasks.maintenanceIndexed) {
            tasks.maintenanceIndexed = true;
            this.maintenanceTasks.addLast(tasks);
        }
    }

    public synchronized void queueBlockChange(final int x, final int y, final int z) {
        LightUpdateTracer.record(LightUpdateTracer.Kind.LIGHT_ENQUEUE,
            this.stats == null ? Integer.MIN_VALUE : this.stats.dimension(), x, y, z);
        final long key = CoordinateUtils.getChunkKey(x >> 4, z >> 4);
        final ChunkTasks tasks = this.getOrCreate(key, true);
        if (tasks.changedPositions == null) {
            tasks.changedPositions = new IntOpenHashSet(2);
            tasks.editBatch = this.editBatch;
            this.editsHeld = this.holdEdits;
            this.blockChangeKeys.enqueue(key);
        }
        final int packedPosition = (x & 15) | ((z & 15) << 4) | (y << 8);
        if (!this.densePositions) {
            ((IntOpenHashSet) tasks.changedPositions).add(packedPosition);
            return;
        }
        if (tasks.changedPositions instanceof IntOpenHashSet sparse) {
            sparse.add(packedPosition);
            if (sparse.size() >= tasks.nextPositionPromotionCheck) {
                final AdaptiveChangedPositions.PromotionResult promotion = AdaptiveChangedPositions
                    .considerPromotion(sparse);
                if (promotion.promoted != null) {
                    tasks.changedPositions = promotion.promoted;
                } else {
                    tasks.nextPositionPromotionCheck = promotion.nextCheckSize;
                }
            }
        } else {
            tasks.changedPositions.add(packedPosition);
        }
    }

    public synchronized void queueSectionChange(final int cx, final int sectionY, final int cz, final boolean empty) {
        final int sectionIndex = this.heightContext.getSectionIndex(sectionY);
        if (sectionIndex < 0) {
            return;
        }
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        if (tasks.changedSectionSet == null) {
            tasks.changedSectionSet = new Boolean[this.heightContext.getTotalSections()];
        }
        tasks.changedSectionSet[sectionIndex] = empty;
        this.indexMaintenance(tasks);
    }

    public synchronized void queueChunkLight(final int cx, final int cz, final Chunk chunk,
        final long generation) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        if ((tasks.initialLightChunk != null && tasks.initialLightGeneration > generation)
            || tasks.initialLightEdgeGeneration > generation) {
            return;
        }
        if (tasks.initialLightChunk == null) {
            this.initialLightKeys.enqueue(key);
            this.initialLightCount++;
        }
        tasks.initialLightChunk = chunk;
        tasks.initialLightGeneration = generation;
        tasks.relightAttempts = 0;
        // A new propagation pass supersedes any queued edge-finalisation
        // marker. Its accumulated section set may remain as ordinary edge
        // maintenance and will be checked again after this generation.
        tasks.initialLightEdgeGeneration = 0L;
        tasks.edgeCheckAttempts = 0;
    }

    /**
     * Queue the cheap load-time init (nibble/emptiness-map setup, no BFS) for
     * a chunk restored with valid persisted light.
     */
    public synchronized void queueChunkLoadInit(final int cx, final int cz, final Chunk chunk,
        final Boolean[] emptySections) {
        this.indexMaintenance(this.prepareLoadInit(cx, cz, chunk, emptySections));
    }

    /** A restored server chunk needs storage initialization and seam checks in one batch. */
    synchronized void queueRestoredChunk(final int cx, final int cz, final Chunk chunk,
        final Boolean[] emptySections, final boolean sky) {
        this.addAllEdgeSections(this.prepareLoadInit(cx, cz, chunk, emptySections), sky);
    }

    synchronized void queuePacketBlockLight(final int cx, final int cz, final Chunk chunk,
        final Boolean[] emptySections, final Int2IntOpenHashMap changes) {
        final ChunkTasks tasks = this.prepareLoadInit(cx, cz, chunk, emptySections);
        if (tasks.packetBlockLight == null) {
            tasks.packetBlockLight = changes;
        } else if (changes != null) {
            for (var entry : changes.int2IntEntrySet()) {
                int key = entry.getIntKey();
                int latest = entry.getIntValue();
                int previous = tasks.packetBlockLight.get(key);
                tasks.packetBlockLight.put(key, Math.max(previous & 0xF0, latest & 0xF0) | (latest & 15));
            }
        }
        this.indexMaintenance(tasks);
    }

    private ChunkTasks prepareLoadInit(final int cx, final int cz, final Chunk chunk, final Boolean[] emptySections) {
        final ChunkTasks tasks = this.getOrCreate(CoordinateUtils.getChunkKey(cx, cz));
        if (tasks.loadInitChunk != chunk)
            tasks.packetBlockLight = null;
        tasks.loadInitChunk = chunk;
        tasks.loadInitEmptySections = emptySections;
        return tasks;
    }

    /**
     * Re-queue a chunk for full relighting after a queue overflow. Increments
     * the relight attempt counter.
     *
     * @return {@code false} when a newer full-relight generation already
     * occupies this chunk's queued batch
     */
    public synchronized boolean requeueChunkLight(final int cx, final int cz, final Chunk chunk,
        final long generation,
        final int previousAttempts) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        if ((tasks.initialLightChunk != null && tasks.initialLightGeneration > generation)
            || tasks.initialLightEdgeGeneration > generation) {
            return false;
        }
        if (tasks.initialLightChunk == null) {
            this.initialLightKeys.enqueue(key);
            this.initialLightCount++;
        }
        tasks.initialLightChunk = chunk;
        if (tasks.initialLightGeneration == generation) {
            tasks.relightAttempts = Math.max(tasks.relightAttempts, previousAttempts + 1);
        } else {
            tasks.initialLightGeneration = generation;
            tasks.relightAttempts = previousAttempts + 1;
        }
        tasks.initialLightEdgeGeneration = 0L;
        tasks.edgeCheckAttempts = 0;
        return true;
    }

    public synchronized void queueEdgeCheck(final int cx, final int cz, final int sectionY, final boolean isSky) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        this.indexMaintenance(tasks);
        if (isSky) {
            if (tasks.queuedEdgeChecksSky == null) {
                tasks.queuedEdgeChecksSky = new IntOpenHashSet();
            }
            tasks.queuedEdgeChecksSky.add(sectionY);
        } else {
            if (tasks.queuedEdgeChecksBlock == null) {
                tasks.queuedEdgeChecksBlock = new IntOpenHashSet();
            }
            tasks.queuedEdgeChecksBlock.add(sectionY);
        }
    }

    /**
     * Queue edge checks for all light sections on a chunk.
     */
    public synchronized void queueEdgeCheckAllSections(final int cx, final int cz, final boolean isSky) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        this.addAllEdgeSections(tasks, isSky);
    }

    /**
     * Queue the edge-reconciliation phase that gates publication of an
     * initial-light generation.
     *
     * @return {@code false} if queued work from a newer generation already
     * occupies this chunk
     */
    public synchronized boolean queueInitialLightEdgeCheckAllSections(final int cx, final int cz,
        final boolean isSky,
        final long generation,
        final int attempts) {
        if (generation <= 0L || attempts < 0) {
            throw new IllegalArgumentException("Invalid initial-light edge generation/attempt");
        }
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkTasks tasks = this.getOrCreate(key);
        if ((tasks.initialLightChunk != null && tasks.initialLightGeneration >= generation)
            || tasks.initialLightEdgeGeneration > generation) {
            return false;
        }
        this.addAllEdgeSections(tasks, isSky);
        if (tasks.initialLightEdgeGeneration == generation) {
            tasks.edgeCheckAttempts = Math.max(tasks.edgeCheckAttempts, attempts);
        } else {
            tasks.initialLightEdgeGeneration = generation;
            tasks.edgeCheckAttempts = attempts;
        }
        return true;
    }

    private void addAllEdgeSections(final ChunkTasks tasks, final boolean isSky) {
        this.indexMaintenance(tasks);
        if (isSky) {
            if (tasks.queuedEdgeChecksSky == null) {
                tasks.queuedEdgeChecksSky = new IntOpenHashSet();
            }
            for (int s = this.heightContext.getMinLightSection(); s <= this.heightContext.getMaxLightSection(); ++s) {
                tasks.queuedEdgeChecksSky.add(s);
            }
        } else {
            if (tasks.queuedEdgeChecksBlock == null) {
                tasks.queuedEdgeChecksBlock = new IntOpenHashSet();
            }
            for (int s = this.heightContext.getMinLightSection(); s <= this.heightContext.getMaxLightSection(); ++s) {
                tasks.queuedEdgeChecksBlock.add(s);
            }
        }
    }

    /**
     * Remove and return the first task that has initial lighting work. Used to
     * prioritize initial lights over edge-check-only tasks.
     */
    public synchronized ChunkTasks removeFirstInitialLightTask() {
        return this.removeFirstInitialLightTask(key -> true);
    }

    synchronized ChunkTasks removeFirstInitialLightTask(final LongPredicate allowed) {
        for (int remaining = this.initialLightKeys.size(); remaining > 0; remaining--) {
            final long key = this.initialLightKeys.dequeueLong();
            final ChunkTasks task = this.tasksByChunk.get(key);
            if (task == null || task.initialLightChunk == null) {
                continue; // stale entry: task left the map through another path
            }
            if (this.inFlightTasks.containsKey(key) || !allowed.test(key)) {
                this.initialLightKeys.enqueue(key);
                continue;
            }
            this.tasksByChunk.remove(key);
            this.onTaskDequeued(task);
            return task;
        }
        return null;
    }

    /** Legacy serial dequeue; shared dispatch must also supply a footprint filter. */
    public synchronized ChunkTasks removeFirstTask() {
        // The sorted fastIterator return type differs between Minecraft's
        // fastutil 7.1 and newer compile-time versions. Use the stable JDK view
        // on this legacy, non-hot dequeue path.
        var entries = ((java.util.Map<Long, ChunkTasks>) this.tasksByChunk).entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (this.inFlightTasks.containsKey(entry.getKey().longValue()))
                continue;
            final ChunkTasks task = entry.getValue();
            entries.remove();
            this.onTaskDequeued(task);
            return task;
        }
        return null;
    }

    /** Load init, section-only changes and edges get a turn under sustained generation. */
    synchronized ChunkTasks removeFirstMaintenanceTask() {
        return this.removeFirstMaintenanceTask(key -> true);
    }

    synchronized ChunkTasks removeFirstMaintenanceTask(final LongPredicate allowed) {
        for (int remaining = this.maintenanceTasks.size(); remaining > 0; remaining--) {
            final ChunkTasks task = this.maintenanceTasks.removeFirst();
            if (this.tasksByChunk.get(task.chunkCoordinate) != task
                || task.initialLightChunk != null
                || (task.changedPositions != null && !task.changedPositions.isEmpty())) {
                continue;
            }
            if (this.inFlightTasks.containsKey(task.chunkCoordinate) || !allowed.test(task.chunkCoordinate)) {
                this.maintenanceTasks.addLast(task);
                continue;
            }
            this.tasksByChunk.remove(task.chunkCoordinate);
            this.onTaskDequeued(task);
            return task;
        }
        return null;
    }

    /**
     * Remove and return the first task that has block changes
     * (changedPositions non-empty), skipping initial-lighting-only tasks.
     * Returns null if no such task exists. Used to prioritize player block
     * placement/breaking over chunk loading.
     */
    public synchronized ChunkTasks removeFirstBlockChangeTask() {
        return this.removeFirstBlockChangeTask(key -> true);
    }

    synchronized ChunkTasks removeFirstBlockChangeTask(final LongPredicate allowed) {
        for (int remaining = this.blockChangeKeys.size(); remaining > 0; remaining--) {
            final long key = this.blockChangeKeys.dequeueLong();
            final ChunkTasks task = this.tasksByChunk.get(key);
            if (task == null || task.changedPositions == null || task.changedPositions.isEmpty()) {
                continue; // stale entry: task left the map through another path
            }
            if (this.held(task) || this.inFlightTasks.containsKey(key) || !allowed.test(key)) {
                this.blockChangeKeys.enqueue(key);
                continue;
            }
            this.tasksByChunk.remove(key);
            this.onTaskDequeued(task);
            return task;
        }
        return null;
    }

    /**
     * Check whether any queued task has initial lighting work. Used for
     * priority preemption — lets initial light tasks interrupt long-running
     * edge check phases.
     */
    public synchronized boolean hasInitialLightTask() {
        return this.initialLightCount > 0;
    }

    public void removeChunk(final int cx, final int cz) {
        final ChunkTasks task;
        synchronized (this) {
            task = this.tasksByChunk.remove(CoordinateUtils.getChunkKey(cx, cz));
            if (task != null) {
                this.onTaskRemoved(task);
            }
        }
        if (task != null) {
            task.onComplete.set(null);
        }
    }

    /**
     * Finish a task previously returned by one of the dequeue methods.
     * Always called from a worker {@code finally} block.
     */
    void completeTask(final ChunkTasks task) {
        synchronized (this) {
            if (this.inFlightTasks.get(task.chunkCoordinate) == task) {
                this.inFlightTasks.remove(task.chunkCoordinate);
            }
        }
        if (task.failure == null)
            task.onComplete.set(null);
        else
            task.onComplete.setException(task.failure);
    }

    /**
     * Bookkeeping for every path that removes a task from the map.
     */
    private void onTaskRemoved(final ChunkTasks task) {
        if (task.initialLightChunk != null) {
            this.initialLightCount--;
        }
        if (this.tasksByChunk.isEmpty()) {
            // Other claim paths leave lazy index entries behind. Once the last
            // queued batch leaves, all entries are stale, including references
            // to ChunkTasks that can otherwise retain unloaded chunks while idle.
            this.blockChangeKeys.clear();
            this.initialLightKeys.clear();
            this.maintenanceTasks.clear();
        }
    }

    /**
     * Atomically move a dequeued task into the in-flight set.
     */
    private void onTaskDequeued(final ChunkTasks task) {
        this.onTaskRemoved(task);
        this.inFlightTasks.put(task.chunkCoordinate, task);
    }

    /** Partner lane claim, under the shared dispatcher's region reservation. */
    synchronized ChunkTasks claimChunk(final long key) {
        if (this.inFlightTasks.containsKey(key))
            return null;
        final ChunkTasks task = this.tasksByChunk.remove(key);
        if (task != null)
            this.onTaskDequeued(task);
        return task;
    }

    public synchronized boolean hasPendingWork(final int cx, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        return this.tasksByChunk.containsKey(key) || this.inFlightTasks.containsKey(key);
    }

    synchronized boolean isInFlight(final ChunkTasks task) {
        return this.inFlightTasks.get(task.chunkCoordinate) == task;
    }

    /**
     * True while this queue has either queued work or a task currently being
     * processed by its worker. Unlike {@link #isEmpty()}, this is suitable for
     * external completion checks: a dequeued task is not complete until
     * {@link #completeTask(ChunkTasks)} removes it from the in-flight set.
     */
    public synchronized boolean hasWork() {
        return !this.tasksByChunk.isEmpty() || !this.inFlightTasks.isEmpty();
    }

    /**
     * True when there is no task waiting to be dequeued.
     */
    public synchronized boolean isEmpty() {
        return this.tasksByChunk.isEmpty();
    }

    public synchronized int size() {
        return this.tasksByChunk.size();
    }

    /**
     * Completion for the current queued or in-flight batch, or {@code null}
     * when this queue has no work for the chunk. Callers re-check after the
     * returned future completes because a new batch may have arrived while
     * the previous one was running.
     */
    synchronized Future<Void> getPendingWorkFuture(final long key) {
        final ChunkTasks inFlight = this.inFlightTasks.get(key);
        if (inFlight != null) {
            return inFlight.onComplete;
        }
        final ChunkTasks queued = this.tasksByChunk.get(key);
        return queued == null ? null : queued.onComplete;
    }

    /** Restored chunks are marked ready before their storage and seam pass is drained. */
    synchronized boolean hasRestoredChunkWork(long key) {
        ChunkTasks queued = this.tasksByChunk.get(key);
        ChunkTasks active = this.inFlightTasks.get(key);
        return queued != null && queued.loadInitChunk != null || active != null && active.loadInitChunk != null;
    }

    synchronized void collectCurrentWork(long key, java.util.List<Future<Void>> completions) {
        ChunkTasks active = this.inFlightTasks.get(key);
        ChunkTasks queued = this.tasksByChunk.get(key);
        if (active != null)
            completions.add(active.onComplete);
        if (queued != null)
            completions.add(queued.onComplete);
    }

    /**
     * Block until work is available. Drains all excess permits so we process
     * everything per wake.
     */
    void waitForWork() throws InterruptedException {
        this.workAvailable.acquire();
        this.workAvailable.drainPermits();
    }

    /**
     * Wake the worker thread (e.g., for shutdown).
     */
    void wakeUp() {
        this.workAvailable.release(1);
    }

    /**
     * Thin-client mode: no worker ever acquires the permits, so drop them
     * each drain to keep the semaphore from accumulating without bound.
     *
     * @return the number of discarded permits
     */
    int clearWorkSignal() {
        return this.workAvailable.drainPermits();
    }

}
