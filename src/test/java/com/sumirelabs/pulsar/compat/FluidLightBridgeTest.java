/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.lang.reflect.Proxy;
import java.util.Arrays;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;

import git.jbredwards.fluidlogged_api.api.capability.IFluidStateCapability;
import git.jbredwards.fluidlogged_api.api.util.FluidState;
import git.jbredwards.fluidlogged_api.mod.common.capability.FluidStateCapabilityVanilla;
import it.unimi.dsi.fastutil.chars.CharOpenHashSet;
import it.unimi.dsi.fastutil.chars.CharSet;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import roidrole.expandedheight.fluidlogged.HeightOffsetFluidStateContainer;

import static org.junit.jupiter.api.Assertions.*;

class FluidLightBridgeTest {

    private static final class TestFluidState extends FluidState {

        TestFluidState() {
            super(null, Blocks.STONE.getDefaultState());
        }

    }

    private static final class IncompleteFluidIndexCapability extends FluidStateCapabilityVanilla
        implements
            FluidSectionHint {

        @Override
        public int pulsar$fluidSections() {
            return 1; // An inherited hint cannot certify a custom capability's other storage.
        }

        IncompleteFluidIndexCapability(final int chunkX, final int chunkZ) {
            super(chunkX, chunkZ);
        }

        @Override
        public CharSet getSerializedPositions() {
            // Simulate a compatible-looking custom implementation whose index
            // omits a real fluid state without throwing an exception.
            return new CharOpenHashSet();
        }

    }

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    void sparseIndexFindsFluidsInOtherwiseEmptySectionsAndUsesChunkLocalCoordinates() {
        final int chunkX = 5;
        final int chunkZ = -2;
        final FluidStateCapabilityVanilla capability = new FluidStateCapabilityVanilla(chunkX, chunkZ);
        assertEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 15));
        final FluidState water = new TestFluidState();
        capability.setFluidState((chunkX << 4) + 3, 42, (chunkZ << 4) + 7, water);
        assertNotEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 15));
        capability.setFluidState((chunkX << 4) + 12, 90, (chunkZ << 4) + 1, water);

        final int[] positions = FluidLightPositions.enumerate(capability, 0, 15);
        Arrays.sort(positions);
        assertArrayEquals(new int[]{(42 << 8) | (7 << 4) | 3, (90 << 8) | (1 << 4) | 12}, positions);

        capability.setFluidState((chunkX << 4) + 3, 42, (chunkZ << 4) + 7, FluidState.EMPTY);
        assertArrayEquals(new int[]{(90 << 8) | (1 << 4) | 12},
            FluidLightPositions.enumerate(capability, 0, 15));
        assertNotEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 15));
        capability.setFluidState((chunkX << 4) + 12, 90, (chunkZ << 4) + 1, FluidState.EMPTY);
        assertEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 15));
    }

    @Test
    void emptyFluidIndexIsDifferentFromAnUnavailableContainer() {
        final FluidStateCapabilityVanilla capability = new FluidStateCapabilityVanilla(0, 0);
        assertArrayEquals(new int[0], FluidLightPositions.enumerate(capability, 0, 15));
        assertEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 15));

        final IFluidStateCapability missingContainer = (IFluidStateCapability) Proxy.newProxyInstance(
            IFluidStateCapability.class.getClassLoader(), new Class<?>[]{IFluidStateCapability.class},
            (proxy, method, args) -> null);
        assertNull(FluidLightPositions.enumerate(missingContainer, 0, 0));
        assertNotEquals(0, FluidLightPositions.sourceScanSections(missingContainer, 0, 0));
        assertNotEquals(0, FluidLightPositions.sourceScanSections(
            new FluidStateCapabilityVanilla(0, 0) {
            }, 0, 15));
    }

    @Test
    void unknownCapabilityWithAnIncompletePositionIndexFallsBackToFullScan() {
        final int chunkX = -3;
        final int chunkZ = 4;
        final int worldX = (chunkX << 4) + 3;
        final int worldZ = (chunkZ << 4) + 7;
        final IncompleteFluidIndexCapability capability = new IncompleteFluidIndexCapability(chunkX, chunkZ);
        capability.setFluidState(worldX, 42, worldZ, new TestFluidState());

        assertFalse(capability.getFluidState(worldX, 42, worldZ, FluidState.EMPTY).isEmpty());
        assertTrue(capability.getSerializedPositions().isEmpty());
        assertNull(FluidLightPositions.enumerate(capability, 0, 15));
        assertEquals(-1, FluidLightPositions.sourceScanSections(capability, 0, 15));
    }

    @Test
    void extendedHeightsListEveryCellWhoseLookupFindsAStoredFluid() {
        final int chunkX = -2;
        final int chunkZ = 3;
        final FluidStateCapabilityVanilla capability = new FluidStateCapabilityVanilla(chunkX, chunkZ);
        assertArrayEquals(new int[0], FluidLightPositions.enumerate(capability, -4, 19));
        assertEquals(0, FluidLightPositions.sourceScanSections(capability, -4, 19));

        // The container packs Y into eight bits, so for example -60 and 196 are one entry.
        for (final int y : new int[]{-64, -60, -1, 0, 40, 130, 255, 256, 319})
            capability.setFluidState((chunkX << 4) + (y & 7), y, (chunkZ << 4) + 5, new TestFluidState());
        for (final int[] sections : new int[][]{{-4, 19}, {0, 15}, {-1, -1}, {16, 16}, {-32, 40}})
            assertListsEveryFluid(capability, chunkX, chunkZ, sections[0], sections[1]);
    }

    @Test
    void stackedContainersEachListTheirOwnFluids() {
        final int chunkX = 4;
        final int chunkZ = -7;
        final IFluidStateCapability capability = HeightOffsetFluidStateContainer.stack(chunkX, chunkZ, 0, 4);
        assertArrayEquals(new int[0], FluidLightPositions.enumerate(capability, 0, 63));
        assertEquals(0, FluidLightPositions.sourceScanSections(capability, 0, 63));

        for (final int y : new int[]{0, 40, 255, 256, 700, 1023})
            capability.getContainer(y).setFluidState((chunkX << 4) + (y & 7), y, (chunkZ << 4) + 5,
                new TestFluidState());
        for (final int[] sections : new int[][]{{0, 63}, {0, 15}, {16, 16}, {15, 43}})
            assertListsEveryFluid(capability, chunkX, chunkZ, sections[0], sections[1]);
        assertArrayEquals(new int[0], FluidLightPositions.enumerate(capability, 17, 42));
    }

    private static void assertListsEveryFluid(final IFluidStateCapability capability, final int chunkX,
        final int chunkZ, final int minSection, final int maxSection) {
        final IntArrayList readable = new IntArrayList();
        for (int y = minSection << 4; y < (maxSection + 1) << 4; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++)
                    if (!capability.getContainer(y).getFluidState(
                        (chunkX << 4) + x, y, (chunkZ << 4) + z, FluidState.EMPTY).isEmpty())
                        readable.add((y << 8) | (z << 4) | x);
        final int[] positions = FluidLightPositions.enumerate(capability, minSection, maxSection);
        Arrays.sort(positions);
        assertArrayEquals(readable.toIntArray(), positions);
        assertNotEquals(0, FluidLightPositions.sourceScanSections(capability, minSection, maxSection));
    }

}
