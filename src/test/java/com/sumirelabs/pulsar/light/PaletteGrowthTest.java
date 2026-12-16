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
        IBlockStatePalette old = PaletteGrowth.of(new BlockStatePaletteRegistry(), new BitArray(4, 0), 8, OWNER, null)
            .palette();
        BitArray oldStorage = new BitArray(8, 4096);
        fill(old, oldStorage, states(256));
        IBlockStatePalette registry = new BlockStatePaletteRegistry();
        PaletteGrowth grown = PaletteGrowth.of(old, oldStorage, 9, OWNER, registry);
        assertSame(registry, grown.palette());
        // Registry ids keep only what block metadata stores, exactly as vanilla's own growth does.
        for (int i = 0; i < 4096; i++)
            assertEquals(Block.BLOCK_STATE_IDS.get(old.getBlockState(oldStorage.getAt(i))), grown.storage().getAt(i));
    }

    private static Object idTable(net.minecraft.util.IntIdentityHashBiMap<IBlockState> map) throws Exception {
        for (java.lang.reflect.Field field : net.minecraft.util.IntIdentityHashBiMap.class.getDeclaredFields()) {
            field.setAccessible(true);
            // byId is the last Object[] field; values comes first.
            if (field.getType() == Object[].class && (field.getName().equals("byId")
                || field.getName().equals("field_186819_d")))
                return field.get(map);
        }
        throw new AssertionError("byId field not found");
    }

    @Test
    void hashPaletteIdTableStaysInPlaceUntilThePaletteOverflows() throws Exception {
        for (int bits = 5; bits <= 8; bits++) {
            int size = 1 << bits;
            List<IBlockState> states = states(size + 1);

            // Vanilla's own sizing replaces the table while ids are still being handed out.
            net.minecraft.util.IntIdentityHashBiMap<IBlockState> vanilla = new net.minecraft.util.IntIdentityHashBiMap<>(
                size);
            Object vanillaTable = idTable(vanilla);
            for (int i = 0; i < size; i++)
                vanilla.add(states.get(i));
            assertNotSame(vanillaTable, idTable(vanilla), "bits=" + bits);

            // With the reserved room it survives every id plus the one that triggers growth.
            net.minecraft.util.IntIdentityHashBiMap<IBlockState> reserved = new net.minecraft.util.IntIdentityHashBiMap<>(
                PaletteGrowth.hashPaletteCapacity(size));
            Object table = idTable(reserved);
            for (IBlockState state : states)
                reserved.add(state);
            assertSame(table, idTable(reserved), "bits=" + bits);
        }
    }

}
