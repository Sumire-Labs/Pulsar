/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import java.util.Arrays;

/**
 * Immutable, per-world section bounds and logical-to-physical chunk-storage
 * mapping used by the lighting engine.
 *
 * <p>Pulsar keeps all of its own arrays in ascending world-section order.
 * Vanilla happens to store sections in that same order, but height-extension
 * mods are free to use a different physical layout. In particular, Depths
 * Update preserves vanilla indices {@code 0..15} and appends negative-Y
 * sections at the end in reverse order. Keeping that translation here stops
 * storage layout details from leaking into the BFS hot paths.
 *
 * <p>Chunk packets select sections with a bit mask. Usually a section's bit is
 * its storage index, but Caves &amp; Cliffs API can sort storage by height while
 * packets keep the legacy order, so a context may carry a separate packet bit
 * for every section.
 */
public final class WorldHeightContext {

    public static final WorldHeightContext VANILLA = contiguous(0, 15);

    private final int minSection;
    private final int maxSection;
    private final int maxBlockY;
    private final int minLightSection;
    private final int maxLightSection;
    private final int[] storageIndexBySection;
    private final int[] sectionByStorageIndex;
    /** Chunk-packet bit by ascending section, or null when it equals the storage index. */
    private final int[] packetBitBySection;

    private WorldHeightContext(final int minSection, final int maxSection,
        final int[] storageIndexBySection, final int maxBlockY) {
        this(minSection, maxSection, storageIndexBySection, maxBlockY, 0, null);
    }

    private WorldHeightContext(final int minSection, final int maxSection,
        final int[] storageIndexBySection, final int maxBlockY, final int storageSectionCount,
        final int[] packetBitBySection) {
        if (minSection > maxSection) {
            throw new IllegalArgumentException("Minimum section exceeds maximum section");
        }
        final int totalSections = maxSection - minSection + 1;
        if (storageIndexBySection.length != totalSections) {
            throw new IllegalArgumentException("Storage mapping length does not match section bounds");
        }

        this.minSection = minSection;
        this.maxSection = maxSection;
        this.maxBlockY = maxBlockY;
        this.minLightSection = minSection - 1;
        this.maxLightSection = maxSection + 1;
        this.storageIndexBySection = storageIndexBySection.clone();
        int maximumStorageIndex = -1;
        for (final int storageIndex : this.storageIndexBySection) {
            if (storageIndex < 0) {
                throw new IllegalArgumentException("Storage section index out of range: " + storageIndex);
            }
            maximumStorageIndex = Math.max(maximumStorageIndex, storageIndex);
        }
        this.sectionByStorageIndex = new int[Math.max(maximumStorageIndex + 1, storageSectionCount)];
        Arrays.fill(this.sectionByStorageIndex, Integer.MIN_VALUE);

        for (int logicalIndex = 0; logicalIndex < totalSections; ++logicalIndex) {
            final int storageIndex = this.storageIndexBySection[logicalIndex];
            if (this.sectionByStorageIndex[storageIndex] != Integer.MIN_VALUE) {
                throw new IllegalArgumentException("Duplicate storage section index: " + storageIndex);
            }
            this.sectionByStorageIndex[storageIndex] = logicalIndex + minSection;
        }

        if (packetBitBySection == null || Arrays.equals(packetBitBySection, this.storageIndexBySection)) {
            this.packetBitBySection = null;
        } else {
            if (packetBitBySection.length != totalSections) {
                throw new IllegalArgumentException("Packet mapping length does not match section bounds");
            }
            // Masks translate through int bits on both sides.
            if (maximumStorageIndex >= Integer.SIZE) {
                throw new IllegalArgumentException("Storage section index out of range: " + maximumStorageIndex);
            }
            int seen = 0;
            for (final int bit : packetBitBySection) {
                if (bit < 0 || bit >= Integer.SIZE) {
                    throw new IllegalArgumentException("Packet section bit out of range: " + bit);
                }
                if ((seen & (1 << bit)) != 0) {
                    throw new IllegalArgumentException("Duplicate packet section bit: " + bit);
                }
                seen |= 1 << bit;
            }
            this.packetBitBySection = packetBitBySection.clone();
        }
    }

