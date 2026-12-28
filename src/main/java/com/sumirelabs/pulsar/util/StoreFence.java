/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/**
 * Makes the stores before a call visible to other threads ahead of the stores after it, without the stall of a
 * volatile store.
 *
 * <p>Java 9 has this fence on {@code VarHandle}, Java 8 only on {@code sun.misc.Unsafe}. The JIT inlines it through the
 * constant handle.
 */
public final class StoreFence {

    private static final MethodHandle FENCE = find();
    static volatile int fallback;

    private StoreFence() {}

    public static void storeStore() {
        try {
            FENCE.invokeExact();
        } catch (final Throwable failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static MethodHandle find() {
        final MethodType type = MethodType.methodType(void.class);
        final MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        try {
            return lookup.findStatic(Class.forName("java.lang.invoke.VarHandle"), "storeStoreFence", type);
        } catch (final ReflectiveOperationException java8) {
            // Below.
        }
        try {
            final Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            final Field instance = unsafe.getDeclaredField("theUnsafe");
            instance.setAccessible(true);
            return lookup.findVirtual(unsafe, "storeFence", type).bindTo(instance.get(null));
        } catch (final ReflectiveOperationException | RuntimeException unavailable) {
            // Below.
        }
        try {
            return MethodHandles.lookup().findStatic(StoreFence.class, "volatileStore", type);
        } catch (final ReflectiveOperationException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Slower, but the runtimes order later stores after it too. */
    private static void volatileStore() {
        fallback = 0;
    }

}
