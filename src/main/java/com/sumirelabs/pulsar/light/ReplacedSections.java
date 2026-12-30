/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.Arrays;
import java.util.BitSet;

import javax.annotation.Nullable;

import com.sumirelabs.pulsar.util.ByteArrays;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * The sections that a packet replaces in a loaded client chunk, with the light they had. The rest of the chunk and its
 * neighbours were lit with that light.
 *
 * <p>Each section is added when the packet gets to it. The packet's mask is not used, because a height mod can send its
 * own masks elsewhere: Expanded World Height puts them in front of the section data and leaves the mask empty.
 */
public final class ReplacedSections {

    private final WorldHeightContext height;
    private final ExtendedBlockStorage[] storage;
    @Nullable private final SWMRNibbleArray[] block;
    @Nullable private final SWMRNibbleArray[] sky;
    /** By index in the light arrays, as are the block light arrays below. */
    private final BitSet replaced = new BitSet();
    private final byte[][] oldBlockLight;

    /** The light that the client takes from the server without a check is null. */
    public ReplacedSections(final WorldHeightContext height, final ExtendedBlockStorage[] storage,
        @Nullable final SWMRNibbleArray[] block, @Nullable final SWMRNibbleArray[] sky) {
        this.height = height;
        this.storage = storage;
        this.block = block;
        this.sky = sky;
        this.oldBlockLight = new byte[height.getTotalLightSections()][];
    }

    /** Call this before the new data goes into the section. */
    public void add(final ExtendedBlockStorage section) {
        final int sectionY = this.height.getSectionForStorageIndex(Arrays.asList(this.storage).indexOf(section));
        if (!this.height.containsSection(sectionY))
            return;
        final int index = this.height.getLightSectionIndex(sectionY);
        this.replaced.set(index);
        if (this.block != null) {
            final byte[] light = this.block[index] == null ? null : this.block[index].getVisibleData();
            this.oldBlockLight[index] = light == null ? null : light.clone();
        }
        // An unset section shows the light of the one above it, which is about to change.
        if (this.sky != null && this.height.containsSection(sectionY - 1) && !this.replaced.get(index - 1))
            ChunkLightHelper.keepShownSky(this.height, this.sky, this.storage, sectionY - 1);
    }

    public boolean isEmpty() {
        return this.replaced.isEmpty();
    }

    public boolean contains(final int sectionY) {
        return this.replaced.get(this.height.getLightSectionIndex(sectionY));
    }

    /** By index in the light arrays, or null if the client takes the block light without a check. */
    @Nullable
    public BitSet blockSections() {
        return this.block == null ? null : this.replaced;
    }

    /** Heights above the world's bottom of the cell layers where replaced and other sections meet. */
    @Nullable
    public BitSet skyLayers() {
        if (this.sky == null)
            return null;
        final BitSet layers = new BitSet();
        for (int y = this.height.getMinSection(); y < this.height.getMaxSection(); ++y) {
            if (this.contains(y) == this.contains(y + 1))
                continue;
            final int top = (y - this.height.getMinSection()) << 4 | 15;
            layers.set(top, top + 2);
        }
        return layers;
    }

    /** Old and new block light of the cells on the faces of the replaced sections, or null if none changed. */
    @Nullable
    public Int2IntOpenHashMap blockLightChanges() {
        if (this.block == null)
            return null;
        Int2IntOpenHashMap changes = null;
        for (int i = this.replaced.nextSetBit(0); i >= 0; i = this.replaced.nextSetBit(i + 1)) {
            final byte[] before = this.oldBlockLight[i];
            final byte[] current = this.block[i] == null ? null : this.block[i].getVisibleData();
            if (ByteArrays.equals(before, current))
                continue;
            final int y = ((this.height.getMinLightSection() + i) << 4) << 8;
            for (int row = 0; row < 256; ++row) {
                final int z = row & 15, localY = row >> 4;
                final int stride = z == 0 || z == 15 || localY == 0 || localY == 15 ? 1 : 15;
                final int start = row << 4;
                for (int cell = start; cell <= start + 15; cell += stride) {
                    int shift = (cell & 1) << 2;
                    int oldLevel = before == null ? 0 : (before[cell >> 1] >>> shift) & 15;
                    int newLevel = current == null ? 0 : (current[cell >> 1] >>> shift) & 15;
                    if (oldLevel == newLevel)
                        continue;
                    if (changes == null)
                        changes = new Int2IntOpenHashMap();
                    changes.put(y | cell, oldLevel << 4 | newLevel);
                }
            }
        }
        return changes;
    }

}