    /**
     * Create a context whose physical array is ordered from {@code minSection}
     * through {@code maxSection}.
     */
    public static WorldHeightContext contiguous(final int minSection, final int maxSection) {
        return contiguous(minSection, maxSection, (maxSection << 4) | 15);
    }

    /** Vanilla-order storage starting at Y=0. World.getHeight() is an exclusive ceiling. */
    public static WorldHeightContext zeroBased(final int height) {
        if (height <= 0)
            throw new IllegalArgumentException("World height must be positive: " + height);
        return height == 256 ? VANILLA : contiguous(0, (height - 1) >> 4, height - 1);
    }

    private static WorldHeightContext contiguous(final int minSection, final int maxSection, final int maxBlockY) {
        if (minSection > maxSection) {
            throw new IllegalArgumentException("Minimum section exceeds maximum section");
        }
        final int[] mapping = new int[maxSection - minSection + 1];
        for (int i = 0; i < mapping.length; ++i) {
            mapping[i] = i;
        }
        return new WorldHeightContext(minSection, maxSection, mapping, maxBlockY);
    }

    /**
     * Create a context with an explicit physical storage index for every
     * ascending logical section.
     */
    public static WorldHeightContext mapped(final int minSection, final int maxSection,
        final int[] storageIndexBySection) {
        return new WorldHeightContext(minSection, maxSection, storageIndexBySection, (maxSection << 4) | 15);
    }

    /**
     * Like {@link #mapped(int, int, int[])}, with the chunk-packet bit of every
     * ascending section. Null, or bits equal to the storage indices, means
     * packets select sections by storage index.
     */
    public static WorldHeightContext mapped(final int minSection, final int maxSection,
        final int[] storageIndexBySection, final int[] packetBitBySection) {
        return new WorldHeightContext(minSection, maxSection, storageIndexBySection, (maxSection << 4) | 15, 0,
            packetBitBySection);
    }

    /** Ascending world sections within a shared physical storage range. */
    public static WorldHeightContext withinStorageRange(final int minSection, final int maxSection,
        final int storageMinSection, final int storageMaxSection) {
        if (minSection > maxSection || minSection < storageMinSection || maxSection > storageMaxSection) {
            throw new IllegalArgumentException("World section bounds exceed chunk storage");
        }
        if (minSection == 0 && maxSection == 15 && storageMinSection == 0 && storageMaxSection == 15) {
            return VANILLA;
        }
        final int[] mapping = new int[maxSection - minSection + 1];
        for (int i = 0; i < mapping.length; ++i) {
            mapping[i] = minSection - storageMinSection + i;
        }
        return new WorldHeightContext(minSection, maxSection, mapping, (maxSection << 4) | 15,
            storageMaxSection - storageMinSection + 1, null);
    }

    public int getMinSection() {
        return this.minSection;
    }

    public int getMaxSection() {
        return this.maxSection;
    }

    public int getMinLightSection() {
        return this.minLightSection;
    }

    public int getMaxLightSection() {
        return this.maxLightSection;
    }

    public int getTotalSections() {
        return this.maxSection - this.minSection + 1;
    }

    public int getTotalLightSections() {
        return this.maxLightSection - this.minLightSection + 1;
    }

    /**
     * Bit mask selecting every physical {@code Chunk.storageArrays} slot.
     *
     * <p>Vanilla uses sixteen storage sections and therefore {@code 0xFFFF}.
     * Height-extension mods can retain unused vanilla slots or append sections
     * in a non-logical order, so the mask must be based on the physical mapping
     * rather than the logical world-height span.
     */
    public int getFullChunkSectionMask() {
        final int storageSectionCount = this.sectionByStorageIndex.length;
        return storageSectionCount >= Integer.SIZE
            ? -1
            : (1 << storageSectionCount) - 1;
    }

