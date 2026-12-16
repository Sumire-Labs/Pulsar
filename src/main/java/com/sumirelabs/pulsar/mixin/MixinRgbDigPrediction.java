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

import com.sumirelabs.pulsar.rgb.RgbClient;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.util.math.BlockPos;

/** The client removes a block it breaks at once, but its light comes from the server some ticks later. */
@Mixin(PlayerControllerMP.class)
public abstract class MixinRgbDigPrediction {

    @Shadow
    @Final private Minecraft mc;

    @Inject(method = "onPlayerDestroyBlock", at = @At("RETURN"))
    private void pulsar$lightOpenedCell(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && this.mc.world != null)
            RgbClient.predictOpened(this.mc.world, pos);
    }

}
