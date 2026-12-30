/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import com.sumirelabs.pulsar.compat.DepthsUpdateBridge;

import net.minecraft.world.World;

/**
 * Resolves immutable lighting bounds for a world.
 *
 * <p>Other mods rewrite this method to add their own height, so it stays this small. Caves &amp; Cliffs Backport puts
 * its height in front of both returns and does nothing if there is a third one. Farmer's Future Delight replaces the
 * whole body and passes the worlds that it does not extend to {@link DepthsUpdateBridge}.
 */
public final class WorldUtil {

    private WorldUtil() {}

    public static WorldHeightContext getHeightContext(final World world) {
        if (world == null || world.provider == null) {
            return WorldHeightContext.VANILLA;
        }
        return DepthsUpdateBridge.getHeightContext(world);
    }

}
