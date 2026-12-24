/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.LongPredicate;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Block events of chunks whose block changes have not left yet. A client runs an event on whatever block it has
 * there, so an event that overtakes its block's change is lost or hits the old block. Server thread only.
 */
final class HeldBlockEvents<T> {

    private final Long2ObjectOpenHashMap<ArrayList<T>> chunks = new Long2ObjectOpenHashMap<>();

    void hold(long key, T event) {
        ArrayList<T> events = chunks.get(key);
        if (events == null)
            chunks.put(key, events = new ArrayList<>(4));
        events.add(event);
    }

    void remove(long key) {
        chunks.remove(key);
    }

    void clear() {
        chunks.clear();
    }

    /** Sends the events of every chunk that no longer waits, each chunk's in the order they happened. */
    void release(LongPredicate waiting, Consumer<T> send) {
        if (chunks.isEmpty())
            return;
        var iterator = chunks.long2ObjectEntrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (waiting.test(entry.getLongKey()))
                continue;
            ArrayList<T> events = entry.getValue();
            iterator.remove();
            events.forEach(send);
        }
    }

}
