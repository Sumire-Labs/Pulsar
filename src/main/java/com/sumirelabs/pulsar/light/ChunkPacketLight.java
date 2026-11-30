/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * Decides whether an otherwise block-empty section can be omitted from a
 * full chunk packet without losing light data.
 */
public final class ChunkPacketLight {

    private ChunkPacketLight() {}

    /**
     * Vanilla has no payload for a null storage slot, even when Pulsar holds
     * propagated light there. Supply light-only sections for this packet without
     * installing them into the live chunk or changing its emptiness maps.
     */
    public static ExtendedBlockStorage[] prepareSections(
        final WorldHeightContext height, final SWMRNibbleArray[] block,
        final SWMRNibbleArray[] sky, final ExtendedBlockStorage[] storage,
        final boolean hasSky, final int sectionMask) {
        ExtendedBlockStorage[] result = storage;
        SWMRNibbleArray skyAbove = null;
        for (int sectionY = height.getMaxLightSection(); sectionY >= height.getMinSection(); sectionY--) {
            final int index = height.getLightSectionIndex(sectionY);
            final SWMRNibbleArray directSky = hasSky && sky != null && index < sky.length ? sky[index] : null;
            final boolean inheritedSky = directSky == null || directSky.isNullNibbleVisible();
            if (!inheritedSky)
                skyAbove = directSky;
            final int slot = height.getStorageIndex(sectionY);
            if (slot < 0 || slot >= storage.length || storage[slot] != null
                || (sectionMask != -1 && (slot >= Integer.SIZE || (sectionMask & (1 << slot)) == 0))) {
                continue;
            }
            final SWMRNibbleArray nibble = block == null || index >= block.length ? null : block[index];
            byte[] light = null;
            if (nibble != null) {
                synchronized (nibble) {
                    final byte[] visible = nibble.getVisibleData();
                    if (visible != null && PacketLightSection.needsAbsentStorage(sectionMask == -1, visible))
                        light = visible.clone();
                }
            }
            if (sectionMask == -1 && light == null && !needsSkyPayload(skyAbove, inheritedSky)) {
                continue;
            }
            final ExtendedBlockStorage section = new ExtendedBlockStorage(sectionY << 4, hasSky);
            ChunkLightHelper.fillVanillaFromEngine(height, sky, null, section, sectionY, hasSky);
            if (light != null)
                System.arraycopy(light, 0, section.getBlockLight().getData(), 0, light.length);
            if (result == storage)
                result = storage.clone();
            result[slot] = section;
        }
        return result;
    }

    private static boolean needsSkyPayload(final SWMRNibbleArray nibble, final boolean inherited) {
        if (nibble == null)
            return false;
        synchronized (nibble) {
            if (nibble.isFullVisible())
                return false;
            final byte[] data = nibble.getVisibleData();
            if (data == null)
                return true;
            // A missing sky section inherits just the bottom layer of its source.
            final int bytes = inherited ? data.length / 16 : data.length;
            for (int j = 0; j < bytes; j++)
                if (data[j] != (byte) 0xFF)
                    return true;
            return false;
        }
    }

    /**
     * Vanilla only checks the section's block count. That drops block light,
     * or non-default sky light, when the affected 16-cubed section contains
     * no blocks (MC-80966). A packet may omit the section only when both its
     * blocks and every light array written by that packet are trivial.
     */
    public static boolean isTrivialForPacket(final ExtendedBlockStorage section,
        final boolean writeSkylight) {
        return PacketLightSection.isTrivial(
            section.isEmpty(),
            section.getBlockLight() == null ? null : section.getBlockLight().getData(),
            section.getSkyLight() == null ? null : section.getSkyLight().getData(),
            writeSkylight);
    }

}
