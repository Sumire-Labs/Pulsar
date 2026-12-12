/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import org.embeddedt.embeddium.impl.gui.framework.TextComponent;
import org.taumc.celeritas.api.OptionGUIConstructionEvent;
import org.taumc.celeritas.api.options.OptionIdentifier;
import org.taumc.celeritas.api.options.control.CyclingControl;
import org.taumc.celeritas.api.options.control.TickBoxControl;
import org.taumc.celeritas.api.options.structure.*;

import com.sumirelabs.pulsar.Reference;
import com.sumirelabs.pulsar.config.DynamicLightPresets;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.dynamic.DynamicLights;
import com.sumirelabs.pulsar.rgb.RgbTintBlendMode;

import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;

/**
 * Adds a Pulsar page to Celeritas' video settings. Loaded only when Celeritas is installed: the bindings write
 * {@link PulsarConfig} directly and Celeritas saves them to {@code config/pulsar.cfg} when the player applies them.
 */
public final class CeleritasOptionPage {

    private static final String KEY = "pulsar.options.";
    private static final OptionStorage<Void> STORAGE = new OptionStorage<>() {

        @Override
        public Void getData() {
            return null;
        }
        @Override
        public void save() {
            ConfigManager.sync(Reference.MOD_ID, Config.Type.INSTANCE);
        }

    };

    private CeleritasOptionPage() {}

    public static void register() {
        OptionGUIConstructionEvent.BUS.addListener(event -> {
            try {
                pages().forEach(event::addPage);
            } catch (RuntimeException | LinkageError failure) {
                // A Celeritas API change must cost only this page, not the video settings screen.
                com.sumirelabs.pulsar.Pulsar.LOGGER.error("Cannot add Pulsar to the Celeritas options", failure);
            }
        });
    }

    static List<OptionPage> pages() {
        var general = OptionGroup.createBuilder().setId(OptionIdentifier.create(Reference.MOD_ID, "group_general"))
            .add(cycling("lighting_mode", PulsarConfig.LightingMode.class, PulsarConfig.LightingMode.values(),
                (unused, value) -> {
                    PulsarConfig.lightingMode = value;
                    PulsarConfig.lightingModeSelected = true;
                }, () -> PulsarConfig.lightingMode).setImpact(OptionImpact.MEDIUM)
                .setFlags(OptionFlag.REQUIRES_GAME_RESTART).build())
            .add(cycling("rgb_blend_mode", RgbTintBlendMode.class, RgbTintBlendMode.values(),
                (unused, value) -> PulsarConfig.rgbBlendMode = value, () -> PulsarConfig.rgbBlendMode)
                .setEnabledPredicate(RgbMixinSelection::rgbEnabled).build())
            .build();
        var lights = PulsarConfig.dynamicLights;
        var dynamic = OptionGroup.createBuilder()
            .setId(OptionIdentifier.create(Reference.MOD_ID, "group_dynamic_lights"))
            .add(toggle("dynamic_lights", (unused, value) -> lights.enabled = value, () -> lights.enabled)
                .setImpact(OptionImpact.MEDIUM).setFlags(OptionFlag.REQUIRES_GAME_RESTART).build())
            .add(cycling("dynamic_lights_mode", DynamicLights.Mode.class,
                new DynamicLights.Mode[]{DynamicLights.Mode.VISUAL, DynamicLights.Mode.GAMEPLAY},
                (unused, value) -> lights.mode = value,
                () -> lights.mode == DynamicLights.Mode.OFF ? DynamicLights.Mode.VISUAL : lights.mode)
                .setFlags(OptionFlag.REQUIRES_GAME_RESTART).build())
            .add(preset(DynamicLightPresets.UPDATE_INTERVAL, (unused, value) -> lights.updateIntervalTicks = value,
                () -> lights.updateIntervalTicks).setImpact(OptionImpact.MEDIUM).build())
            .add(toggle("player_sources", (unused, value) -> lights.playerLightSources = value,
                () -> lights.playerLightSources).build())
            .add(toggle("entity_sources", (unused, value) -> lights.entityLightSources = value,
                () -> lights.entityLightSources).setImpact(OptionImpact.MEDIUM).build())
            .add(toggle("block_entity_sources", (unused, value) -> lights.blockEntityLightSources = value,
                () -> lights.blockEntityLightSources).setImpact(OptionImpact.MEDIUM).build())
            .add(toggle("water_extinguishes", (unused, value) -> lights.extinguishTorchesInWater = value,
                () -> lights.extinguishTorchesInWater).build())
            .add(preset(DynamicLightPresets.TNT_LIGHTING, (unused, value) -> lights.tntLightingQuality = value,
                () -> lights.tntLightingQuality).build())
            .add(preset(DynamicLightPresets.CREEPER_LIGHTING,
                (unused, value) -> lights.creeperLightingQuality = value, () -> lights.creeperLightingQuality)
                .build())
            .build();
        return List.of(
            new OptionPage(OptionIdentifier.create(Reference.MOD_ID, "page_lighting"),
                TextComponent.translatable(KEY + "page.lighting"), List.of(general)),
            new OptionPage(OptionIdentifier.create(Reference.MOD_ID, "page_dynamic_lights"),
                TextComponent.translatable(KEY + "page.dynamic_lights"), List.of(dynamic)));
    }

    private static <T> OptionImpl.Builder<Void, T> option(Class<T> type, String name) {
        return OptionImpl.createBuilder(type, STORAGE).setId(OptionIdentifier.create(Reference.MOD_ID, name, type))
            .setName(TextComponent.translatable(KEY + name))
            .setTooltip(TextComponent.translatable(KEY + name + ".tooltip"));
    }
    private static OptionImpl.Builder<Void, Boolean> toggle(String name, BiConsumer<Void, Boolean> set,
        Supplier<Boolean> get) {
        return option(Boolean.class, name).setControl(TickBoxControl::new).setBinding(set, unused -> get.get());
    }
    /** Cycles a numeric setting through its presets; a custom value from the config stays selectable. */
    private static OptionImpl.Builder<Void, Integer> preset(DynamicLightPresets.Setting setting,
        BiConsumer<Void, Integer> set, Supplier<Integer> get) {
        var values = new ArrayList<Integer>();
        setting.presets().forEach(preset -> values.add(preset.value()));
        if (setting.find(get.get()) == null)
            values.add(get.get());
        var names = values.stream().map(value -> {
            var preset = setting.find(value);
            return preset == null
                ? TextComponent.translatable(KEY + "preset.custom", value)
                : TextComponent.translatable(KEY + "preset." + preset.name());
        }).toArray(TextComponent[]::new);
        return option(Integer.class, setting.option())
            .setControl(option -> new CyclingControl<>(option, values.toArray(Integer[]::new), names))
            .setBinding(set, unused -> get.get());
    }
    private static <E extends Enum<E>> OptionImpl.Builder<Void, E> cycling(String name, Class<E> type, E[] values,
        BiConsumer<Void, E> set, Supplier<E> get) {
        var names = Arrays.stream(values).map(value -> TextComponent.translatable(KEY + name + "." + value.name()))
            .toArray(TextComponent[]::new);
        return option(type, name).setControl(option -> new CyclingControl<>(option, values, names))
            .setBinding(set, unused -> get.get());
    }

}
