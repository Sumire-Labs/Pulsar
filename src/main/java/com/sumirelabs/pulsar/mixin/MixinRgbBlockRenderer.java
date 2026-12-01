/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sumirelabs.pulsar.rgb.RgbBlockTint;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;

@Mixin(BlockRendererDispatcher.class)
public abstract class MixinRgbBlockRenderer {

    @WrapMethod(method = "renderBlock")
    private boolean pulsar$terrainDraw(IBlockState state, BlockPos pos, IBlockAccess world, BufferBuilder buffer,
        Operation<Boolean> original) {
        return RgbBlockTint.render(buffer, () -> original.call(state, pos, world, buffer));
    }

}
