/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.playtest;

import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;

/** Builds the room via normal world edits before a player connects. */
@Mod(modid = "pulsar_play_room", name = "Pulsar play-test room", version = "1", serverSideOnly = true, dependencies = "required-after:pulsar", acceptableRemoteVersions = "*")
public final class RoomSetup {

    @Mod.EventHandler
    public void prepare(FMLServerStartedEvent event) {
        if (!Boolean.getBoolean("pulsar.preparePlayTestRoom"))
            return;
        WorldServer world = DimensionManager.getWorld(0);
        world.setSpawnPoint(new BlockPos(8, 101, 8));
        for (BlockPos pos : BlockPos.getAllInBoxMutable(3, 100, 3, 13, 106, 13)) {
            boolean wall = pos.getX() == 3 || pos.getX() == 13 || pos.getY() == 100 || pos.getY() == 106
                || pos.getZ() == 3 || pos.getZ() == 13;
            world.setBlockState(pos, (wall ? Blocks.STONE : Blocks.AIR).getDefaultState());
        }
        world.setBlockState(new BlockPos(6, 102, 11), Blocks.GLOWSTONE.getDefaultState());
    }

}
