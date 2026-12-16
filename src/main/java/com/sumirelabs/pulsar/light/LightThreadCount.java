/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

/** -1 selects ScalableLux's CPU/3 policy. Zero once meant one thread per lane, so it stays two threads. */
public final class LightThreadCount {

    private LightThreadCount() {}

    public static int resolve(int configured, int processors) {
        return configured < 0
            ? Math.max(1, Math.min(16, processors / 3))
            : configured == 0 ? 2 : Math.min(16, configured);
    }

}
