/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.light.engine;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sumirelabs.pulsar.mixin.MixinChunkVanillaLighting;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderHell;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import static org.junit.jupiter.api.Assertions.*;

class HeightMapMinimumTest {

    private static final class Columns extends MixinChunkVanillaLighting {

        boolean mixed;
        public int getTopFilledSegment() {
            return 0;
        }
        public IBlockState getBlockState(int x, int y, int z) {
            return (mixed && x != 0 && y == 7 ? Blocks.STONE : Blocks.AIR).getDefaultState();
        }
        public ExtendedBlockStorage[] getBlockStorageArray() {
            throw new AssertionError("No sky in this test world");
        }
        public void markDirty() {}

    }

    @Test
    void generatedMinimumIncludesEmptyColumnsAtTheWorldFloor() throws Exception {
        Bootstrap.register();
        World world = AdjacentSlabLightTest.world();
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderHell());
        Columns chunk = new Columns();
        chunk.heightMap = new int[256];
        chunk.precipitationHeightMap = new int[256];
        var worldField = MixinChunkVanillaLighting.class.getDeclaredField("world");
        worldField.setAccessible(true);
        worldField.set(chunk, world);
        var height = MixinChunkVanillaLighting.class.getDeclaredField("pulsar$vanillaHeightContext");
        height.setAccessible(true);
        var generate = MixinChunkVanillaLighting.class.getDeclaredMethod("pulsar$generateSkylightMap",
            CallbackInfo.class);
        generate.setAccessible(true);
        for (int minSection : new int[]{0, -2}) {
            height.set(chunk, WorldHeightContext.contiguous(minSection, 15));
            for (boolean mixed : new boolean[]{false, true}) {
                chunk.mixed = mixed;
                generate.invoke(chunk, new CallbackInfo("generateSkylightMap", true));
                assertEquals(minSection * 16, chunk.heightMapMinimum);
                assertEquals(Arrays.stream(chunk.heightMap).min().orElseThrow(), chunk.heightMapMinimum);
                assertEquals(mixed ? 8 : minSection * 16, chunk.heightMap[1]);
            }
        }
    }

}
