/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * Applied only with Depths Update releases before 0.2.0, forks such as Depths
 * Update Lite included, and the Caves &amp; Cliffs API that 0.1.13 bundles
 * ({@code cavesapi}). In extended worlds they answer getLightFor and
 * getLightSubtracted from vanilla section storage at the head of the method,
 * ahead of {@link MixinChunk}'s replacement. Pulsar mirrors its light into that
 * storage, but sections without blocks have none, so light there would read as
 * dark. This wrapper sits outside and answers from Pulsar first.
 *
 * <p>The standalone Caves &amp; Cliffs API ({@code ccapi}) only remaps the
 * section index in the fallback and needs no wrapper.
 */
@Mixin(value = Chunk.class, priority = 1500)
public abstract class MixinChunkHeightModLight {

    @Shadow
    @Final private World world;
    @Unique private WorldHeightContext pulsar$heightModHeight;

    @Unique
    private WorldHeightContext pulsar$heightModHeight() {
        WorldHeightContext height = this.pulsar$heightModHeight;
        if (height == null)
            this.pulsar$heightModHeight = height = WorldUtil.getHeightContext(this.world);
        return height;
    }

    @WrapMethod(method = "getLightFor")
    private int pulsar$getLightFor(final EnumSkyBlock type, final BlockPos pos, final Operation<Integer> original) {
        final PulsarChunk chunk = (PulsarChunk) this;
        if (!chunk.pulsar$isLightUsable())
            return original.call(type, pos);
        final WorldHeightContext height = this.pulsar$heightModHeight();
        if (type == EnumSkyBlock.SKY)
            return this.world.provider.hasSkyLight()
                ? ChunkLightHelper.getSkyLight(height, chunk.pulsar$getSkyNibbles(), pos.getX(), pos.getY(), pos.getZ())
                : 0;
        return ChunkLightHelper.getBlockLight(height, chunk.pulsar$getBlockNibbles(), pos.getX(), pos.getY(), pos.getZ());
    }

    @WrapMethod(method = "getLightSubtracted")
    private int pulsar$getLightSubtracted(final BlockPos pos, final int amount, final Operation<Integer> original) {
        final PulsarChunk chunk = (PulsarChunk) this;
        if (!chunk.pulsar$isLightUsable())
            return original.call(pos, amount);
        final WorldHeightContext height = this.pulsar$heightModHeight();
        final int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        final int sky = (this.world.provider.hasSkyLight()
            ? ChunkLightHelper.getSkyLight(height, chunk.pulsar$getSkyNibbles(), x, y, z)
            : 0) - amount;
        return sky >= 15 ? sky : Math.max(sky, ChunkLightHelper.getBlockLight(height, chunk.pulsar$getBlockNibbles(), x, y, z));
    }

}
