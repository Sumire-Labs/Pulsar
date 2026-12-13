/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.concurrent.atomic.LongAdder;

/**
 * How much lighting work server worlds accepted, counted per lane as tasks start. Diagnostics only: the load test
 * reads it by reflection to turn worker CPU time into a per-task and per-position cost, and nothing in Pulsar
 * depends on it.
 */
public final class LightWork {

    private static final int SKY_TASKS = 0, BLOCK_TASKS = 1, SKY_POSITIONS = 2, BLOCK_POSITIONS = 3,
        INITIAL_LIGHTS = 4, EDGE_SECTIONS = 5, BUSY_NANOS = 6;
    private static final LongAdder[] COUNTS = new LongAdder[7];
    // Thread CPU time on Windows is charged in whole timer ticks, which misjudges short bursts;
    // the load test turns this on to time tasks with the monotonic clock instead.
    private static volatile boolean timed;

    static {
        for (int i = 0; i < COUNTS.length; i++)
            COUNTS[i] = new LongAdder();
    }

    private LightWork() {}

    static void record(ChunkTasks task, boolean sky) {
        COUNTS[sky ? SKY_TASKS : BLOCK_TASKS].increment();
        if (task.initialLightChunk != null)
            COUNTS[INITIAL_LIGHTS].increment();
        else if (task.changedPositions != null)
            COUNTS[sky ? SKY_POSITIONS : BLOCK_POSITIONS].add(task.changedPositions.size());
        var edges = sky ? task.queuedEdgeChecksSky : task.queuedEdgeChecksBlock;
        if (edges != null)
            COUNTS[EDGE_SECTIONS].add(edges.size());
    }

    public static void time(boolean enabled) {
        timed = enabled;
    }

    static long started() {
        return timed ? System.nanoTime() | 1L : 0L;
    }

    static void finished(long started) {
        COUNTS[BUSY_NANOS].add(System.nanoTime() - started);
    }

    public static void reset() {
        for (LongAdder count : COUNTS)
            count.reset();
    }

    /** {skyTasks, blockTasks, skyPositions, blockPositions, initialLights, edgeSections, busyNanos}. */
    public static long[] summary() {
        long[] result = new long[COUNTS.length];
        for (int i = 0; i < result.length; i++)
            result[i] = COUNTS[i].sum();
        return result;
    }

}
