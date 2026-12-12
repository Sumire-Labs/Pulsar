package com.sumirelabs.pulsar.config;

import java.lang.reflect.Field;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightPresetsTest {

    @Test
    void cyclingWrapsAndACustomValueMovesToTheFirstPreset() {
        var tnt = DynamicLightPresets.TNT_LIGHTING;
        assertEquals(1, tnt.next(0));
        assertEquals(2, tnt.next(1));
        assertEquals(0, tnt.next(2));
        assertEquals(0, tnt.next(37));
        assertNull(tnt.find(37));
        assertEquals("SIMPLE", tnt.find(1).name());
    }
    @Test
    void everySettingNamesAnIntConfigFieldWithinItsRange() throws ReflectiveOperationException {
        for (var setting : DynamicLightPresets.ALL) {
            Field field = PulsarConfig.DynamicLights.class.getField(setting.field());
            assertEquals(int.class, field.getType());
            var range = field.getAnnotation(net.minecraftforge.common.config.Config.RangeInt.class);
            int defaultValue = field.getInt(new PulsarConfig.DynamicLights());
            assertNotNull(setting.find(defaultValue), setting.field() + " default is a preset");
            for (var preset : setting.presets())
                assertTrue(preset.value() >= range.min() && preset.value() <= range.max(), preset.toString());
        }
    }

}
