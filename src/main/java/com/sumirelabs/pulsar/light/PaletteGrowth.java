/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.BitArray;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.chunk.BlockStatePaletteHashMap;
import net.minecraft.world.chunk.BlockStatePaletteLinear;
import net.minecraft.world.chunk.IBlockStatePalette;

/**
 * A grown copy of a section's palette and storage, complete before anyone can see it.
 * <p>
 * Vanilla grows in place: it installs an empty storage, in which every cell reads as air, and then copies
 * the 4096 cells one by one. Lighting workers read block states without a lock, so a task running during
 * that copy saw air where there was stone and wrote light into solid blocks that nothing removed later.
 * <p>
 * The old palette's entries keep their ids where the new palette allows it, so a reader that pairs the old
 * palette with the new storage, or the reverse, between the two field writes still reads the right state.
 */
public record PaletteGrowth(int bits, IBlockStatePalette palette, BitArray storage) {

    // The resizer interface is package-private, so the public palette constructors cannot be named here.
    private static final java.lang.reflect.Constructor<?> LINEAR, HASHED;

    static {
        try {
            Class<?> resizer = Class.forName("net.minecraft.world.chunk.IBlockStatePaletteResizer");
            LINEAR = BlockStatePaletteLinear.class.getConstructor(int.class, resizer);
            HASHED = BlockStatePaletteHashMap.class.getConstructor(int.class, resizer);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Capacity to request for a hash palette of {@code states} entries. Vanilla asks for exactly
     * {@code states}, which makes the id table rehash in place, emptying it first, when the last
     * id is handed out. The extra room keeps it still until the container grows the palette.
     */
    public static int hashPaletteCapacity(int states) {
        return states + 4;
    }

    /**  resizer the container that owns the palette, which grows it again when it fills up */
    public static PaletteGrowth of(IBlockStatePalette oldPalette, BitArray oldStorage, int requestedBits,
        Object resizer, IBlockStatePalette registryPalette) {
        int bits;
        IBlockStatePalette palette;
        if (requestedBits <= 4) {
            bits = 4;
            palette = create(LINEAR, bits, resizer);
        } else if (requestedBits <= 8) {
            bits = requestedBits;
            palette = create(HASHED, bits, resizer);
        } else {
            bits = MathHelper.log2DeBruijn(Block.BLOCK_STATE_IDS.size());
            palette = registryPalette;
        }
        palette.idFor(Blocks.AIR.getDefaultState());
        if (palette != registryPalette)
            for (int id = 0; id < 1 << bits; id++) {
                IBlockState state = oldPalette.getBlockState(id);
                // Ids are dense from zero; stop rather than reorder if this palette is not.
                if (state == null || palette.idFor(state) != id)
                    break;
            }
        BitArray storage = new BitArray(bits, oldStorage.size());
        for (int i = 0; i < oldStorage.size(); i++) {
            IBlockState state = oldPalette.getBlockState(oldStorage.getAt(i));
            if (state != null)
                storage.setAt(i, palette.idFor(state));
        }
        return new PaletteGrowth(bits, palette, storage);
    }

    private static IBlockStatePalette create(java.lang.reflect.Constructor<?> constructor, int bits, Object resizer) {
        try {
            return (IBlockStatePalette) constructor.newInstance(bits, resizer);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

}
