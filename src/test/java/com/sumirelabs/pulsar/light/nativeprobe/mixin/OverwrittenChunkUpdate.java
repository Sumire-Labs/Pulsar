/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sumirelabs.pulsar.light.nativeprobe.PacketLightProbe;

import net.minecraft.network.Packet;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.world.chunk.Chunk;

@Mixin(PlayerChunkMapEntry.class)
public abstract class OverwrittenChunkUpdate {

    @Shadow private Chunk chunk;
    @Shadow
    public abstract void sendPacket(Packet<?> packet);

    /** @author Pulsar @reason Simulate a height mod replacing the vanilla update body. */
    @Overwrite
    public void update() {
        this.sendPacket(new SPacketChunkData(this.chunk, 0xffff));
    }

    @Inject(method = "sendPacket", at = @At("TAIL"))
    private void pulsarTest$recordForwardedPacket(Packet<?> packet, CallbackInfo ci) {
        PacketLightProbe.recordForwardedPacket(packet);
    }

}
