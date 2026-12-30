/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.sumirelabs.pulsar.light.nativeprobe.PacketLightProbe;

import net.minecraft.world.chunk.Chunk;

/** Simulates a height mod that names the sections of a packet in its data. The packet's own mask does not. */
@Mixin(Chunk.class)
public abstract class SectionsInData {

    @Definition(id = "mask", local = @Local(type = int.class, argsOnly = true))
    @Expression("mask")
    @ModifyExpressionValue(method = "read", at = @At("MIXINEXTRAS:EXPRESSION"))
    private int pulsarTest$sectionsInData(int mask) {
        return PacketLightProbe.sectionsInData;
    }

}
