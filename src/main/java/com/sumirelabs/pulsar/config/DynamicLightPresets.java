/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.config;

import java.util.List;

/**
 * Named presets for the numeric dynamic light settings. {@code pulsar.cfg} keeps the numbers; the option screens
 * show these names, and any other number appears as a custom value.
 */
public final class DynamicLightPresets {

    /** One preset: a name shown on screen and the value written to the config. */
    public record Preset(String name, int value) {
    }

    /**
     * Presets for one config field.
     *
     * @param field  the {@link PulsarConfig.DynamicLights} field name, which is also its {@code pulsar.cfg} key
     * @param option the option name used for translation keys
     */
    public record Setting(String field, String option, List<Preset> presets) {

        /** The preset whose value is {@code value}, or {@code null} for a custom value. */
        public Preset find(int value) {
            for (Preset preset : presets)
                if (preset.value == value)
                    return preset;
            return null;
        }
        /** The value after {@code value}; a custom value moves to the first preset. */
        public int next(int value) {
            Preset current = find(value);
            return presets.get(current == null ? 0 : (presets.indexOf(current) + 1) % presets.size()).value;
        }

    }

    public static final Setting UPDATE_INTERVAL = new Setting("updateIntervalTicks", "update_interval",
        List.of(new Preset("REALTIME", 1), new Preset("FAST", 2), new Preset("SLOW", 10)));
    public static final Setting TNT_LIGHTING = new Setting("tntLightingQuality", "tnt_flash",
        List.of(new Preset("OFF", 0), new Preset("SIMPLE", 1), new Preset("FANCY", 2)));
    public static final Setting CREEPER_LIGHTING = new Setting("creeperLightingQuality", "creeper_flash",
        List.of(new Preset("OFF", 0), new Preset("SIMPLE", 1), new Preset("FANCY", 2)));
    public static final List<Setting> ALL = List.of(UPDATE_INTERVAL, TNT_LIGHTING, CREEPER_LIGHTING);

    private DynamicLightPresets() {}

}
