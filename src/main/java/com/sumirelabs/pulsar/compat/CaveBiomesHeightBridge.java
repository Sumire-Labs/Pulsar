/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraftforge.fml.common.Loader;

public final class CaveBiomesHeightBridge {

    public static final boolean LOADED = Loader.isModLoaded("cavebiomesapi");
    private static final Map<World, WorldHeightContext> CONTEXTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile boolean unavailable;

    private CaveBiomesHeightBridge() {}

    public static WorldHeightContext getHeightContext(final World world) {
        if (world == null || world.provider == null || unavailable) {
            return null;
        }
        return CONTEXTS.computeIfAbsent(world, CaveBiomesHeightBridge::readHeightContext);
    }

    private static WorldHeightContext readHeightContext(final World world) {
        try {
            final Class<?> api = Class.forName("net.celestiald.cavebiomes.api.WorldHeightAPI");
            final int storageMinSection = (int) api.getMethod("getMinY").invoke(null) >> 4;
            final int storageMaxSection = ((int) api.getMethod("getMaxY").invoke(null) - 1) >> 4;
            final boolean extended = (boolean) api.getMethod("usesExtendedHeight", World.class).invoke(null, world);
            // CaveBiomes shifts physical storage globally, even in worlds with vanilla build limits.
            return WorldHeightContext.withinStorageRange(extended ? storageMinSection : 0,
                extended ? storageMaxSection : 15, storageMinSection, storageMaxSection);
        } catch (final ReflectiveOperationException | LinkageError e) {
            unavailable = true;
            Pulsar.LOGGER.warn("Could not read the CaveBiomesAPI chunk storage range", e);
            return null;
        }
    }

}
