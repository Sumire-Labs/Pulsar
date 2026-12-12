/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.sumirelabs.pulsar.compat.ThaumcraftCrystalLighting;

/** Supplies real block light through the same Forge emission method used by other light sources. */
@Pseudo
@Mixin(targets = "thaumcraft.common.blocks.world.ore.BlockCrystal", remap = false)
public abstract class MixinThaumcraftCrystalLight {

    // Forge-added method: the name and descriptor are identical in MCP and SRG.
    // Rendering and light sampling call this per crystal; pass the value through without a callback object.
    @ModifyReturnValue(method = "getLightValue(Lnet/minecraft/block/state/IBlockState;"
        + "Lnet/minecraft/world/IBlockAccess;Lnet/minecraft/util/math/BlockPos;)I", at = @At("RETURN"), remap = false, require = 1)
    private int pulsar$crystalEmission(final int original) {
        return ThaumcraftCrystalLighting.emission(original);
    }

}
