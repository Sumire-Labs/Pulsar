/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.loadtest;

import javax.annotation.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.ITileEntityProvider;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

/**
 * Typical modded machine: a TileEntity block whose world-aware light value comes
 * from TileEntity state, like furnaces and generators in large modpacks.
 */
public final class LoadMachine extends Block implements ITileEntityProvider {

    public LoadMachine() {
        super(Material.IRON);
        this.setRegistryName("pulsar_load_test", "machine");
        this.setTranslationKey("pulsar_load_test.machine");
    }

    @Override
    public int getLightValue(IBlockState state, IBlockAccess world, BlockPos pos) {
        TileEntity tile = world.getTileEntity(pos);
        return tile instanceof Tile machine && machine.active ? 13 : 0;
    }

    @Override
    public @Nullable TileEntity createNewTileEntity(World world, int meta) {
        return new Tile();
    }

    public static final class Tile extends TileEntity implements ITickable {

        boolean active;
        private int work;

        @Override
        public void update() {
            // Stand-in for machine logic that never changes its light.
            this.work++;
        }

        @Override
        public void onLoad() {
            this.active = (this.pos.hashCode() & 1) == 0;
        }

        @Override
        public NBTTagCompound writeToNBT(NBTTagCompound tag) {
            super.writeToNBT(tag);
            tag.setBoolean("active", this.active);
            return tag;
        }

        @Override
        public void readFromNBT(NBTTagCompound tag) {
            super.readFromNBT(tag);
            this.active = tag.getBoolean("active");
        }

    }

}
