/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import net.minecraft.world.chunk.BlockStatePaletteHashMap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.sumirelabs.pulsar.light.PaletteGrowth;

/** Sizes the hash palette's id table so it never rehashes in place under a lighting worker. */
@Mixin(BlockStatePaletteHashMap.class)
public abstract class MixinBlockStatePaletteHashMapCapacity {

    @ModifyArg(method = "<init>",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/util/IntIdentityHashBiMap;<init>(I)V"),
        require = 0)
    private static int pulsar$reserveEveryId(int states) {
        return PaletteGrowth.hashPaletteCapacity(states);
    }

}
