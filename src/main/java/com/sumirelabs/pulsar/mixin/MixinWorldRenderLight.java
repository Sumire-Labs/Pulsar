/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import com.sumirelabs.pulsar.api.FaceLightInfo;
import com.sumirelabs.pulsar.api.RawLightAccess;
import com.sumirelabs.pulsar.dynamic.DynamicLightWorld;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * Routes the client-side neighbour-brightness lookup on {@link World}
 * through the facing-aware path ({@code MixinBlockFaceLight}).
 */
@Mixin(World.class)
public abstract class MixinWorldRenderLight implements RawLightAccess, DynamicLightWorld {

    @Unique private volatile boolean pulsar$receivedDynamicLight;

    public boolean pulsar$hasReceivedDynamicLight() {
        return pulsar$receivedDynamicLight;
    }
    public void pulsar$markDynamicLightReceived() {
        pulsar$receivedDynamicLight = true;
    }

    @Shadow
    public abstract int getLightFor(EnumSkyBlock lightType, BlockPos pos);

    @Shadow
    public abstract IBlockState getBlockState(BlockPos pos);

    /**
     * @reason Facing-aware neighbour brightness (MC-92 family): only the
     * faces a block declares open contribute, instead of vanilla's max over
     * all five up/horizontal neighbours. Bounds/nether guards live in
     * {@code getLightFor}, which the raw path delegates to.
     * @author Sumire Labs
     */
    @Overwrite
    @SideOnly(Side.CLIENT)
    public int getLightFromNeighborsFor(final EnumSkyBlock lightType, final BlockPos pos) {
        return ((FaceLightInfo) this.getBlockState(pos)).pulsar$getLightFor((World) (Object) this, lightType, pos);
    }

    @Override
    public int pulsar$getRawLight(final EnumSkyBlock lightType, final BlockPos pos) {
        int value = this.getLightFor(lightType, pos);
        return lightType == EnumSkyBlock.BLOCK
            ? Math.max(value,
                com.sumirelabs.pulsar.dynamic.DynamicLightClient.light((World) (Object) this, pos.getX(), pos.getY(),
                    pos.getZ()))
            : value;
    }

}
