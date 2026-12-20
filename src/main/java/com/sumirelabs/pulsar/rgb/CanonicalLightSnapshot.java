/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.ByteArrays;
import com.sumirelabs.pulsar.util.WorldHeightContext;

/** Frozen gameplay light in an already-sent chunk while a neighbour joins its write region. */
public final class CanonicalLightSnapshot {

    private static final byte[] DARK = new byte[SWMRNibbleArray.ARRAY_SIZE];
    private static final int LAYER_BYTES = SWMRNibbleArray.ARRAY_SIZE / 16;
    private final byte[][] block;
    private final byte[][] sky;

    public CanonicalLightSnapshot(PulsarChunk chunk, boolean hasSky) {
        synchronized (chunk) {
            SWMRNibbleArray[] nibbles = chunk.pulsar$getBlockNibbles();
            block = new byte[nibbles.length][];
            for (int i = 0; i < nibbles.length; i++)
                block[i] = RgbSnapshot.copyPlane(blockData(nibbles[i]), null);
            sky = hasSky ? RgbStorage.snapshotSky(chunk.pulsar$getSkyNibbles()) : null;
        }
    }

    private static byte[] blockData(SWMRNibbleArray nibble) {
        return nibble == null ? null : nibble.getVisibleData();
    }

    private static byte[] lightOrDark(byte[] data) {
        return data == null ? DARK : data;
    }

    private static boolean sameSky(byte[] before, byte[] source, boolean inherited) {
        if (!inherited || source == DARK || source == RgbSnapshot.saturatedPlane())
            return ByteArrays.equals(before, source);
        // Every layer in a missing section inherits the 16x16 bottom face above.
        for (int offset = 0; offset < before.length; offset += LAYER_BYTES)
            if (!ByteArrays.equals(before, offset, offset + LAYER_BYTES, source, 0, LAYER_BYTES))
                return false;
        return true;
    }

    public int changedSectionMask(PulsarChunk chunk, WorldHeightContext height, int sections) {
        synchronized (chunk) {
            SWMRNibbleArray[] currentBlock = chunk.pulsar$getBlockNibbles();
            SWMRNibbleArray[] currentSky = sky == null ? null : chunk.pulsar$getSkyNibbles();
            byte[] skySource = RgbSnapshot.saturatedPlane();
            int mask = 0;
            for (int y = height.getMaxLightSection(); y >= height.getMinSection(); y--) {
                int i = height.getLightSectionIndex(y);
                SWMRNibbleArray nibble = currentSky == null ? null : currentSky[i];
                boolean inherited = nibble == null || nibble.isNullNibbleVisible();
                if (!inherited)
                    skySource = nibble.isFullVisible()
                        ? RgbSnapshot.saturatedPlane()
                        : lightOrDark(nibble.getVisibleData());
                int slot = height.getStorageIndex(y);
                if (slot < 0 || slot >= Integer.SIZE || (sections & (1 << slot)) == 0)
                    continue;
                if (!ByteArrays.equals(lightOrDark(block[i]), lightOrDark(blockData(currentBlock[i])))
                    || sky != null && !sameSky(lightOrDark(sky[i]), skySource, inherited))
                    mask |= 1 << slot;
            }
            return mask;
        }
    }

}
