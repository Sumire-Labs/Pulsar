/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package roidrole.expandedheight.fluidlogged;

import net.minecraft.nbt.NBTBase;

import git.jbredwards.fluidlogged_api.api.capability.IFluidStateCapability;
import git.jbredwards.fluidlogged_api.api.capability.IFluidStateContainer;
import git.jbredwards.fluidlogged_api.mod.common.capability.FluidStateCapabilityVanilla;

/** Stands in for the class of this name in Expanded World Height, which holds the fluids of 256 blocks of height. */
public final class HeightOffsetFluidStateContainer extends FluidStateCapabilityVanilla {

    private final int lowestY;

    private HeightOffsetFluidStateContainer(int chunkX, int chunkZ, int lowestY) {
        super(chunkX, chunkZ);
        this.lowestY = lowestY;
    }

    @Override
    public int deserializeY(char position) {
        return lowestY + (position >> 8);
    }

    /** The containers of a chunk from {@code lowestY} up. */
    public static IFluidStateCapability stack(int chunkX, int chunkZ, int lowestY, int count) {
        var parts = new HeightOffsetFluidStateContainer[count];
        for (int i = 0; i < count; i++)
            parts[i] = new HeightOffsetFluidStateContainer(chunkX, chunkZ, lowestY + (i << 8));
        return new IFluidStateCapability() {

            @Override
            public IFluidStateContainer getContainer(int y) {
                return parts[y - lowestY >> 8];
            }
            @Override
            public NBTBase serializeNBT() {
                throw new UnsupportedOperationException();
            }
            @Override
            public void deserializeNBT(NBTBase nbt) {
                throw new UnsupportedOperationException();
            }

        };
    }

}
