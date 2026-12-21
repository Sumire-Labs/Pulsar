/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import com.sumirelabs.pulsar.compat.CaveBiomesHeightBridge;
import com.sumirelabs.pulsar.compat.CavesCliffsHeightBridge;
import com.sumirelabs.pulsar.compat.DepthsUpdateBridge;

import net.minecraft.world.World;

/**
 * Resolves immutable lighting bounds for a world.
 *
 * <p>Height mods with their own section layout are asked first: CaveBiomesAPI,
 * Caves &amp; Cliffs API (Depths Update 0.1.13 and later), then the Depths Update
 * API of a12 and its forks. Anything else, such as Expanded World Height, is
 * read from {@code World.getHeight()} with sections stored upward from Y=0.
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
        if (CavesCliffsHeightBridge.LOADED) {
            final WorldHeightContext cavesCliffsHeight = CavesCliffsHeightBridge.getHeightContext(world);
            if (cavesCliffsHeight != null) {
                return cavesCliffsHeight;
            }
        }
        return DepthsUpdateBridge.getHeightContext(world);
    }

}
