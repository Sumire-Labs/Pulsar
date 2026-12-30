/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.proxy;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;

public interface IProxy {

    default void receiveDynamicLight(com.sumirelabs.pulsar.dynamic.DynamicLightPacket packet, Object connection) {}
    default void receiveRgb(com.sumirelabs.pulsar.rgb.RgbPacket packet, Object connection) {}
    default void receiveCanonicalAuthority(boolean enabled, Object connection) {}
    /** A client block changed how light passes or what it emits. */
    default void clientLightBlockChanged(World world, int x, int y, int z) {}
    default boolean authoritativeClientLight(World world) {
        return false;
    }
    /** Whether a client world created now computes its own colors because its server sends none. */
    default boolean clientComputesColors() {
        return false;
    }
    /** Whether a client world created now is sent the light of sections without blocks. Only Pulsar does that. */
    default boolean serverSendsAllLight() {
        return true;
    }
    /** A client computed a color snapshot of this chunk itself. */
    default void computedRgb(net.minecraft.world.chunk.Chunk chunk, boolean sky) {}

    default void preInit(FMLPreInitializationEvent event) {}

    default void init(FMLInitializationEvent event) {}

    default void postInit(FMLPostInitializationEvent event) {}

    default void serverStarting(FMLServerStartingEvent event) {}

    // Reject GregTech WorldSceneRenderer / JEI multiblock-preview fake worlds.
    // Default (dedicated server): only WorldServer instances are real.
    default boolean isRealMainWorld(final World world) {
        return world instanceof WorldServer;
    }

}
