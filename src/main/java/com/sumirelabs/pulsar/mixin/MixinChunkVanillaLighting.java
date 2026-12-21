/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.light.engine.LightAttenuation;
import com.sumirelabs.pulsar.light.engine.LightInfo;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.util.WorldUtil;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * Replaces vanilla chunk-light bookkeeping that would otherwise write around
 * Pulsar's asynchronous engine. Persistent Pulsar state remains in
 * {@link MixinChunk}; this mixin owns only vanilla method interception.
 *
 * <p>Height mods replace the same methods with their own vanilla-style light
 * code for extended worlds: Caves &amp; Cliffs API cancels them at their head or
 * wraps them. Pulsar's replacements wrap the whole method and never call it,
 * and the higher priority keeps these wrappers outermost, so they run instead
 * of either.
 */
@Mixin(value = Chunk.class, priority = 1500)
@SuppressWarnings("deprecation")
public abstract class MixinChunkVanillaLighting {

    @Shadow
    @Final public int x;
    @Shadow
    @Final public int z;
    @Shadow public boolean isLightPopulated;
    @Shadow public boolean isTerrainPopulated;
    @Shadow public int[] heightMap;
    @Shadow public int[] precipitationHeightMap;
    @Shadow public int heightMapMinimum;
    @Shadow
    @Final private World world;
    @Unique private WorldHeightContext pulsar$vanillaHeightContext;
    @Unique private BlockPos.MutableBlockPos pulsar$vanillaLightLookupPos;

    @Shadow
    public abstract ExtendedBlockStorage[] getBlockStorageArray();

    @Shadow
    public abstract int getTopFilledSegment();

    @Shadow
    public abstract IBlockState getBlockState(int x, int y, int z);

    @Shadow
    public abstract void markDirty();

    @Unique
    private WorldHeightContext pulsar$getVanillaHeightContext() {
        if (this.pulsar$vanillaHeightContext == null) {
            this.pulsar$vanillaHeightContext = WorldUtil.getHeightContext(this.world);
        }
        return this.pulsar$vanillaHeightContext;
    }

    @Unique
    private BlockPos.MutableBlockPos pulsar$getVanillaLightLookupPos() {
        if (this.pulsar$vanillaLightLookupPos == null) {
            this.pulsar$vanillaLightLookupPos = new BlockPos.MutableBlockPos();
        }
        return this.pulsar$vanillaLightLookupPos;
    }

    /**
     * Rebuilds the heightmap and a scalar vanilla skylight baseline while the
     * asynchronous engine owns the real propagation pass.
     */
    @WrapMethod(method = "generateSkylightMap", require = 0)
    private void pulsar$generateSkylightMap(final Operation<Void> original) {
        final int minBlockY = this.pulsar$getVanillaHeightContext().getMinBlockY();
        final int topSegment = this.getTopFilledSegment();
        this.heightMapMinimum = Integer.MAX_VALUE;

        for (int localX = 0; localX < 16; ++localX) {
            for (int localZ = 0; localZ < 16; ++localZ) {
                this.precipitationHeightMap[localX + (localZ << 4)] = -999;
                int columnHeight = minBlockY;

                // Vanilla starts at topSegment + 16. Starting one lower skips
                // the top row of the highest filled section.
                for (int y = topSegment + 16; y > minBlockY; --y) {
                    if (this.pulsar$opacityAt(localX, y - 1, localZ) != 0) {
                        columnHeight = y;
                        break;
                    }
                }
                this.heightMap[localZ << 4 | localX] = columnHeight;
                this.heightMapMinimum = Math.min(this.heightMapMinimum, columnHeight);
            }
        }

        // This fill is only a bootstrap baseline. Repainting an already-lit
        // chunk would overwrite the engine's propagated values.
        if (this.world.provider.hasSkyLight()
            && !((PulsarChunk) (Object) this).pulsar$isLightReady()) {
            this.pulsar$fillVanillaSkyColumns(topSegment);
        }

        this.isLightPopulated = true;
        this.markDirty();
    }

