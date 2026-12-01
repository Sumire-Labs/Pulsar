/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import com.sumirelabs.pulsar.util.CoordinateUtils;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Groups deferred chunk packets whose chunks touch, including diagonally. An edit
 * spanning several chunks must reach clients in one tick; otherwise chunks whose
 * light finished first show the new blocks while their neighbours still show the old.
 */
final class ChunkPacketGroups {

    interface Waiting<T> {

        boolean test(long key, T value);

    }

    interface Since<T> {

        long get(T value);

    }

    private ChunkPacketGroups() {}

    /**
     * Returns the keys of groups that still contain a waiting member and whose oldest
     * member has waited fewer than {@code maxTicks}. Members of other groups may send.
     */
    static <T> LongOpenHashSet held(DeferredChunkUpdates<T> queue, Waiting<T> waiting, Since<T> since, long now,
        int maxTicks) {
        LongOpenHashSet held = new LongOpenHashSet();
        if (maxTicks <= 0 || queue.size() < 2)
            return held;
        LongOpenHashSet visited = new LongOpenHashSet(queue.size());
        LongArrayList group = new LongArrayList();
        queue.forEach((start, ignored) -> {
            if (!visited.add(start))
                return;
            group.clear();
            group.add(start);
            boolean anyWaiting = false;
            long oldest = Long.MAX_VALUE;
            for (int i = 0; i < group.size(); i++) {
                long key = group.getLong(i);
                T value = queue.get(key);
                anyWaiting |= waiting.test(key, value);
                oldest = Math.min(oldest, since.get(value));
                int x = CoordinateUtils.getChunkX(key);
                int z = CoordinateUtils.getChunkZ(key);
                for (int dz = -1; dz <= 1; dz++)
                    for (int dx = -1; dx <= 1; dx++) {
                        long next = CoordinateUtils.getChunkKey(x + dx, z + dz);
                        if ((dx | dz) != 0 && queue.get(next) != null && visited.add(next))
                            group.add(next);
                    }
            }
            if (anyWaiting && group.size() > 1 && now - oldest < maxTicks)
                held.addAll(group);
        });
        return held;
    }

}
