/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import net.minecraft.world.World;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DepthsUpdateStorageIndexInvokerTest {

    @Test
    void releasedA12FallsBackToHeightContextStorageMapping() throws Exception {
        // The released jar is built for Java 25 and loads only on Cleanroom.
        org.junit.jupiter.api.Assumptions.assumeFalse(com.sumirelabs.pulsar.test.ProbeJvm.legacyLauncher(),
            "Depths Update a12 needs Java 25");
        URL release = Path.of(System.getProperty("pulsar.test.depthsA12")).toUri().toURL();
        try (var loader = new URLClassLoader(new URL[]{release}, getClass().getClassLoader())) {
            Class<?> manager = loader.loadClass("sayys.depthsupdate.core.HeightManager");
            Class<?> context = loader.loadClass("sayys.depthsupdate.core.HeightContext");
            Object extended = context.getConstructor(int.class, int.class, int.class, int.class)
                .newInstance(-64, 320, 32, -64);
            var invoker = DepthsUpdateStorageIndexInvoker.resolve(manager, context, World.class);
            assertEquals("HeightContext#toStorageIndex(int)", invoker.getDescription());
            assertEquals(0, invoker.invoke(extended, null, 0));
            assertEquals(19, invoker.invoke(extended, null, 319));
            assertEquals(20, invoker.invoke(extended, null, -1));
            assertEquals(23, invoker.invoke(extended, null, -64));
            assertEquals(-1, invoker.invoke(extended, null, 320));
        }
    }

    @Test
    void newerDepthsUpdateUsesWorldAwareStorageMapping() throws Exception {
        final DepthsUpdateStorageIndexInvoker invoker = DepthsUpdateStorageIndexInvoker.resolve(
            NewHeightManager.class, Object.class, Object.class);

        assertEquals(101, invoker.invoke(null, null, 96));
        assertEquals("HeightManager#toStorageIndex(World,int)", invoker.getDescription());
    }

    public static final class NewHeightManager {

        private NewHeightManager() {}

        public static int toStorageIndex(final Object world, final int blockY) {
            return (blockY >> 4) + 95;
        }

    }

}
