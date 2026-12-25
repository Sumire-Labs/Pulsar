/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * Single-writer primitive table that other threads read without a lock. A slot's key never changes once it is set, and
 * a rebuilt table is published whole. A reader that overlaps a write may still find what was there before it, but never
 * another key's value. Values are stored plainly, so they must be immutable with final fields, as records are.
 */
final class PublishedIntTable<V> {

    /** Key of a free slot; never a block position. */
    private static final int FREE = Integer.MIN_VALUE;
    private static final Object REMOVED = new Object();
    private static final class Table {

        final int[] keys;
        // Not an AtomicReferenceArray: some virus scanners flag jars that use one (CVE-2012-0507).
        final Object[] values;
        Table(int capacity) {
            keys = new int[capacity];
            Arrays.fill(keys, FREE);
            values = new Object[capacity];
        }

    }
    private volatile Table table = new Table(4);
    private int used;
    private volatile int size;

    private static int hash(int key) {
        key ^= key >>> 16;
        key *= 0x7feb352d;
        key ^= key >>> 15;
        return key;
    }

    @SuppressWarnings("unchecked")
    V get(int key) {
        Table current = table;
        int[] keys = current.keys;
        int mask = keys.length - 1;
        for (int slot = hash(key) & mask;; slot = (slot + 1) & mask) {
            int found = keys[slot];
            if (found == key) {
                Object value = current.values[slot];
                return value == REMOVED ? null : (V) value;
            }
            // Deleted slots keep both their key and their place in the probe chain.
            if (found == FREE)
                return null;
        }
    }

    void put(int key, V value) {
        if (value == null)
            throw new NullPointerException("value");
        if (key == FREE)
            throw new IllegalArgumentException("key");
        Table current = table;
        if ((used + 1) * 4 >= current.keys.length * 3) {
            current = rebuild(size * 2 < current.keys.length ? current.keys.length : current.keys.length * 2);
        }
        int mask = current.keys.length - 1;
        for (int slot = hash(key) & mask;; slot = (slot + 1) & mask) {
            int found = current.keys[slot];
            if (found == FREE) {
                current.values[slot] = value;
                current.keys[slot] = key;
                used++;
                size++;
                return;
            }
            if (found == key) {
                boolean removed = current.values[slot] == REMOVED;
                current.values[slot] = value;
                if (removed)
                    size++;
                return;
            }
        }
    }

    void remove(int key) {
        Table current = table;
        int mask = current.keys.length - 1;
        for (int slot = hash(key) & mask;; slot = (slot + 1) & mask) {
            int found = current.keys[slot];
            if (found == FREE)
                return;
            if (found == key) {
                if (current.values[slot] != REMOVED) {
                    current.values[slot] = REMOVED;
                    size--;
                }
                return;
            }
        }
    }

    private Table rebuild(int capacity) {
        Table old = table, next = new Table(capacity);
        for (int i = 0; i < old.keys.length; i++) {
            Object value = old.values[i];
            if (value == null || value == REMOVED)
                continue;
            int slot = hash(old.keys[i]) & (capacity - 1);
            while (next.keys[slot] != FREE)
                slot = (slot + 1) & (capacity - 1);
            next.keys[slot] = old.keys[i];
            next.values[slot] = value;
        }
        used = size;
        table = next;
        return next;
    }

    int size() {
        return size;
    }
    boolean isEmpty() {
        return size == 0;
    }

    void forEachKey(IntConsumer consumer) {
        Table current = table;
        for (int i = 0; i < current.keys.length; i++) {
            int key = current.keys[i];
            Object value = current.values[i];
            if (key != FREE && value != null && value != REMOVED)
                consumer.accept(key);
        }
    }

}
