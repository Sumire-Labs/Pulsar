/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.dynamic;

/**
 * Server-readable creeper fuse state. Vanilla exposes the flash intensity only on the client, so dynamic light
 * reads the same fields through this mixin-implemented view.
 */
public interface CreeperFuse {

    int pulsar$timeSinceIgnited();
    int pulsar$fuseTime();

    /** The creeper's flash intensity, 0 to 1, as {@code EntityCreeper.getCreeperFlashIntensity(0)} computes it. */
    default float pulsar$flashIntensity() {
        int span = pulsar$fuseTime() - 2;
        return span <= 0 ? 0 : Math.max(0, Math.min(1, (float) pulsar$timeSinceIgnited() / span));
    }

}
