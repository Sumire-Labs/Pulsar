/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sumirelabs.pulsar.rgb.RgbFrameTints;

import net.minecraft.client.renderer.EntityRenderer;

@Mixin(EntityRenderer.class)
public abstract class MixinRgbFrame {

    @Inject(method = "updateCameraAndRender", at = @At("HEAD"))
    private void pulsar$beginFrame(float partial, long nanoTime, CallbackInfo ci) {
        RgbFrameTints.beginFrame();
    }

}
