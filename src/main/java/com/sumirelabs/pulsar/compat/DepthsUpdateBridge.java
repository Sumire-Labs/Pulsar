/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;
import net.minecraftforge.fml.common.Loader;

/**
 * Soft integration with Depths Update's per-dimension height API.
 *
 * <p>Depths Update extends {@code Chunk.storageArrays}, but deliberately keeps
 * vanilla sections at physical indices {@code 0..15}; negative sections are
 * appended in a different order. Pulsar therefore cannot infer a world
 * section from an array index. This bridge asks Depths Update for both the
 * configured bounds and its authoritative {@code toStorageIndex} mapping,
 * then snapshots those values into a reflection-free
 * {@link WorldHeightContext} used by the engines.
 *
 * <p>All Depths Update types are accessed reflectively so the mod remains an
 * optional dependency. Contexts are cached weakly per world; height changes
 * require rebuilding chunk storage in Depths Update itself, so a context is
 * immutable for a world's lifetime.
 *
 * <p>This API is the one of Depths Update up to a12 and of forks built on it,
 * such as Depths Update Lite. Depths Update 0.1.13 and later keep the mod id
 * but moved the height engine to Caves &amp; Cliffs API, which
 * {@link CavesCliffsHeightBridge} reads; without this API the mod is treated
 * as absent here.
 */
public final class DepthsUpdateBridge {

    public static final boolean LOADED = Loader.isModLoaded("depthsupdate") && hasHeightApi();

    private static final int UNRESOLVED = 0;
    private static final int OK = 1;
    private static final int FAILED = 2;
    private static final Map<World, WorldHeightContext> CONTEXTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile int state = UNRESOLVED;
    private static Method getHeightInfo;
    private static Method isExtended;
    private static Method minY;
    private static Method maxY;
    private static DepthsUpdateStorageIndexInvoker storageIndexInvoker;

    private DepthsUpdateBridge() {}

    private static boolean hasHeightApi() {
        try {
            Class.forName("sayys.depthsupdate.api.DepthsUpdateAPI", false, DepthsUpdateBridge.class.getClassLoader());
            return true;
        } catch (final ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Height of any world. Height mods with their own section layout are asked first: CaveBiomesAPI, Caves &amp;
     * Cliffs API (Depths Update 0.1.13 and later), then the API described above. Anything else, such as Expanded
     * World Height, is read from {@code World.getHeight()} with sections stored upward from Y=0.
     */
    public static WorldHeightContext getHeightContext(final World world) {
        if (world == null || world.provider == null) {
            return WorldHeightContext.VANILLA;
        }

        if (CaveBiomesHeightBridge.LOADED) {
            final WorldHeightContext caveBiomesHeight = CaveBiomesHeightBridge.getHeightContext(world);
            if (caveBiomesHeight != null) {
                return caveBiomesHeight;
            }
        }
        if (CavesCliffsHeightBridge.LOADED) {
            final WorldHeightContext cavesCliffsHeight = CavesCliffsHeightBridge.getHeightContext(world);
            if (cavesCliffsHeight != null) {
                return cavesCliffsHeight;
            }
        }
        if (!LOADED) {
            int height = world.getHeight();
            if (height == 256)
                return WorldHeightContext.VANILLA;
            return CONTEXTS.computeIfAbsent(world, ignored -> WorldHeightContext.zeroBased(height));
        }
        // An unreadable Depths mapping may contain negative or reordered sections.
        if (state == FAILED)
            return WorldHeightContext.VANILLA;

        final WorldHeightContext cached = CONTEXTS.get(world);
        if (cached != null) {
            return cached;
        }

        if (state == UNRESOLVED) {
            try {
                resolve();
            } catch (final Throwable t) {
                state = FAILED;
                Pulsar.LOGGER.warn(
                    "Depths Update height integration disabled; extended sections will not be lit", t);
                return WorldHeightContext.VANILLA;
            }
        }
        if (state != OK) {
            return WorldHeightContext.VANILLA;
        }

        try {
            final Object heightInfo = getHeightInfo.invoke(null, world);
            if (heightInfo == null)
                return WorldHeightContext.VANILLA;
            if (!(Boolean) isExtended.invoke(heightInfo)) {
                WorldHeightContext context = WorldHeightContext.zeroBased(world.getHeight());
                CONTEXTS.put(world, context);
                return context;
            }

            final int minimumY = (Integer) minY.invoke(heightInfo);
            final int maximumY = (Integer) maxY.invoke(heightInfo);
            final int minimumSection = minimumY >> 4;
            final int maximumSection = (maximumY - 1) >> 4;
            final int[] mapping = new int[maximumSection - minimumSection + 1];

            for (int sectionY = minimumSection; sectionY <= maximumSection; ++sectionY) {
                mapping[sectionY - minimumSection] = storageIndexInvoker.invoke(heightInfo, world, sectionY << 4);
            }

            final WorldHeightContext context = WorldHeightContext.mapped(minimumSection, maximumSection, mapping);
            CONTEXTS.put(world, context);
            Pulsar.LOGGER.info(
                "Depths Update height integration active for dimension {}: sections {}..{} using {}",
                world.provider.getDimension(), minimumSection, maximumSection,
                storageIndexInvoker.getDescription());
            return context;
        } catch (final Throwable t) {
            CONTEXTS.put(world, WorldHeightContext.VANILLA);
            Pulsar.LOGGER.warn(
                "Failed to read Depths Update height context for dimension {}; extended sections will not be lit",
                world.provider.getDimension(), t);
            return WorldHeightContext.VANILLA;
        }
    }

    private static synchronized void resolve() throws ReflectiveOperationException {
        if (state != UNRESOLVED) {
            return;
        }

        final Class<?> apiClass = Class.forName("sayys.depthsupdate.api.DepthsUpdateAPI");
        final Class<?> heightInfoClass = Class.forName("sayys.depthsupdate.api.HeightInfo");
        final Class<?> heightManagerClass = Class.forName("sayys.depthsupdate.core.HeightManager");
        final Class<?> heightContextClass = Class.forName("sayys.depthsupdate.core.HeightContext");

        getHeightInfo = apiClass.getMethod("getHeightInfo", World.class);
        isExtended = heightInfoClass.getMethod("isExtended");
        minY = heightInfoClass.getMethod("minY");
        maxY = heightInfoClass.getMethod("maxY");
        storageIndexInvoker = DepthsUpdateStorageIndexInvoker.resolve(
            heightManagerClass, heightContextClass, World.class);
        state = OK;
    }

}
