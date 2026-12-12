/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.sumirelabs.pulsar.dynamic.CreeperFuse;

import net.minecraft.entity.monster.EntityCreeper;

@Mixin(EntityCreeper.class)
public interface MixinCreeperFuse extends CreeperFuse {

    @Override
    @Accessor("timeSinceIgnited")
    int pulsar$timeSinceIgnited();
    @Override
    @Accessor("fuseTime")
    int pulsar$fuseTime();

}
