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
import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.LightInfo;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.util.WorldUtil;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * Keeps Pulsar and vanilla nibble storage aligned when setBlockState creates a
 * previously absent chunk section. The priority keeps the wrapper outside
 * other mods' replacements of setBlockState.
 */
@Mixin(value = Chunk.class, priority = 1500)
public abstract class MixinChunkSectionChanges {

    @Shadow
    @Final public int x;
    @Shadow
    @Final public int z;
    @Shadow
    @Final private World world;
    @Unique private WorldHeightContext pulsar$sectionHeightContext;

    @Shadow
    public abstract ExtendedBlockStorage[] getBlockStorageArray();

    @Unique
    private WorldHeightContext pulsar$getSectionHeightContext() {
        if (this.pulsar$sectionHeightContext == null) {
            this.pulsar$sectionHeightContext = WorldUtil.getHeightContext(this.world);
        }
        return this.pulsar$sectionHeightContext;
    }

    /**
     * Wraps the whole method, so the bookkeeping also follows a height mod
     * that replaces setBlockState for extended worlds (Caves &amp; Cliffs API
     * cancels it at its head there).
     */
    @WrapMethod(method = "setBlockState", require = 0)
    private IBlockState pulsar$setBlockState(final BlockPos pos, final IBlockState state,
        final Operation<IBlockState> original) {
        final ExtendedBlockStorage[] storage = this.getBlockStorageArray();
        final int storageIndex = this.pulsar$getSectionHeightContext().getStorageIndex(pos.getY() >> 4);
        final boolean sectionWasEmpty = storageIndex >= 0 && storageIndex < storage.length
            && storage[storageIndex] == Chunk.NULL_BLOCK_STORAGE;
        final IBlockState previousState = original.call(pos, state);
        if (previousState != null)
            this.pulsar$afterSetBlockState(pos, state, previousState, sectionWasEmpty);
        return previousState;
    }

    @Unique
    private void pulsar$afterSetBlockState(final BlockPos pos, final IBlockState state,
        final IBlockState previousState, final boolean sectionWasEmpty) {
        final WorldLightManager manager = ((PulsarWorld) this.world).pulsar$getLightManager();
        // checkLight may be skipped when static opacity/emission is unchanged.
        // Still invalidate position-dependent values, after the state was set.
        if (!this.world.isRemote && manager != null) {
            manager.contextualLight().requestBlockChange(previousState, state,
                pos.getX(), pos.getY(), pos.getZ());
        }

        if (sectionWasEmpty) {
            final WorldHeightContext heightContext = this.pulsar$getSectionHeightContext();
            final int sectionY = pos.getY() >> 4;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            final ExtendedBlockStorage[] storage = this.getBlockStorageArray();
            final ExtendedBlockStorage section = storageIndex >= 0 && storageIndex < storage.length
                ? storage[storageIndex]
                : Chunk.NULL_BLOCK_STORAGE;
            if (section != Chunk.NULL_BLOCK_STORAGE) {
                final PulsarChunk pulsarChunk = (PulsarChunk) (Object) this;
                ChunkLightHelper.fillVanillaFromEngine(
                    heightContext, pulsarChunk.pulsar$getSkyNibbles(), pulsarChunk.pulsar$getBlockNibbles(),
                    section, sectionY, this.world.provider.hasSkyLight());

                if (this.world.isRemote) {
                    this.pulsar$rewrapClientNibbles(pulsarChunk, section, sectionY);
                }

                if (manager != null) {
                    manager.queueSectionChange(this.x, sectionY, this.z, false);
                }
            }
        }

        if (manager != null && (!this.world.isRemote
            || ((PulsarChunk) (Object) this).pulsar$isLightReady())
            && (LightInfo.requiresBlockChange(previousState, state)
                || (com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()
                    && pulsar$rgbChanged(previousState, state)))) {
            // New-section initialization above must enter the queues first,
            // so the recheck sees the materialized nibble.
            // Server sampling was already requested above; enqueue only the lanes.
            manager.queueSampledBlockChange(pos.getX(), pos.getY(), pos.getZ());
            // checkLight stays silent when only the faces that let light pass changed.
            if (this.world.isRemote)
                Pulsar.proxy.clientLightBlockChanged(this.world, pos.getX(), pos.getY(), pos.getZ());
        }
    }

    /**
     * Whether a state change with unchanged scalar light can still change coloured light: a different colour,
     * a different filter, or a state whose colour depends on its position. Queueing every state change made
     * world generation relight ten times the positions scalar mode does, nearly all of them stone and ores.
     */
    @Unique
    private static boolean pulsar$rgbChanged(final IBlockState previous, final IBlockState next) {
        if (previous == next)
            return false;
        final int before = com.sumirelabs.pulsar.api.RgbStateProperties.of(previous);
        final int after = com.sumirelabs.pulsar.api.RgbStateProperties.of(next);
        return before != after || ((before | after) & com.sumirelabs.pulsar.api.RgbStateProperties.DYNAMIC) != 0;
    }

    @Unique
    private void pulsar$rewrapClientNibbles(final PulsarChunk pulsarChunk,
        final ExtendedBlockStorage section,
        final int sectionY) {
        final int lightIndex = this.pulsar$getSectionHeightContext().getLightSectionIndex(sectionY);
        if (lightIndex < 0) {
            return;
        }
        final NibbleArray blockNibble = section.getBlockLight();
        if (blockNibble != null) {
            final SWMRNibbleArray[] blockNibbles = pulsarChunk.pulsar$getBlockNibbles();
            blockNibbles[lightIndex] = new SWMRNibbleArray(blockNibble.getData());
        }
        final NibbleArray skyNibble = section.getSkyLight();
        if (skyNibble != null) {
            final SWMRNibbleArray[] skyNibbles = pulsarChunk.pulsar$getSkyNibbles();
            skyNibbles[lightIndex] = new SWMRNibbleArray(skyNibble.getData());
        }
    }

}
