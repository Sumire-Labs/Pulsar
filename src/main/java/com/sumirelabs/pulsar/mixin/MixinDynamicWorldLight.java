package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.sumirelabs.pulsar.dynamic.DynamicLights;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;

/**
 * Gameplay overlay at query boundaries only; propagation and persistence keep their raw data.
 *
 * <p>These are per-block light queries (spawning, crops, mob AI). {@code @ModifyReturnValue} passes the value
 * through without the {@code CallbackInfoReturnable} a cancellable inject allocates on every call.
 */
@Mixin(World.class)
public abstract class MixinDynamicWorldLight {

    @ModifyReturnValue(method = "getLightFor", at = @At("RETURN"))
    private int pulsar$dynamicBlockLight(int original, EnumSkyBlock type, BlockPos pos) {
        return type == EnumSkyBlock.BLOCK ? this.pulsar$withDynamicLight(original, pos) : original;
    }

    @ModifyReturnValue(method = "getLight(Lnet/minecraft/util/math/BlockPos;Z)I", at = @At("RETURN"))
    private int pulsar$dynamicCombinedLight(int original, BlockPos pos, boolean checkNeighbors) {
        return this.pulsar$withDynamicLight(original, pos);
    }

    @ModifyReturnValue(method = "getLightFromNeighbors", at = @At("RETURN"))
    private int pulsar$dynamicNeighborLight(int original, BlockPos pos) {
        return this.pulsar$withDynamicLight(original, pos);
    }

    @Unique
    private int pulsar$withDynamicLight(int original, BlockPos pos) {
        // Already full, or no gameplay field can exist: skip the per-world lookup.
        if (original >= 15 || !DynamicLights.hasGameplayLight())
            return original;
        return Math.max(original,
            DynamicLights.gameplay((World) (Object) this, pos.getX(), pos.getY(), pos.getZ()));
    }

}
