/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.dynamic;

/**
 * How many ticks moved dynamic lights waited before the server captured their new surroundings. Diagnostics only:
 * the load test reads it by reflection, and nothing in Pulsar depends on it.
 */
public final class CaptureWaits {

    private static final int BUCKETS = 401;
    private static final long[] COUNTS = new long[BUCKETS];
    private static long total, max;

    private CaptureWaits() {}

    static synchronized void record(long ticks) {
        int bucket = (int) Math.max(0, Math.min(BUCKETS - 1, ticks));
        COUNTS[bucket]++;
        total++;
        max = Math.max(max, ticks);
    }
    public static synchronized void reset() {
        java.util.Arrays.fill(COUNTS, 0);
        total = 0;
        max = 0;
    }
    /** {count, p50, p95, p99, max} in ticks; waits above 400 ticks count as 400 for the percentiles. */
    public static synchronized long[] summary() {
        return new long[]{total, percentile(.50), percentile(.95), percentile(.99), max};
    }
    private static long percentile(double fraction) {
        if (total == 0)
            return 0;
        long target = (long) Math.ceil(fraction * total), seen = 0;
        for (int bucket = 0; bucket < BUCKETS; bucket++) {
            seen += COUNTS[bucket];
            if (seen >= target)
                return bucket;
        }
        return BUCKETS - 1;
    }

}
