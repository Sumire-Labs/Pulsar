/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.BlockStatePaletteRegistry;
import net.minecraft.world.chunk.IBlockStatePalette;

import static org.junit.jupiter.api.Assertions.*;

class PaletteGrowthTest {

    private static BlockStateContainer OWNER;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        OWNER = new BlockStateContainer();
    }

    private static List<IBlockState> states(int count) {
        List<IBlockState> states = new ArrayList<>();
        states.add(Blocks.AIR.getDefaultState());
        for (Block block : Block.REGISTRY)
            for (IBlockState state : block.getBlockState().getValidStates())
                if (states.size() < count && !states.contains(state))
                    states.add(state);
        return states;
    }

    private static void fill(IBlockStatePalette palette, BitArray storage, List<IBlockState> states) {
        Random random = new Random(7);
        for (IBlockState state : states)
            palette.idFor(state);
        for (int i = 0; i < storage.size(); i++)
            storage.setAt(i, palette.idFor(states.get(random.nextInt(states.size()))));
    }

    @Test
    void grownCopyHoldsEveryCellAndKeepsIdsAcrossEitherPairing() {
        for (int[] step : new int[][]{{4, 16, 5}, {5, 32, 6}, {7, 128, 8}}) {
            IBlockStatePalette old = step[0] == 4
                ? PaletteGrowth.of(new BlockStatePaletteRegistry(), new BitArray(4, 0), 4, OWNER, null).palette()
                : PaletteGrowth.of(new BlockStatePaletteRegistry(), new BitArray(4, 0), step[0], OWNER, null).palette();
            BitArray oldStorage = new BitArray(step[0], 4096);
            fill(old, oldStorage, states(step[1]));
            PaletteGrowth grown = PaletteGrowth.of(old, oldStorage, step[2],
                OWNER, new BlockStatePaletteRegistry());
            assertEquals(step[2], grown.bits());
            for (int i = 0; i < 4096; i++) {
                IBlockState expected = old.getBlockState(oldStorage.getAt(i));
                assertSame(expected, grown.palette().getBlockState(grown.storage().getAt(i)));
                // A reader between the two field writes pairs one old object with one new one.
                assertSame(expected, old.getBlockState(grown.storage().getAt(i)));
                assertSame(expected, grown.palette().getBlockState(oldStorage.getAt(i)));
            }
        }
    }

    @Test
    void growingPastTheLargestPaletteUsesRegistryIds() {
        IBlockStatePalette old = PaletteGrowth.of(new BlockStatePaletteRegistry(), new BitArray(4, 0), 8, OWNER, null).palette();
        BitArray oldStorage = new BitArray(8, 4096);
        fill(old, oldStorage, states(256));
        IBlockStatePalette registry = new BlockStatePaletteRegistry();
        PaletteGrowth grown = PaletteGrowth.of(old, oldStorage, 9, OWNER, registry);
        assertSame(registry, grown.palette());
        // Registry ids keep only what block metadata stores, exactly as vanilla's own growth does.
        for (int i = 0; i < 4096; i++)
            assertEquals(Block.BLOCK_STATE_IDS.get(old.getBlockState(oldStorage.getAt(i))), grown.storage().getAt(i));
    }

}
