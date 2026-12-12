/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.client;

import java.lang.reflect.Field;
import java.util.Map;

import com.sumirelabs.pulsar.config.DynamicLightPresets;

import net.minecraft.client.resources.I18n;
import net.minecraftforge.common.config.ConfigCategory;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;
import net.minecraftforge.fml.client.config.GuiConfig;
import net.minecraftforge.fml.client.config.GuiConfigEntries;
import net.minecraftforge.fml.client.config.IConfigElement;

/**
 * Forge config screen entry that cycles a numeric dynamic light setting through its named presets. The config file
 * keeps the number.
 */
public final class PresetConfigEntry extends GuiConfigEntries.ButtonEntry {

    private final DynamicLightPresets.Setting setting;
    private final int before;
    private int current;

    public PresetConfigEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
        super(screen, entries, element);
        setting = DynamicLightPresets.ALL.stream().filter(candidate -> candidate.field().equals(element.getName()))
            .findFirst().orElseThrow();
        before = parse(element.get());
        current = before;
        btnValue.enabled = enabled();
        updateValueButtonText();
    }

    /** Attaches this entry to the preset fields of {@code pulsar.cfg}. Failure leaves the plain number fields. */
    public static void install() {
        try {
            Field configs = ConfigManager.class.getDeclaredField("CONFIGS");
            configs.setAccessible(true);
            for (Configuration config : ((Map<?, Configuration>) configs.get(null)).values()) {
                if (!config.getConfigFile().getName().equals("pulsar.cfg")
                    || !config.hasCategory("general.dynamiclights"))
                    continue;
                ConfigCategory category = config.getCategory("general.dynamiclights");
                for (DynamicLightPresets.Setting setting : DynamicLightPresets.ALL) {
                    Property property = category.get(setting.field());
                    if (property != null)
                        property.setConfigEntryClass(PresetConfigEntry.class);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            com.sumirelabs.pulsar.Pulsar.LOGGER.warn("Cannot show dynamic light presets in the Forge config screen",
                failure);
        }
    }

    static String label(DynamicLightPresets.Setting setting, int value) {
        DynamicLightPresets.Preset preset = setting.find(value);
        return preset == null
            ? I18n.format("pulsar.options.preset.custom", value)
            : I18n.format("pulsar.options.preset." + preset.name());
    }
    private static int parse(Object value) {
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    @Override
    public void updateValueButtonText() {
        btnValue.displayString = label(setting, current);
    }
    @Override
    public void valueButtonPressed(int slotIndex) {
        if (enabled())
            current = setting.next(current);
    }
    @Override
    public boolean isDefault() {
        return current == parse(configElement.getDefault());
    }
    @Override
    public void setToDefault() {
        if (enabled()) {
            current = parse(configElement.getDefault());
            updateValueButtonText();
        }
    }
    @Override
    public boolean isChanged() {
        return current != before;
    }
    @Override
    public void undoChanges() {
        if (enabled()) {
            current = before;
            updateValueButtonText();
        }
    }
    @Override
    public boolean saveConfigElement() {
        if (!enabled() || !isChanged())
            return false;
        configElement.set(current);
        return configElement.requiresMcRestart();
    }
    @Override
    public Integer getCurrentValue() {
        return current;
    }
    @Override
    public Integer[] getCurrentValues() {
        return new Integer[]{current};
    }

}
