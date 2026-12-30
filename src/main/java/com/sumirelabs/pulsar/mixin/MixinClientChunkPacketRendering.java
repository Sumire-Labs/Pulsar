/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.util.WorldUtil;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.world.chunk.Chunk;

@Mixin(NetHandlerPlayClient.class)
public abstract class MixinClientChunkPacketRendering {

    @WrapOperation(method = "handleChunkData", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;markBlockRangeForRenderUpdate(IIIIII)V"), require = 0)
    private void pulsar$markReceivedSections(final WorldClient world, final int x1, final int y1, final int z1,
        final int x2, final int y2, final int z2, final Operation<Void> original, final SPacketChunkData packet) {
        if (packet.isFullChunk() || ((PulsarWorld) world).pulsar$getLightManager() == null) {
            original.call(world, x1, y1, z1, x2, y2, z2);
            return;
        }

        final var height = WorldUtil.getHeightContext(world);
        // The packet's mask holds packet bits, not storage slots.
        final int mask = packet.getExtractedSize();
        int remaining = mask;
        for (int section = height.getMinSection(); section <= height.getMaxSection(); ++section) {
            final int bit = height.getPacketBit(section);
            if (bit >= 0 && bit < Integer.SIZE)
                remaining &= ~(1 << bit);
        }
        // Expanded World Height leaves the mask empty or uses the same bit for every 16th section.
        final Chunk chunk = world.getChunk(packet.getChunkX(), packet.getChunkZ());
        if (remaining != 0 || mask == 0
            || Integer.bitCount(mask) != ((PulsarChunk) chunk).pulsar$getSectionsRead()) {
            original.call(world, x1, y1, z1, x2, y2, z2);
            return;
        }

        // Mark only the runs of sections overwritten by this partial packet.
        // The renderer expands each range by one block for boundary lighting.
        int first = Integer.MIN_VALUE;
        final int end = height.getMaxSection() + 1;
        for (int section = height.getMinSection(); section <= end; ++section) {
            final int bit = height.getPacketBit(section);
            if (bit >= 0 && bit < Integer.SIZE && (mask & (1 << bit)) != 0) {
                if (first == Integer.MIN_VALUE)
                    first = section;
            } else if (first != Integer.MIN_VALUE) {
                original.call(world, x1, first << 4, z1, x2, (section << 4) - 1, z2);
                first = Integer.MIN_VALUE;
            }
        }
    }

}
