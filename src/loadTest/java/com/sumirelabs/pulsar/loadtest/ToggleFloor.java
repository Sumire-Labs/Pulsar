/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.loadtest;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldServer;

/**
 * Server half of the toggle scenario: a glowstone floor spanning several chunks
 * is placed and removed repeatedly, like GregTech coils switching their active
 * state, while a real client watches it from above at night.
 */
final class ToggleFloor {

    static final int MIN = -20;
    static final int MAX = 19;
    static final int Y = 64;

    private ToggleFloor() {}

    static void prepare(WorldServer world) {
        world.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
        world.setWorldTime(18000);
        for (int x = MIN - 16; x <= MAX + 16; x++)
            for (int z = MIN - 16; z <= MAX + 16; z++) {
                world.setBlockState(new BlockPos(x, Y - 1, z), Blocks.GRASS.getDefaultState(), 2);
                for (int y = Y; y < Y + 24; y++)
                    world.setBlockState(new BlockPos(x, y, z), Blocks.AIR.getDefaultState(), 2);
            }
    }

    static void place(EntityPlayerMP player) {
        player.setGameType(GameType.SPECTATOR);
        player.connection.setPlayerLocation(0.5, Y + 22, 0.5, 0, 90);
    }

    static void set(WorldServer world, boolean on) {
        IBlockState state = on ? Blocks.GLOWSTONE.getDefaultState() : Blocks.AIR.getDefaultState();
        for (int x = MIN; x <= MAX; x++)
            for (int z = MIN; z <= MAX; z++)
                world.setBlockState(new BlockPos(x, Y, z), state, 3);
    }

}
