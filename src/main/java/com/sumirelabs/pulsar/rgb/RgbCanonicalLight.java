/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.chunk.Chunk;

/** Install a completed RGB maximum under the caller's chunk monitor. No propagation is needed. */
public final class RgbCanonicalLight {

    private RgbCanonicalLight() {}
    /**
     * {@code lazySky} marks sky sections whose channels are all NULL; the canonical section stays NULL
     * there too. Scalar sky work skips NULL sections, and its 3x3 null-section check spreads any
     * non-null one to its neighbours, so a needless non-null section here makes later sky updates
     * walk every empty section in the area.
     */
    public static void install(Chunk chunk, RgbSnapshot snapshot, boolean sky, boolean[] empty,
        boolean[] lazySky, WorldHeightContext height) {
        if (!Thread.holdsLock(chunk))
            throw new IllegalStateException("Canonical RGB publication requires its chunk monitor");
        PulsarChunk target = (PulsarChunk) chunk;
        SWMRNibbleArray[] old = sky ? target.pulsar$getSkyNibbles() : target.pulsar$getBlockNibbles();
        SWMRNibbleArray[] next = old != null && old.length == snapshot.sectionCount()
            ? old
            : new SWMRNibbleArray[snapshot.sectionCount()];
        int mask = 0;
        for (int s = 0; s < snapshot.sectionCount(); s++) {
            SWMRNibbleArray value = project(snapshot, s, next[s], sky && lazySky != null && lazySky[s]);
            if (value == null)
                continue;
            if (next == old)
                next = old.clone();
            next[s] = value;
            int slot = height.getStorageIndex(snapshot.minSection + s);
            if (slot >= 0 && slot < 32)
                mask |= 1 << slot;
        }
        if (sky) {
            if (next != old)
                target.pulsar$setSkyNibbles(next);
            if (empty != null)
                target.pulsar$setSkyEmptinessMap(empty);
        } else {
            if (next != old)
                target.pulsar$setBlockNibbles(next);
            if (empty != null)
                target.pulsar$setBlockEmptinessMap(empty);
        }
        if (mask != 0)
            target.pulsar$syncLightToVanilla(mask);
    }
    /**
     * The canonical nibble for section {@code s}, or null when {@code previous} already holds it. A lazy
     * section reads the same either way: the maximum of the channels' extrusions is the extrusion of the
     * canonical section above, because every NULL canonical section has only NULL channels.
     */
    static SWMRNibbleArray project(RgbSnapshot snapshot, int s, SWMRNibbleArray previous, boolean lazy) {
        if (lazy)
            return previous != null && previous.isNullNibbleVisible() ? null : new SWMRNibbleArray(null, true);
        if (snapshot.canonicalFull(s)) {
            if (previous != null && previous.isFullVisible())
                return null;
            SWMRNibbleArray value = new SWMRNibbleArray();
            value.setFull();
            value.updateVisible();
            return value;
        }
        if (snapshot.canonicalAbsent(s))
            return previous != null && previous.isZeroVisible() && !previous.isNullNibbleVisible()
                ? null
                : new SWMRNibbleArray(); // UNINIT zero, not NULL: NULL would extrude light from above.
        return previous != null && snapshot.matchesCanonical(s, previous.getVisibleData())
            ? null
            : snapshot.canonicalNibble(s);
    }

}
