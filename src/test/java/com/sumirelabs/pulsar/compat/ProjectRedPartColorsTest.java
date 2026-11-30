/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;

import mrtjp.projectred.illumination.BaseLightPart;
import mrtjp.projectred.illumination.FLightButtonPart;
import mrtjp.projectred.illumination.IlluminationProxy_server;
import mrtjp.projectred.illumination.LightButtonPart;

import static org.junit.jupiter.api.Assertions.*;

class ProjectRedPartColorsTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }
    @Test
    void deployedLightFactoriesProduceTheExpectedColorsBeforeAndAfterNbtReload() {
        Set<String> ids = new HashSet<>();
        // This is the factory list used by ProjectRed 4.9.3.118's server-side preinit.
        // Its registration uses factory.getType(). The Forge registration event itself runs in-game.
        var factories = new IlluminationProxy_server().lights().iterator();
        while (factories.hasNext()) {
            var factory = factories.next();
            var id = factory.getType();
            assertTrue(ids.add(id.toString()), "duplicate factory " + id);
            var lamp = (BaseLightPart) factory.createPart(id, false);
            assertEquals(id, lamp.getType());
            lamp.setShape(EnumDyeColor.RED.getMetadata(), 0, false);
            lamp.powered_$eq(true);
            assertEquals(0xF00, MultipartLightBridge.colors(List.of(lamp)), id.toString());
            lamp.powered_$eq(false);
            assertEquals(0, MultipartLightBridge.colors(List.of(lamp)));
            lamp.setShape(EnumDyeColor.BLUE.getMetadata(), 0, true);
            assertEquals(0x00F, MultipartLightBridge.colors(List.of(lamp)));
            assertTrue(MultipartLightBridge.needsPolling(List.of(lamp)));
            var saved = new net.minecraft.nbt.NBTTagCompound();
            lamp.save(saved);
            var restored = (BaseLightPart) factory.createPart(id, false);
            restored.load(saved);
            assertEquals(0x00F, MultipartLightBridge.colors(List.of(restored)));
        }
        assertEquals(Set.of("projectred-illumination:lantern", "projectred-illumination:fixture_light",
            "projectred-illumination:fallout_lamp", "projectred-illumination:cage_lamp"), ids);
    }
    @Test
    void realButtonsKeepTheirFiveLevelEmission() {
        var button = new LightButtonPart();
        button.colorMeta_$eq((byte) EnumDyeColor.RED.getMetadata());
        button.inverted_$eq(true); // Unpressed inverted button emits.
        assertEquals(0x500, MultipartLightBridge.colors(List.of(button)));
        button.inverted_$eq(false);
        assertEquals(0, MultipartLightBridge.colors(List.of(button)));
        var feedback = new FLightButtonPart();
        feedback.colorMeta_$eq((byte) EnumDyeColor.BLUE.getMetadata());
        feedback.powered_$eq(true);
        assertEquals(0x005, MultipartLightBridge.colors(List.of(feedback)));
        feedback.powered_$eq(false);
        assertEquals(0, MultipartLightBridge.colors(List.of(feedback)));
    }
    @Test
    void realLightMicroMaterialSuppliesItsDyeWithoutChangingPartStrength() throws Exception {
        // The material constructor requires a registered ProjectRed lamp. Its
        // immutable dye getter is independent of that mod bootstrap machinery.
        Class<?> type = mrtjp.projectred.illumination.LightMicroMaterial.class;
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        Object material = unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type);
        var dye = type.getDeclaredField("colour");
        dye.setAccessible(true);
        dye.setInt(material, EnumDyeColor.LIME.getMetadata());
        assertEquals(0x6B0, ProjectRedPartColors.color(material, 11)); // Lime retains its red component.
    }

}
