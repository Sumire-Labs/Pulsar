/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.sumirelabs.pulsar.api.*;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.chunk.BlockStateContainer;

import io.netty.buffer.Unpooled;

/** Actual transformed state/container caches, in a fresh JVM with frozen base registries. */
public final class RgbPaletteCacheProbe {

    private static final class DynamicBlock extends Block implements PositionalColoredLightSource {

        DynamicBlock() {
            super(Material.ROCK);
        }
        public int getColoredLightEmission(IBlockAccess world, BlockPos pos, IBlockState state) {
            throw new AssertionError("Static metadata must not call the world");
        }

    }
    private static volatile BlockStateContainer shared;
    private static volatile boolean finished;

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        IBlockState state = Blocks.STONE.getDefaultState();
        IBlockState dynamic = new DynamicBlock().getDefaultState();
        Block.BLOCK_STATE_IDS.put(dynamic, 100000);
        BlockLightColors.registerEmission(state, 4, 8, 2);
        BlockLightFilters.register(state, 0, 15, 15);
        BlockLightColors.freeze();
        var section = new BlockStateContainer();
        section.set(0, 0, 0, state);
        var flags = (RgbFilterPalette) section;
        require(state instanceof RgbCachedState, "Missing state mixin");
        require(flags.pulsar$mayEmitAbsoluteRgb() && flags.pulsar$mayFilterSky(), "Initial section classification");
        require(RgbStateProperties.color(RgbStateProperties.of(state)) == 0x482, "Initial state value");
        require(RgbStateProperties.hasDynamicStates(), "Dynamic base detected");
        String initialProfile = BlockLightColors.profile();
        var initial = RgbPaletteOverrides.current();
        var stateCache = state.getClass().getDeclaredField("pulsar$rgbProperties");
        stateCache.setAccessible(true);
        long oldStateCache = stateCache.getLong(state);
        var sectionCache = section.getClass().getDeclaredField("pulsar$filterCache");
        sectionCache.setAccessible(true);
        Object oldSectionCache = sectionCache.get(section);
        var overrides = new RgbPaletteOverrides.Values(Map.of(state, 0x00F, dynamic, 0), Map.of(state, 0));
        RgbPaletteOverrides.install(overrides);
        require(RgbStateProperties.color(RgbStateProperties.of(state)) == 0x00F, "State cache must refresh");
        require(!flags.pulsar$mayEmitAbsoluteRgb() && !flags.pulsar$mayFilterSky(),
            "Section cache must refresh without block edits");
        stateCache.setLong(state, oldStateCache);
        sectionCache.set(section, oldSectionCache);
        require(RgbStateProperties.color(RgbStateProperties.of(state)) == 0x00F,
            "Late old-epoch state write must be ignored");
        require(!flags.pulsar$mayEmitAbsoluteRgb() && !flags.pulsar$mayFilterSky(),
            "Late old-epoch section write must be ignored");
        require(!RgbStateProperties.hasDynamicStates(), "Override masks dynamic API");
        require(!initialProfile.equals(BlockLightColors.profile()), "Persistence profile changed");
        require(RgbStateProperties.color(RgbStateProperties.compute(state, initial)) == 0x482,
            "Captured snapshot remains coherent");
        RgbPaletteOverrides.install(new RgbPaletteOverrides.Values(Map.of(), Map.of()));
        require(RgbStateProperties.color(RgbStateProperties.of(state)) == 0x482, "Deleted row restores API strength");
        require(flags.pulsar$mayEmitAbsoluteRgb() && flags.pulsar$mayFilterSky(), "Deleted row restores section flags");
        require(RgbStateProperties.hasDynamicStates(), "Deleted row restores dynamic API");
        require(initialProfile.equals(BlockLightColors.profile()),
            "Same effective palette has same persistence profile");
        verifyConcurrentReaders(state);
        RgbPalettePersistenceProbe.verify();
        System.out.println("RGB_PALETTE_CACHE_PASS");
    }
    /** Lighting workers classify sections without a lock while the game thread writes to them. */
    private static void verifyConcurrentReaders(IBlockState filter) throws Exception {
        IBlockState[] plain = new IBlockState[32];
        for (int i = 0; i < 16; i++) {
            plain[i] = Blocks.WOOL.getStateFromMeta(i);
            plain[i + 16] = Blocks.STAINED_HARDENED_CLAY.getStateFromMeta(i);
        }
        var original = new BlockStateContainer();
        for (int i = 0; i < 4096; i++)
            original.set(i & 15, i >> 8, i >> 4 & 15, i == 4095 ? filter : plain[i & 31]);
        var packet = new PacketBuffer(Unpooled.buffer());
        original.write(packet);
        shared = original;
        var missed = new AtomicInteger();
        Thread[] readers = new Thread[3];
        for (int i = 0; i < readers.length; i++) {
            readers[i] = new Thread(() -> {
                while (!finished)
                    if (!((RgbFilterPalette) shared).pulsar$mayFilterSky())
                        missed.incrementAndGet();
            }, "palette-reader-" + i);
            readers[i].start();
        }
        // The filter is in every version of the last cell, so only a half-read section can lack it.
        for (long end = System.nanoTime() + 400_000_000L; System.nanoTime() < end;) {
            packet.readerIndex(0);
            original.read(packet);
        }
        int torn = missed.get();
        // Once a write is over, no reader may leave an answer behind that was taken before it.
        int stale = 0;
        for (long end = System.nanoTime() + 400_000_000L; System.nanoTime() < end;) {
            var section = new BlockStateContainer();
            for (int i = 0; i < 40; i++)
                section.set(i & 15, 0, i >> 4, plain[i & 31]);
            shared = section;
            section.set(0, 1, 0, plain[3]);
            section.set(15, 15, 15, filter);
            if (!((RgbFilterPalette) section).pulsar$mayFilterSky())
                stale++;
        }
        finished = true;
        for (Thread reader : readers)
            reader.join();
        require(torn == 0, "Readers saw a half-read section " + torn + " times");
        require(stale == 0, "Readers left an old answer behind " + stale + " times");
    }
    private static void require(boolean condition, String message) {
        if (!condition)
            throw new AssertionError(message);
    }

}
