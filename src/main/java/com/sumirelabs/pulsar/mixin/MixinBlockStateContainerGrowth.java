/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.sumirelabs.pulsar.light.PaletteGrowth;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.IBlockStatePalette;

/** Grows a section's palette off to the side, so lighting workers never read a half-copied section. */
@Mixin(BlockStateContainer.class)
public abstract class MixinBlockStateContainerGrowth {

    @Shadow
    @Final private static IBlockStatePalette REGISTRY_BASED_PALETTE;
    @Shadow protected BitArray storage;
    @Shadow protected IBlockStatePalette palette;
    @Shadow private int bits;

    @Inject(method = "onResize", at = @At("HEAD"), cancellable = true, require = 0)
    private void pulsar$growBeforePublishing(int requestedBits, IBlockState state,
        CallbackInfoReturnable<Integer> cir) {
        // A modded subclass may keep states elsewhere; the registry palette never grows.
        if (((Object) this).getClass() != BlockStateContainer.class || requestedBits == this.bits
            || this.palette == REGISTRY_BASED_PALETTE)
            return;
        PaletteGrowth grown = PaletteGrowth.of(this.palette, this.storage, requestedBits,
            this, REGISTRY_BASED_PALETTE);
        this.bits = grown.bits();
        this.palette = grown.palette();
        this.storage = grown.storage();
        cir.setReturnValue(grown.palette().idFor(state));
    }

}
