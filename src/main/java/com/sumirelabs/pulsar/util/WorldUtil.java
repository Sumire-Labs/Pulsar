/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import com.sumirelabs.pulsar.compat.CaveBiomesHeightBridge;
import com.sumirelabs.pulsar.compat.DepthsUpdateBridge;

import net.minecraft.world.World;

/**
 * Resolves immutable lighting bounds for a world.
 */
public final class WorldUtil {

    private WorldUtil() {}

    public static WorldHeightContext getHeightContext(final World world) {
        if (CaveBiomesHeightBridge.LOADED) {
            final WorldHeightContext caveBiomesHeight = CaveBiomesHeightBridge.getHeightContext(world);
            if (caveBiomesHeight != null) {
                return caveBiomesHeight;
            }
        }
        return DepthsUpdateBridge.getHeightContext(world);
    }

}
