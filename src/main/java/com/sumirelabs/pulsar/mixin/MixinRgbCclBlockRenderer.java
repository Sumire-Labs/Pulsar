/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.sumirelabs.pulsar.rgb.RgbBlockTint;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;

/**
 * CodeChickenLib replaces Minecraft's dispatcher with a subclass whose {@code renderBlock} override sends
 * {@code ICCBlockRenderer} blocks (GregTech machines, pipes, cables, covers) straight to its registry without calling
 * super, so the vanilla dispatcher hook never sees them. Other blocks still reach the vanilla dispatcher through
 * {@code parentDispatcher}, so only the registry call is wrapped here.
 */
@Pseudo
@Mixin(targets = "codechicken.lib.render.block.CCBlockRendererDispatcher", remap = false)
public abstract class MixinRgbCclBlockRenderer {

    @WrapOperation(method = {"renderBlock",
        "func_175018_a"}, at = @At(value = "INVOKE", target = "Lcodechicken/lib/render/block/BlockRenderingRegistry;renderBlock(Lnet/minecraft/world/IBlockAccess;"
            + "Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;"
            + "Lnet/minecraft/client/renderer/BufferBuilder;)Z", remap = false), require = 0, remap = false)
    private boolean pulsar$cclTerrainDraw(IBlockAccess world, BlockPos pos, IBlockState state, BufferBuilder buffer,
        Operation<Boolean> original) {
        return RgbBlockTint.render(buffer, () -> original.call(world, pos, state, buffer));
    }

}
