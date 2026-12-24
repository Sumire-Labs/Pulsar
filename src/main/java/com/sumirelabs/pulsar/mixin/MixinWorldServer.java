/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.BlockEventData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;

@Mixin(WorldServer.class)
public abstract class MixinWorldServer {

    /**
     * Pulsar already queues initial lighting and actual block/fluid changes.
     * Vanilla's random repair probe runs immediately before chunk sending;
     * with Fluidlogged it creates contextual samples which cannot be published
     * until tick end, starving initial packets on every tick. Keep vanilla's
     * random selection but skip the redundant lighting request.
     */
    @Redirect(method = "playerCheckLight", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;checkLight(Lnet/minecraft/util/math/BlockPos;)Z"))
    private boolean pulsar$skipRandomLightRepair(final WorldServer world, final BlockPos pos) {
        final WorldLightManager mgr = ((PulsarWorld) world).pulsar$getLightManager();
        return mgr != null || world.checkLight(pos);
    }

    /**
     * Vanilla sends a tick's block changes before its block events. Changes that wait for light would arrive after
     * them, and a client runs an event on the block it has: a machine that announces its new state would do so to
     * the blocks it was built from. Send such an event right after the changes instead.
     */
    @WrapOperation(method = "sendQueuedBlockEvents", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;fireBlockEvent(Lnet/minecraft/block/BlockEventData;)Z"))
    private boolean pulsar$sendEventAfterBlockChanges(final WorldServer world, final BlockEventData event,
        final Operation<Boolean> original) {
        final WorldLightManager mgr = ((PulsarWorld) world).pulsar$getLightManager();
        if (mgr == null || !mgr.holdsBlockChanges(event.getPosition()))
            return original.call(world, event);
        final IBlockState before = world.getBlockState(event.getPosition());
        if (!original.call(world, event))
            return false;
        // An event that changes its own block, as a piston's does, repeats the change on the client. It must run
        // there before the changes it made here arrive.
        if (world.getBlockState(event.getPosition()) != before)
            return true;
        mgr.holdBlockEvent(event);
        return false;
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void pulsar$tickLightManager(final CallbackInfo ci) {
        final WorldLightManager mgr = ((PulsarWorld) (Object) this).pulsar$getLightManager();
        if (mgr != null) {
            mgr.processDeferredChunkUpdates();
        }
    }

}
