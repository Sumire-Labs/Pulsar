/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraftforge.fml.common.Loader;

/**
 * Soft integration with Caves &amp; Cliffs API, the height engine that Depths
 * Update moved out of its own code.
 *
 * <p>Depths Update 0.1.13 bundles it as {@code cavesapi}
 * ({@code sayys.cavesapi}); from 0.2.0 it is the separate {@code ccapi} mod
 * ({@code sayys.ccapi}). Both describe a world's height with a
 * {@code HeightInfo} whose {@code sectionIndex(int)} returns the
 * {@code Chunk#getBlockStorageArray()} index of a block Y. Pulsar reads the
 * physical layout from it instead of assuming one: the storage order is a
 * setting (LEGACY keeps the vanilla indices, MODERN sorts by height) and may
 * differ between server and client. Chunk packets always keep the legacy
 * order, which the context's {@code wireBit(int)} gives per section.
 *
 * <p>Every world carries its own context, attached while the world is
 * constructed (on the client, from the server's message). Before that the API
 * answers with the vanilla context, so the cache is checked against the API's
 * current object rather than kept for the world's lifetime.
 */
public final class CavesCliffsHeightBridge {

    /** Mod id and API class of each release, newest first. */
    private static final String[][] RELEASES = {
        {"ccapi", "sayys.ccapi.api.CCAPI"},
        {"cavesapi", "sayys.cavesapi.api.CavesAPI"},
    };

    private static final String MOD_ID;
    private static final String API_CLASS;
    public static final boolean LOADED;

    static {
        String modId = null;
        String apiClass = null;
        for (final String[] release : RELEASES) {
            if (Loader.isModLoaded(release[0])) {
                modId = release[0];
                apiClass = release[1];
                break;
            }
        }
        MOD_ID = modId;
        API_CLASS = apiClass;
        LOADED = modId != null;
    }

    private static final Map<World, Cached> CONTEXTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Reader reader;
    private static volatile boolean failed;

    private CavesCliffsHeightBridge() {}

    /**
     * Context of a world, or null when Caves &amp; Cliffs API is not loaded. An
     * unreadable API keeps Pulsar to the vanilla sections, which every storage
     * order of a vanilla-height world shares.
     */
    public static WorldHeightContext getHeightContext(final World world) {
        if (!LOADED || world == null || world.provider == null) {
            return null;
        }
        if (failed) {
            return WorldHeightContext.VANILLA;
        }
        final Reader api;
        final Object info;
        try {
            api = reader();
            info = api.heightInfo(world);
        } catch (final Throwable t) {
            failed = true;
            Pulsar.LOGGER.warn("Caves & Cliffs API ({}) height integration disabled; extended sections will not be lit",
                MOD_ID, t);
            return WorldHeightContext.VANILLA;
        }
        final Cached cached = CONTEXTS.get(world);
        if (cached != null && cached.source == info) {
            return cached.context;
        }
        WorldHeightContext context;
        try {
            context = api.read(info);
            if (context != WorldHeightContext.VANILLA) {
                Pulsar.LOGGER.info("Caves & Cliffs API ({}) height active for dimension {}: blocks {}..{}{}",
                    MOD_ID, world.provider.getDimension(), context.getMinBlockY(), context.getMaxBlockY(),
                    world.isRemote ? " (client)" : "");
            }
        } catch (final Throwable t) {
            context = WorldHeightContext.VANILLA;
            Pulsar.LOGGER.warn(
                "Could not read the Caves & Cliffs API ({}) height of dimension {}; extended sections will not be lit",
                MOD_ID, world.provider.getDimension(), t);
        }
        CONTEXTS.put(world, new Cached(info, context));
        return context;
    }

    private static Reader reader() throws ReflectiveOperationException {
        Reader current = reader;
        if (current == null) {
            synchronized (CavesCliffsHeightBridge.class) {
                current = reader;
                if (current == null) {
                    reader = current = Reader.resolve(Class.forName(API_CLASS), World.class);
                }
            }
        }
        return current;
    }

