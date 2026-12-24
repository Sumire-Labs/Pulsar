/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.sumirelabs.pulsar.light.ContextualLightPalette;
import com.sumirelabs.pulsar.light.ContextualLightPaletteChecks;
import com.sumirelabs.pulsar.light.StoredBlockStates;

import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.IBlockStatePalette;

@Mixin(BlockStateContainer.class)
public abstract class MixinBlockStateContainerSamples implements ContextualLightPalette, StoredBlockStates {

    @Shadow protected IBlockStatePalette palette;
    @Shadow protected BitArray storage;

    @Override
    public int pulsar$lightPaletteFlags() {
        // A modded subclass can store states outside the inherited palette.
        if (((Object) this).getClass() != BlockStateContainer.class) {
            return ContextualLightPalette.CONSERVATIVE_FLAGS;
        }
        return ContextualLightPaletteChecks.flags(this.palette);
    }

    @Override
    public long[] pulsar$words() {
        return ((Object) this).getClass() == BlockStateContainer.class ? this.storage.getBackingLongArray() : null;
    }

    @Override
    public Object pulsar$palette() {
        return this.palette;
    }

}
