/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.util.Arrays;

import git.jbredwards.fluidlogged_api.api.capability.IFluidStateCapability;
import git.jbredwards.fluidlogged_api.api.capability.IFluidStateContainer;
import git.jbredwards.fluidlogged_api.api.util.FluidState;
import git.jbredwards.fluidlogged_api.mod.common.capability.FluidStateCapabilityVanilla;

/** Sparse, optional-API position enumeration kept separate from Loader startup. */
final class FluidLightPositions {

    private FluidLightPositions() {}

    // This version's NBT reader installs each fluid through setFluidState(char, FluidState).
    // A different serializer or container may not populate the hint.
    private static final class HintVersion {

        private static final net.minecraftforge.fml.common.ModContainer MOD = net.minecraftforge.fml.common.Loader
            .instance().getIndexedModList().get("fluidlogged_api");
        static final boolean SUPPORTED = MOD != null && "3.3.3".equals(MOD.getVersion());

    }

    /** Expanded World Height stacks one of these for every 256 blocks. It only adds the missing part to a read Y. */
    private static final String STACKED = "roidrole.expandedheight.fluidlogged.HeightOffsetFluidStateContainer";

    /**
     * The container of a section, or {@code null} when its index cannot be trusted. Only the vanilla
     * implementation's serialized positions are known to enumerate every stored fluid. It packs Y into eight bits,
     * so at extended heights cells 256 blocks apart share one entry. Fluidlogged's own lookups share it as well,
     * which makes the index complete at any height.
     */
    private static IFluidStateContainer indexed(final IFluidStateCapability capability, final int sectionY) {
        final int minY = sectionY << 4, maxY = minY + 15;
        final IFluidStateContainer container = capability.getContainer(minY);
        if (container == null || !(container == capability
            ? container.getClass() == FluidStateCapabilityVanilla.class
            : STACKED.equals(container.getClass().getName())))
            return null;
        return (char) container.serializeY(minY) == (char) (minY << 8)
            && (char) container.serializeY(maxY) == (char) (maxY << 8) ? container : null;
    }

    /**
     * Returns packed local-cell keys, an empty array when there are no fluids,
     * or {@code null} when the index cannot be trusted and a full scan is needed.
     */
    static int[] enumerate(final IFluidStateCapability capability,
        final int minSection, final int maxSection) {
        if (capability == null)
            return new int[0];
        try {
            int[] positions = new int[16];
            int count = 0;
            for (int first = minSection, last; first <= maxSection; first = last + 1) {
                final IFluidStateContainer container = indexed(capability, first);
                if (container == null)
                    return null;
                last = first;
                while (last < maxSection && indexed(capability, last + 1) == container)
                    last++;
                final int lowestY = first << 4, highestY = (last << 4) + 15;
                for (final char position : container.getSerializedPositions()) {
                    if (!container.hasFluidState(position))
                        continue;
                    final FluidState fluid = container.getFluidState(position, FluidState.EMPTY);
                    if (fluid.isEmpty())
                        continue;
                    final int x = container.deserializeX(position) & 15;
                    final int z = container.deserializeZ(position) & 15;
                    // Every Y of the container's sections whose lookups read this entry.
                    for (int y = lowestY + ((position >> 8) - lowestY & 255); y <= highestY; y += 256) {
                        if (count == positions.length)
                            positions = Arrays.copyOf(positions, positions.length << 1);
                        positions[count++] = (y << 8) | (z << 4) | x;
                    }
                }
            }
            return count == positions.length ? positions : Arrays.copyOf(positions, count);
        } catch (final LinkageError | RuntimeException unavailable) {
            // Mod versions with a different container implementation retain
            // correctness through ContextualLightManager's full-scan fallback.
            return null;
        }
    }

    /** Zero for empty, bit {@code section & 15} for a possible fluid, or -1 when absence cannot be proven. */
    static int sourceScanSections(final IFluidStateCapability capability, final int minSection, final int maxSection) {
        if (capability == null)
            return 0;
        int found = 0;
        IFluidStateContainer previous = null;
        for (int sectionY = minSection; sectionY <= maxSection; sectionY++) {
            final IFluidStateContainer container = indexed(capability, sectionY);
            if (container == null)
                return -1;
            if (container == previous)
                continue;
            previous = container;
            if (container.getSerializedPositions().isEmpty())
                continue;
            final int mask = container instanceof FluidSectionHint hint && HintVersion.SUPPORTED
                ? hint.pulsar$fluidSections()
                : 0;
            if (mask == 0)
                return -1;
            found |= mask;
        }
        return found;
    }

}
