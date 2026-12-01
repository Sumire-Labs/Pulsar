/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.ChunkPacketCoordinates;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.network.Packet;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.world.chunk.Chunk;

/**
 * Gates chunk sending on Pulsar's light state. This is deliberately NOT done
 * by overriding {@code Chunk.isPopulated()}: that method also gates
 * {@code World.setBlockState}'s notifyBlockUpdate, so overriding it
 * suppressed block-change packets and render marks whenever light (or a
 * neighbour's light) wasn't ready.
 *
 * <p>The entry retries every tick, so returning {@code false} only delays
 * the send. Conditions on top of vanilla's own populated check:
 * <ul>
 *   <li>the chunk's initial propagation and own edge reconciliation are
 *       complete ({@code lightReady}), and</li>
 *   <li>the loaded horizontal neighbours have completed their edge checks.
 *       Later arrivals can update already-sent sections with partial packets.</li>
 * </ul>
 */
@Mixin(PlayerChunkMapEntry.class)
public abstract class MixinPlayerChunkMapEntry {

    @Shadow
    @Nullable private Chunk chunk;
    @Shadow private int changes;
    @Shadow private int changedSectionFilter;
    @Shadow private boolean sentToPlayers;
    @Shadow
    public abstract boolean containsPlayer(net.minecraft.entity.player.EntityPlayerMP player);
    @Shadow
    public abstract void sendPacket(net.minecraft.network.Packet<?> packet);

    @Unique private boolean pulsar$sendingChunkUpdate;

    // Height mods can overwrite update(), so wrap the method instead of hooking a call inside its body.
    @WrapMethod(method = "update")
    private void pulsar$updateWithLight(final Operation<Void> original) {
        if (this.chunk != null && this.changes != 0 && this.sentToPlayers) {
            final WorldLightManager manager = ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
            final boolean needsLight = this.changes >= net.minecraftforge.common.ForgeModContainer.clumpingThreshold;
            // Section packets carry light and wait for it. Any update also waits for touching
            // chunks still lighting, so one edit across chunks is not shown chunk by chunk.
            if (manager != null && (needsLight && !manager.canSendUpdatedChunkLight(this.chunk.x, this.chunk.z)
                || manager.shouldGroupChunkPacket(this.chunk.x, this.chunk.z))) {
                manager.deferChunkPacketUpdate(this.chunk, needsLight);
                return; // Keep changes and changedSectionFilter for the manager's retry.
            }
        }
        final boolean wasSendingUpdate = this.pulsar$sendingChunkUpdate;
        this.pulsar$sendingChunkUpdate = true;
        try {
            original.call();
        } finally {
            this.pulsar$sendingChunkUpdate = wasSendingUpdate;
        }
    }

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void pulsar$preserveEntitiesOnSectionRefresh(final Packet<?> packet, final CallbackInfo ci) {
        if (!this.pulsar$sendingChunkUpdate || this.chunk == null
            || !(packet instanceof ChunkPacketCoordinates metadata) || !metadata.pulsar$fullChunk())
            return;
        final WorldLightManager manager = ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
        if (manager == null)
            return;
        this.pulsar$sendingChunkUpdate = false;
        try {
            manager.sendChunkLightRefresh((PlayerChunkMapEntry) (Object) this, this.chunk, this.changedSectionFilter);
        } finally {
            this.pulsar$sendingChunkUpdate = true;
        }
        ci.cancel();
    }

    @Inject(method = "sendToPlayers", at = @At("HEAD"), cancellable = true, require = 0)
    private void pulsar$gateSendOnLight(final CallbackInfoReturnable<Boolean> cir) {
        if (this.sentToPlayers || PulsarConfig.features.sendChunksWithoutLight) {
            return;
        }
        final Chunk c = this.chunk;
        if (c == null) {
            return; // vanilla returns false itself
        }
        final WorldLightManager mgr = ((PulsarWorld) c.getWorld()).pulsar$getLightManager();
        if (!((PulsarChunk) c).pulsar$isLightReady() || mgr != null
            && (!mgr.areNeighboursLightReady(c.x, c.z) || !mgr.canSendUpdatedChunkLight(c.x, c.z))) {
            if (mgr != null)
                mgr.deferInitialChunkSend((PlayerChunkMapEntry) (Object) this, c);
            cir.setReturnValue(false);
        }
    }

    @Redirect(method = "addPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/management/PlayerChunkMapEntry;sendToPlayer(Lnet/minecraft/entity/player/EntityPlayerMP;)V"))
    private void pulsar$waitBeforeSendingToWatcher(final PlayerChunkMapEntry entry,
        final net.minecraft.entity.player.EntityPlayerMP player) {
        final WorldLightManager mgr = this.chunk == null
            ? null
            : ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
        if (!PulsarConfig.features.sendChunksWithoutLight && mgr != null
            && !mgr.canSendUpdatedChunkLight(this.chunk.x, this.chunk.z)) {
            mgr.deferChunkWatch((PlayerChunkMapEntry) (Object) this, this.chunk, player);
        } else
            entry.sendToPlayer(player);
    }

    @Redirect(method = {"addPlayer",
        "removePlayer"}, at = @At(value = "INVOKE", target = "Lnet/minecraftforge/fml/common/eventhandler/EventBus;post(Lnet/minecraftforge/fml/common/eventhandler/Event;)Z", remap = false))
    private boolean pulsar$orderWatchEvent(final net.minecraftforge.fml.common.eventhandler.EventBus bus,
        final net.minecraftforge.fml.common.eventhandler.Event event) {
        final WorldLightManager mgr = this.chunk == null
            ? null
            : ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
        if (event instanceof net.minecraftforge.event.world.ChunkWatchEvent watch && mgr != null
            && mgr.isPendingChunkWatch((PlayerChunkMapEntry) (Object) this, watch.getPlayer()))
            return false;
        return bus.post(event);
    }

    @Redirect(method = "sendPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/NetHandlerPlayServer;sendPacket(Lnet/minecraft/network/Packet;)V"))
    private void pulsar$waitBeforeBroadcastingToWatcher(final net.minecraft.network.NetHandlerPlayServer connection,
        final net.minecraft.network.Packet<?> packet) {
        final WorldLightManager mgr = this.chunk == null
            ? null
            : ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
        if (mgr == null || !mgr.isPendingChunkWatch((PlayerChunkMapEntry) (Object) this, connection.player)) {
            connection.sendPacket(packet);
        }
    }

    @Inject(method = "removePlayer", at = @At("RETURN"))
    private void pulsar$cancelWaitingWatcher(final net.minecraft.entity.player.EntityPlayerMP player,
        final CallbackInfo ci) {
        if (this.chunk == null)
            return;
        final WorldLightManager mgr = ((PulsarWorld) this.chunk.getWorld()).pulsar$getLightManager();
        if (mgr != null)
            mgr.cancelDeferredChunkWatch((PlayerChunkMapEntry) (Object) this, player);
    }

}