    public int getMinBlockY() {
        return this.minSection << 4;
    }

    public int getMaxBlockY() {
        return this.maxBlockY;
    }

    public boolean containsSection(final int sectionY) {
        return sectionY >= this.minSection && sectionY <= this.maxSection;
    }

    public boolean containsBlockY(final int blockY) {
        return blockY >= this.getMinBlockY() && blockY <= this.getMaxBlockY();
    }

    /**
     * Ascending logical-array index for a world section, or {@code -1} when
     * the section is outside the block bounds.
     */
    public int getSectionIndex(final int sectionY) {
        return this.containsSection(sectionY) ? sectionY - this.minSection : -1;
    }

    /**
     * Ascending Pulsar light-array index for a world section, including the
     * one-section boundary on either side, or {@code -1} when out of range.
     */
    public int getLightSectionIndex(final int sectionY) {
        return sectionY >= this.minLightSection && sectionY <= this.maxLightSection
            ? sectionY - this.minLightSection
            : -1;
    }

    /**
     * Physical {@code Chunk.storageArrays} index for a world section, or
     * {@code -1} when the section is outside the block bounds.
     */
    public int getStorageIndex(final int sectionY) {
        final int logicalIndex = this.getSectionIndex(sectionY);
        return logicalIndex < 0 ? -1 : this.storageIndexBySection[logicalIndex];
    }

    /**
     * World section represented by a physical chunk-storage index, or
     * {@link Integer#MIN_VALUE} when the index is outside this context.
     */
    public int getSectionForStorageIndex(final int storageIndex) {
        return storageIndex >= 0 && storageIndex < this.sectionByStorageIndex.length
            ? this.sectionByStorageIndex[storageIndex]
            : Integer.MIN_VALUE;
    }

    /**
     * Bit of a world section in chunk-packet section masks, or {@code -1}
     * outside the block bounds. Equals {@link #getStorageIndex(int)} unless the
     * height mod sends sections in another order than it stores them.
     */
    public int getPacketBit(final int sectionY) {
        final int logicalIndex = this.getSectionIndex(sectionY);
        if (logicalIndex < 0)
            return -1;
        return this.packetBitBySection == null
            ? this.storageIndexBySection[logicalIndex]
            : this.packetBitBySection[logicalIndex];
    }

    /** Whether a chunk-packet mask selects a world section. */
    public boolean packetIncludes(final int packetMask, final int sectionY) {
        final int bit = this.getPacketBit(sectionY);
        return bit >= 0 && bit < Integer.SIZE && (packetMask & (1 << bit)) != 0;
    }

    /** Storage slots of the sections a chunk-packet mask selects. {@code -1} stays {@code -1}. */
    public int packetMaskToStorageMask(final int packetMask) {
        return this.packetBitBySection == null || packetMask == -1
            ? packetMask
            : remapMask(packetMask, this.packetBitBySection, this.storageIndexBySection);
    }

    /** Chunk-packet bits of the sections a storage-slot mask selects. {@code -1} stays {@code -1}. */
    public int storageMaskToPacketMask(final int storageMask) {
        return this.packetBitBySection == null || storageMask == -1
            ? storageMask
            : remapMask(storageMask, this.storageIndexBySection, this.packetBitBySection);
    }

    private static int remapMask(final int mask, final int[] fromBits, final int[] toBits) {
        int mapped = 0;
        int known = 0;
        for (int i = 0; i < fromBits.length; ++i) {
            final int from = 1 << fromBits[i];
            known |= from;
            if ((mask & from) != 0)
                mapped |= 1 << toBits[i];
        }
        // Both sides number the same sections 0..n-1, so a bit beyond them
        // (such as the marker that keeps a one-section refresh partial) maps to itself.
        return mapped | (mask & ~known);
    }

}