    private record Cached(Object source, WorldHeightContext context) {}

    /**
     * Reads a {@code HeightInfo} through the methods both releases share. Kept
     * free of Minecraft types so the real API classes can be checked directly.
     */
    static final class Reader {

        /** Packet masks and Pulsar's section masks are ints. */
        private static final int MAX_SECTIONS = Integer.SIZE;
        private static final MethodType WIRE_BIT = MethodType.methodType(int.class, Object.class, int.class);

        private final MethodHandle getHeightInfo;
        private final MethodHandle minY;
        private final MethodHandle isInBounds;
        private final MethodHandle sectionIndex;
        private final ClassValue<MethodHandle> wireBit = new ClassValue<>() {
            @Override
            protected MethodHandle computeValue(final Class<?> type) {
                return findWireBit(type);
            }
        };

        private Reader(final MethodHandle getHeightInfo, final MethodHandle minY, final MethodHandle isInBounds,
            final MethodHandle sectionIndex) {
            this.getHeightInfo = getHeightInfo;
            this.minY = minY;
            this.isInBounds = isInBounds;
            this.sectionIndex = sectionIndex;
        }

        static Reader resolve(final Class<?> apiClass, final Class<?> worldClass) throws ReflectiveOperationException {
            final MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            final Method getHeightInfo = apiClass.getMethod("getHeightInfo", worldClass);
            final Class<?> info = getHeightInfo.getReturnType();
            return new Reader(
                lookup.unreflect(getHeightInfo).asType(MethodType.methodType(Object.class, Object.class)),
                lookup.unreflect(info.getMethod("minY")).asType(MethodType.methodType(int.class, Object.class)),
                lookup.unreflect(info.getMethod("isInBounds", int.class))
                    .asType(MethodType.methodType(boolean.class, Object.class, int.class)),
                lookup.unreflect(info.getMethod("sectionIndex", int.class)).asType(WIRE_BIT));
        }

        Object heightInfo(final Object world) throws Throwable {
            return this.getHeightInfo.invoke(world);
        }

        WorldHeightContext read(final Object info) throws Throwable {
            final int minSection = (int) this.minY.invoke(info) >> 4;
            int maxSection = minSection - 1;
            while (maxSection + 1 - minSection < MAX_SECTIONS
                && (boolean) this.isInBounds.invoke(info, (maxSection + 1) << 4)) {
                ++maxSection;
            }
            if (maxSection < minSection) {
                throw new IllegalStateException("Height has no sections from Y=" + (minSection << 4));
            }
            if ((boolean) this.isInBounds.invoke(info, (maxSection + 1) << 4)) {
                throw new IllegalStateException("Height exceeds " + MAX_SECTIONS + " sections");
            }
            final int sections = maxSection - minSection + 1;
            final MethodHandle wire = this.wireBit.get(info.getClass());
            final int[] storage = new int[sections];
            final int[] packet = wire == null ? null : new int[sections];
            boolean vanilla = minSection == 0 && maxSection == 15;
            for (int i = 0; i < sections; ++i) {
                final int sectionY = minSection + i;
                storage[i] = (int) this.sectionIndex.invoke(info, sectionY << 4);
                if (packet != null)
                    packet[i] = (int) wire.invoke(info, sectionY);
                vanilla &= storage[i] == sectionY && (packet == null || packet[i] == sectionY);
            }
            return vanilla ? WorldHeightContext.VANILLA
                : WorldHeightContext.mapped(minSection, maxSection, storage, packet);
        }

        /** The packet order lives on the context class, not on the public interface. */
        private static MethodHandle findWireBit(final Class<?> type) {
            if (!Modifier.isPublic(type.getModifiers())) {
                return null;
            }
            try {
                return MethodHandles.publicLookup().unreflect(type.getMethod("wireBit", int.class)).asType(WIRE_BIT);
            } catch (final ReflectiveOperationException e) {
                return null;
            }
        }

    }

}
