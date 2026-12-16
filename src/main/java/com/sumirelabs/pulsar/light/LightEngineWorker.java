/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.Supplier;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;

/**
 * Runs one light lane's tasks and owns that lane's reusable engine pool.
 *
 * <p>Server lanes are drained by the shared {@link ParallelLightScheduler}. The thin client
 * invokes {@link #processOnePendingUntil(long)} from its main-thread tick instead.
 */
final class LightEngineWorker {

    private final int maxCachedEngines;

    private final LightQueue queue;
    private final LightTaskScheduler scheduler;
    private final ConcurrentLinkedDeque<PulsarEngine> enginePool = new ConcurrentLinkedDeque<>();
    // A client lane has one consumer, so needs no concurrent pool.
    private PulsarEngine singleEngine;
    private boolean singleEngineInUse;
    private final Supplier<PulsarEngine> engineFactory;
    private final BiConsumer<ChunkTasks, PulsarEngine> taskProcessor;
    private final Consumer<ChunkTasks> runWithEngine = this::processTask;
    private final String operationName;
    private final ParallelLightScheduler parallel;
    private final Object lockOwner;
    private final AtomicInteger parallelJobsMax;
    private final Object completionMonitor = new Object();
    private int activeJobs;
    LightEngineWorker partner;

    private volatile boolean running = true;

    LightEngineWorker(final LightQueue queue,
        final Supplier<PulsarEngine> engineFactory,
        final BiConsumer<ChunkTasks, PulsarEngine> taskProcessor,
        final String operationName,
        final boolean server,
        final Object lockOwner,
        final AtomicInteger parallelJobsMax) {
        this.queue = queue;
        this.scheduler = new LightTaskScheduler(queue, System::nanoTime);
        this.engineFactory = engineFactory;
        this.taskProcessor = taskProcessor;
        this.operationName = operationName;
        this.lockOwner = lockOwner;
        this.parallelJobsMax = parallelJobsMax;
        this.maxCachedEngines = Math.max(0, Math.min(16, PulsarConfig.performance.cachedEnginesPerLane));

        if (server) {
            this.parallel = ParallelLightScheduler.shared(LightThreadCount.resolve(
                PulsarConfig.features.experimentalServerLightThreads, Runtime.getRuntime().availableProcessors()));
            this.parallel.register(this);
        } else {
            this.parallel = null;
        }
    }

    Object lockOwner() {
        return this.lockOwner;
    }
    void setParallelWakeup(Runnable wakeup) {
        this.queue.setParallelWakeup(wakeup);
    }

    ChunkTasks claimAvailable(LongPredicate allowed) {
        return this.running ? this.scheduler.claimAvailable(allowed) : null;
    }

    ChunkTasks claimChunk(long key) {
        return this.running ? this.queue.claimChunk(key) : null;
    }

    void pairWith(LightEngineWorker other) {
        if (this.parallel != null && other != null && this.parallel == other.parallel) {
            this.parallel.pair(this, other);
        }
    }

    void jobClaimed(int simultaneousWorldJobs) {
        synchronized (this.completionMonitor) {
            this.activeJobs++;
        }
        if (LightStats.enabled)
            this.parallelJobsMax.accumulateAndGet(simultaneousWorldJobs, Math::max);
    }

    void jobFinished() {
        synchronized (this.completionMonitor) {
            this.activeJobs--;
            this.completionMonitor.notifyAll();
        }
    }

    void processClaimedTask(ChunkTasks task) {
        this.queue.runClaimedTask(task, this.runWithEngine);
    }

    private void processTask(ChunkTasks task) {
        PulsarEngine engine = this.acquireEngine();
        try {
            this.taskProcessor.accept(task, engine);
        } finally {
            this.releaseEngine(engine);
        }
    }

    /** Client lanes take turns after each complete task, sharing one deadline. */
    boolean processOnePendingUntil(final long deadline) {
        if (!this.running || this.queue.isEmpty() || System.nanoTime() - deadline >= 0L)
            return false;
        try {
            return this.scheduler.drainOneUntil(deadline, () -> this.running, this.runWithEngine);
        } catch (final Throwable t) {
            Pulsar.LOGGER.error("Exception in " + this.operationName, t);
            return false;
        }
    }

    private PulsarEngine acquireEngine() {
        if (this.parallel == null && !this.singleEngineInUse) {
            if (this.singleEngine == null)
                this.singleEngine = this.engineFactory.get();
            this.singleEngineInUse = true;
            return this.singleEngine;
        }
        final PulsarEngine cached = this.enginePool.pollFirst();
        return cached != null ? cached : this.engineFactory.get();
    }

    private void releaseEngine(final PulsarEngine engine) {
        if (engine == this.singleEngine) {
            this.singleEngineInUse = false;
            return;
        }
        if (this.enginePool.size() < this.maxCachedEngines) {
            this.enginePool.addFirst(engine);
        }
    }

    void requestStop() {
        this.running = false;
        if (this.parallel != null)
            this.parallel.unregister(this);
    }

    void awaitStop() {
        final long deadline = System.nanoTime() + 1_000_000_000L;
        synchronized (this.completionMonitor) {
            while (this.activeJobs != 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L)
                    break;
                try {
                    this.completionMonitor.wait(Math.max(1L, remaining / 1_000_000L));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

}
