/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldHeightContextTest {

    @Test
    void zeroBasedHeightIsExclusiveEvenWithinTheLastSection() {
        assertSame(WorldHeightContext.VANILLA, WorldHeightContext.zeroBased(256));
        var height = WorldHeightContext.zeroBased(257);
        assertTrue(height.containsBlockY(256));
        assertFalse(height.containsBlockY(257));
        assertEquals(16, height.getStorageIndex(16));
        assertEquals(0x1FFFF, height.getFullChunkSectionMask());
    }

    @Test
    void vanillaContextUsesVanillaBoundsAndStorageIndices() {
        final WorldHeightContext context = WorldHeightContext.VANILLA;

        assertEquals(0, context.getMinSection());
        assertEquals(15, context.getMaxSection());
        assertEquals(-1, context.getMinLightSection());
        assertEquals(16, context.getMaxLightSection());
        assertEquals(18, context.getTotalLightSections());
        assertEquals(0xFFFF, context.getFullChunkSectionMask());
        assertEquals(0, context.getStorageIndex(0));
        assertEquals(15, context.getStorageIndex(15));
        assertEquals(-1, context.getStorageIndex(-1));
        assertTrue(context.containsBlockY(0));
        assertTrue(context.containsBlockY(255));
        assertFalse(context.containsBlockY(-1));
        assertFalse(context.containsBlockY(256));
    }

    @Test
    void mappedContextSupportsDepthsUpdateStorageLayout() {
        // Depths Update default: logical sections -4..19. Vanilla/upper
        // sections keep indices 0..19; negative sections are appended from
        // closest to the surface (-1) to deepest (-4).
        final int[] storageMapping = new int[24];
        storageMapping[0] = 23; // section -4
        storageMapping[1] = 22; // section -3
        storageMapping[2] = 21; // section -2
        storageMapping[3] = 20; // section -1
        for (int sectionY = 0; sectionY <= 19; ++sectionY) {
            storageMapping[sectionY + 4] = sectionY;
        }

        final WorldHeightContext context = WorldHeightContext.mapped(-4, 19, storageMapping);

        assertEquals(-64, context.getMinBlockY());
        assertEquals(319, context.getMaxBlockY());
        assertEquals(26, context.getTotalLightSections());
        assertEquals(0xFFFFFF, context.getFullChunkSectionMask());
        assertEquals(23, context.getStorageIndex(-4));
        assertEquals(20, context.getStorageIndex(-1));
        assertEquals(0, context.getStorageIndex(0));
        assertEquals(19, context.getStorageIndex(19));
        assertEquals(-4, context.getSectionForStorageIndex(23));
        assertEquals(-1, context.getSectionForStorageIndex(20));
        assertEquals(0, context.getSectionForStorageIndex(0));
        assertEquals(0, context.getLightSectionIndex(-5));
        assertEquals(25, context.getLightSectionIndex(20));
        assertTrue(context.containsBlockY(-64));
        assertTrue(context.containsBlockY(319));
        assertFalse(context.containsBlockY(-65));
        assertFalse(context.containsBlockY(320));
    }

    @Test
    void mappedContextRejectsDuplicateStorageIndices() {
        assertThrows(IllegalArgumentException.class,
            () -> WorldHeightContext.mapped(-1, 0, new int[]{0, 0}));
    }

    @Test
    void mappedContextAllowsUnusedPhysicalStorageSlots() {
        // Depths Update retains all 16 vanilla storage slots even when a
        // configured build range only uses a subset of them.
        final WorldHeightContext context = WorldHeightContext.mapped(4, 19, new int[]{
            4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19
        });

        assertEquals(4, context.getStorageIndex(4));
        assertEquals(19, context.getStorageIndex(19));
        assertEquals(0xFFFFF, context.getFullChunkSectionMask());
        assertEquals(Integer.MIN_VALUE, context.getSectionForStorageIndex(0));
        assertEquals(4, context.getSectionForStorageIndex(4));
    }

    @Test
    void packetBitsDefaultToStorageIndices() {
        final WorldHeightContext context = WorldHeightContext.mapped(-1, 0, new int[]{1, 0}, new int[]{1, 0});

        assertEquals(1, context.getPacketBit(-1));
        assertEquals(0, context.getPacketBit(0));
        assertEquals(-1, context.getPacketBit(1));
        assertEquals(0b10, context.packetMaskToStorageMask(0b10));
        assertEquals(0b10, context.storageMaskToPacketMask(0b10));
        assertEquals(1, WorldHeightContext.VANILLA.getPacketBit(1));
        assertEquals(0x8001, WorldHeightContext.VANILLA.packetMaskToStorageMask(0x8001));
    }

    @Test
    void modernStorageOrderKeepsLegacyPacketBits() {
        // Caves & Cliffs API with MODERN order: storage ascends from Y=-64,
        // packets keep the legacy order (0..19 in place, then -1 down to -4).
        final int[] storage = new int[24];
        final int[] packet = new int[24];
        for (int sectionY = -4; sectionY <= 19; ++sectionY) {
            storage[sectionY + 4] = sectionY + 4;
            packet[sectionY + 4] = sectionY >= 0 ? sectionY : 19 - sectionY;
        }

        final WorldHeightContext context = WorldHeightContext.mapped(-4, 19, storage, packet);

        assertEquals(0, context.getStorageIndex(-4));
        assertEquals(23, context.getPacketBit(-4));
        assertEquals(4, context.getStorageIndex(0));
        assertEquals(0, context.getPacketBit(0));
        assertEquals(1, context.packetMaskToStorageMask(1 << 23));
        assertEquals(1 << 4, context.packetMaskToStorageMask(1));
        assertEquals(1, context.storageMaskToPacketMask(1 << 4));
        assertEquals(1 << 20, context.storageMaskToPacketMask(1 << 3));
        assertEquals(0xFFFFFF, context.packetMaskToStorageMask(0xFFFFFF));
        assertEquals(-1, context.packetMaskToStorageMask(-1));
        assertEquals(-1, context.storageMaskToPacketMask(-1));
        // A bit beyond the world's sections names no section and is kept.
        assertEquals(1 << 30 | 1, context.storageMaskToPacketMask(1 << 30 | 1 << 4));
        for (int bit = 0; bit < 24; ++bit)
            assertEquals(1 << bit, context.storageMaskToPacketMask(context.packetMaskToStorageMask(1 << bit)));
    }

    @Test
    void packetMappingRejectsDuplicateOrOutOfRangeBits() {
        assertThrows(IllegalArgumentException.class,
            () -> WorldHeightContext.mapped(-1, 0, new int[]{0, 1}, new int[]{1, 1}));
        assertThrows(IllegalArgumentException.class,
            () -> WorldHeightContext.mapped(-1, 0, new int[]{0, 1}, new int[]{1, 32}));
        assertThrows(IllegalArgumentException.class,
            () -> WorldHeightContext.mapped(-1, 0, new int[]{0, 1}, new int[]{0}));
    }

    @Test
    void standardCaveBiomesWorldUsesShiftedStorageAndTheFullPhysicalMask() {
        final WorldHeightContext context = WorldHeightContext.withinStorageRange(0, 15, -4, 19);

        assertEquals(0, context.getMinBlockY());
        assertEquals(255, context.getMaxBlockY());
        assertEquals(4, context.getStorageIndex(0));
        assertEquals(19, context.getStorageIndex(15));
        assertEquals(-1, context.getStorageIndex(-1));
        assertEquals(Integer.MIN_VALUE, context.getSectionForStorageIndex(20));
        assertEquals(0xFFFFFF, context.getFullChunkSectionMask());
    }

}
