/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import org.junit.jupiter.api.Test;

import net.minecraft.nbt.NBTTagCompound;

import static org.junit.jupiter.api.Assertions.*;

class LightDataSerializerTest {

    private static NBTTagCompound saved(final boolean projected) {
        var root = new NBTTagCompound();
        root.setInteger("version", LightDataSerializer.LIGHT_VERSION);
        root.setBoolean("rgbMaxGameplayLight", projected);
        return root;
    }

    @Test
    void savedLightMustCoverTheCurrentBuildHeight() {
        var root = saved(false);
        var vanilla = com.sumirelabs.pulsar.util.WorldHeightContext.VANILLA;
        var tall = com.sumirelabs.pulsar.util.WorldHeightContext.zeroBased(512);
        assertTrue(LightDataSerializer.hasCompatibleHeight(root, vanilla));
        assertFalse(LightDataSerializer.hasCompatibleHeight(root, tall));
        root.setInteger("maxBlockY", 511);
        assertFalse(LightDataSerializer.hasCompatibleHeight(root, tall));
        root.setInteger("minBlockY", 0);
        assertTrue(LightDataSerializer.hasCompatibleHeight(root, tall));
        assertFalse(LightDataSerializer.hasCompatibleHeight(root, vanilla));
        assertFalse(LightDataSerializer.hasCompatibleHeight(root,
            com.sumirelabs.pulsar.util.WorldHeightContext.zeroBased(511)));
    }

    @Test
    void shiftedStorageInvalidatesSavedLightEvenWhenBuildHeightIsUnchanged() {
        var root = saved(false);
        root.setInteger("minBlockY", 0);
        root.setInteger("maxBlockY", 255);
        var vanilla = com.sumirelabs.pulsar.util.WorldHeightContext.VANILLA;
        var shifted = com.sumirelabs.pulsar.util.WorldHeightContext.withinStorageRange(0, 15, -4, 19);

        assertFalse(LightDataSerializer.hasCompatibleHeight(root, shifted));
        root.setInteger("zeroSectionStorageIndex", 4);
        assertTrue(LightDataSerializer.hasCompatibleHeight(root, shifted));
        assertFalse(LightDataSerializer.hasCompatibleHeight(root, vanilla));
    }

    @Test
    void switchingFromRgbMaxToScalarRequiresRelighting() {
        var root = saved(true);
        assertTrue(LightDataSerializer.hasCompatibleGameplayLight(root, true));
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, false));
    }

    @Test
    void vanillaGameplayLightCannotInitializeRgbMax() {
        var root = saved(false);
        assertTrue(LightDataSerializer.hasCompatibleGameplayLight(root, false));
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, true));
    }

    @Test
    void legacyAndUnmarkedCachesCannotBypassThePolicyCheck() {
        var root = saved(true);
        root.setInteger("version", 13);
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, true));
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, false));
        root.setInteger("version", LightDataSerializer.LIGHT_VERSION);
        root.removeTag("rgbMaxGameplayLight");
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, false));
        root.setString("rgbMaxGameplayLight", "false");
        assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, false));
    }

    @Test
    void oldFaceOcclusionCachesRelightInBothModes() {
        for (boolean projected : new boolean[]{false, true}) {
            var root = saved(projected);
            root.setInteger("version", 15);
            assertFalse(LightDataSerializer.hasCompatibleGameplayLight(root, projected));
        }
    }

}