    /**
     * Keeps vanilla heightmap bookkeeping but leaves skylight writes to the
     * asynchronous engine.
     */
    @WrapMethod(method = "relightBlock", require = 0)
    private void pulsar$relightBlock(final int x, final int y, final int z, final Operation<Void> original) {
        final int minBlockY = this.pulsar$getVanillaHeightContext().getMinBlockY();
        final int oldHeight = this.heightMap[z << 4 | x];
        int newHeight = Math.max(oldHeight, y);
        while (newHeight > minBlockY && this.pulsar$opacityAt(x, newHeight - 1, z) == 0) {
            --newHeight;
        }
        if (newHeight == oldHeight) {
            return;
        }

        final int worldX = x + (this.x << 4);
        final int worldZ = z + (this.z << 4);
        final WorldLightManager manager = ((PulsarWorld) this.world).pulsar$getLightManager();
        if (manager == null) {
            this.world.markBlocksDirtyVertical(worldX, worldZ, newHeight, oldHeight);
        } else {
            // The column processor already walks from the highest changed Y.
            // Vanilla's per-Y loop can let an async worker drain partial prefixes
            // repeatedly while contextual-neighbour lookups delay the producer.
            if (this.world.provider.hasSkyLight()) {
                if (!this.world.isRemote)
                    manager.contextualLight().requestVerticalRange(
                        worldX, worldZ, newHeight, oldHeight);
                final WorldHeightContext height = this.pulsar$getVanillaHeightContext();
                // Vanilla passes blockY+1 on a height increase and blockY on removal.
                // Use the same cell as World's subsequent checkLight, not the AIR
                // cell above it, so both notifications can coalesce.
                final int changedY = newHeight > oldHeight ? y - 1 : y;
                manager.queueLightCheck(EnumSkyBlock.SKY, worldX,
                    Math.max(height.getMinBlockY(), Math.min(height.getMaxBlockY(), changedY)), worldZ);
            }
            this.world.markBlockRangeForRenderUpdate(worldX, Math.min(newHeight, oldHeight),
                worldZ, worldX, Math.max(newHeight, oldHeight), worldZ);
        }
        this.heightMap[z << 4 | x] = newHeight;
        if (newHeight < this.heightMapMinimum) {
            this.heightMapMinimum = newHeight;
        } else {
            // Chunk.getHeightMap() exposes this live array. A different column can
            // already be lower than our cached minimum, including in extended worlds.
            int minimum = Integer.MAX_VALUE;
            for (int height : this.heightMap) {
                minimum = Math.min(minimum, height);
            }
            this.heightMapMinimum = minimum;
        }
        this.markDirty();
    }

    /**
     * Vanilla-style opacity lookup with Forge contextual values and optional
     * Fluidlogged API contribution.
     */
    @Unique
    private int pulsar$opacityAt(final int x, final int y, final int z) {
        final IBlockState state = this.getBlockState(x, y, z);
        int info = LightInfo.of(state);
        if (LightInfo.hasContextualValues(info)) {
            info = LightInfo.resolveContextual(
                info, state, this.world, this.pulsar$getVanillaLightLookupPos(),
                (this.x << 4) + x, y, (this.z << 4) + z);
        }
        final int opacity = LightInfo.opacity(info);
        if (!FluidLightBridge.LOADED) {
            return opacity;
        }
        return FluidLightBridge.maxOpacityAt(
            (Chunk) (Object) this, opacity, x, y, z, this.pulsar$getVanillaLightLookupPos());
    }

    @Unique
    private void pulsar$fillVanillaSkyColumns(final int topSegment) {
        for (int localX = 0; localX < 16; ++localX) {
            for (int localZ = 0; localZ < 16; ++localZ) {
                this.pulsar$fillVanillaSkyColumn(localX, localZ, topSegment);
            }
        }
    }

    /**
     * Walks one sky column top-down, producing the pre-BFS vanilla baseline.
     */
    @Unique
    private void pulsar$fillVanillaSkyColumn(final int x, final int z, final int topSegment) {
        final WorldHeightContext heightContext = this.pulsar$getVanillaHeightContext();
        final ExtendedBlockStorage[] storageArrays = this.getBlockStorageArray();
        int skyLevel = 15;
        for (int y = topSegment + 15; y >= heightContext.getMinBlockY(); --y) {
            final int storageIndex = heightContext.getStorageIndex(y >> 4);
            final ExtendedBlockStorage section = storageIndex >= 0 && storageIndex < storageArrays.length
                ? storageArrays[storageIndex]
                : null;
            if (section == null) {
                skyLevel = LightAttenuation.skyAfterOpacity(skyLevel, 0);
                continue;
            }
            final int opacity = this.pulsar$opacityAt(x, y, z);
            skyLevel = LightAttenuation.skyAfterOpacity(skyLevel, opacity);
            final NibbleArray skyArray = section.getSkyLight();
            if (skyArray != null) {
                skyArray.set(x, y & 15, z, skyLevel);
            }
            if (skyLevel <= 0) {
                break;
            }
        }
    }

    /**
     * Pulsar's edge reconciliation replaces vanilla gap checks.
     */
    @Inject(method = "recheckGaps", at = @At("HEAD"), cancellable = true, require = 0)
    private void pulsar$recheckGaps(final boolean isClient, final CallbackInfo ci) {
        ci.cancel();
    }

    /**
     * Pulsar's queue replaces vanilla incremental relight checks.
     */
    @WrapMethod(method = "enqueueRelightChecks", require = 0)
    private void pulsar$enqueueRelightChecks(final Operation<Void> original) {
    }

    /**
     * Vanilla's method is also the canonical place that marks terrain and
     * light population complete; preserve those flags when bypassing it.
     */
    @Inject(method = "checkLight()V", at = @At("HEAD"), cancellable = true, require = 0)
    private void pulsar$checkLight(final CallbackInfo ci) {
        this.isTerrainPopulated = true;
        this.isLightPopulated = true;
        ci.cancel();
    }

}
