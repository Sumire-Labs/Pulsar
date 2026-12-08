package com.sumirelabs.pulsar.dynamic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightEmittersTest {

    @Test
    void coloredLightPeaksAtItsLevelAndScalarIgnoresTheHue() {
        assertEquals(8 << 12 | 0x884, DynamicLightEmitters.colored(8, 0xFF8, true));
        assertEquals(8 << 12 | 0x888, DynamicLightEmitters.colored(8, 0xFF8, false));
        assertEquals(0, DynamicLightEmitters.colored(0, 0xFFF, true));
    }
    @Test
    void dimmingKeepsTheHueAndNeverBrightens() {
        int fire = 15 << 12 | 0xF96;
        assertEquals(10 << 12 | 0xA64, DynamicLightEmitters.dimmed(fire, 10));
        assertEquals(fire, DynamicLightEmitters.dimmed(fire, 15));
        int dim = 6 << 12 | 0x666;
        assertEquals(dim, DynamicLightEmitters.dimmed(dim, 10));
    }
    @Test
    void configuredLevelsAcceptHuesAndSkipBrokenEntries() {
        var levels = DynamicLightEmitters.Levels.parse(new String[]{" minecraft:bat = 6:FA4 ", "minecraft:xp_orb=0",
            "minecraft:pig", "minecraft:cow=16", "minecraft:sheep=x", "mod.Entity=12"});
        assertEquals(6 << 12 | 0xFA4, levels.values().get("minecraft:bat"));
        assertEquals(0, levels.values().get("minecraft:xp_orb"));
        assertEquals(12 << 12 | 0xFFF, levels.values().get("mod.Entity"));
        assertEquals(3, levels.values().size());
    }
    @Test
    void beamHueFollowsTheStrongestGlassChannel() {
        assertEquals(0xFFF, DynamicLightEmitters.hue(null));
        assertEquals(0xF00, DynamicLightEmitters.hue(new float[]{.6F, 0, 0}));
        assertEquals(0x8F8, DynamicLightEmitters.hue(new float[]{.25F, .5F, .25F}));
    }
    @Test
    void apiRejectsOutOfRangeLight() {
        assertThrows(IllegalArgumentException.class, () -> DynamicLightEmitters.light(16, 0xFFF));
        assertThrows(IllegalArgumentException.class, () -> DynamicLightEmitters.light(5, 0x1000));
        assertEquals(0, DynamicLightEmitters.light(0, 0xF00));
    }

}
