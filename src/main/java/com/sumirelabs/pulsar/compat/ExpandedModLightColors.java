/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Registry and state names taken from a dump of every lit block state in a 244-mod 1.12.2 pack.
 * Hues follow the blocks' textures. Presets define chromaticity while preserving native emission.
 */
package com.sumirelabs.pulsar.compat;

import java.util.function.BiConsumer;
import java.util.function.Function;

import com.sumirelabs.pulsar.rgb.RgbDefaultPalette;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.ResourceLocation;

/** Presets for mods first covered by the lit-block audit. */
final class ExpandedModLightColors {

    private ExpandedModLightColors() {}

    static void registerDefaults(Function<ResourceLocation, Block> lookup, BiConsumer<IBlockState, Integer> output) {
        registerMagic(lookup, output);
        registerWorlds(lookup, output);
        registerDecor(lookup, output);
        // Luminous fluids whose textures carry their color under a white fluid tint.
        hue(lookup, output, 0xFA3, "ic2:pahoehoe_lava");
        hue(lookup, output, 0x0AF, "extrabotany:fluidedmana");
        hue(lookup, output, 0xF90, "tconstruct:blazing_blood");
        hue(lookup, output, 0xBDF, "arsmagica2:liquid_essence_block");
        hue(lookup, output, 0x74F, "cyclicmagic:poison");
        hue(lookup, output, 0xF61, "cyclicmagic:amber");
        hue(lookup, output, 0xFC5, "cyclicmagic:biomass");
        hue(lookup, output, 0x70F, "cyclicmagic:crystal");
    }

    private static void registerMagic(Function<ResourceLocation, Block> lookup,
        BiConsumer<IBlockState, Integer> output) {
        // Per-aspect blocks follow Thaumcraft's crystals; mixed, primal and eldritch ones stay white.
        for (String aspect : ModLightColors.ASPECTS) {
            int hue = ModLightColors.aspectHue(aspect);
            hue(lookup, output, hue, "thaumicfracture:" + aspect + "_void_crystal",
                "thaumicfracture:infused_void_stone_" + aspect);
            // KAMI has elemental fires for the six primal aspects only.
            if (!aspect.equals("vitium"))
                hue(lookup, output, hue, "kami:elemental_fire_" + aspect);
        }
        hue(lookup, output, 0x6AF, "thaumicwonders:vis_capacitor");
        hue(lookup, output, 0xF9F, "thaumicwonders:flux_capacitor");
        hue(lookup, output, 0xF61, "thaumictinkerer:energetic_nitor");
        hue(lookup, output, 0xBFE, "crimsonrevelations:ethereal_bloom");
        hue(lookup, output, 0xEFB, "planarartifice:glass_light");

        hue(lookup, output, 0xF33, "bloodmagic:blood_light");
        hue(lookup, output, 0xF42, "bloodmagic:dimensional_portal");
        // Demon will lights follow the will fluids' tints.
        ModLightColors.register(lookup, output, "bloodmagic:demon_light",
            state -> switch (String.valueOf(ModLightColors.namedProperty(state, "type"))) {
                case "raw" -> 0x5FF;
                case "corrosive" -> 0x6F5;
                case "destructive" -> 0xFD5;
                case "vengeful" -> 0xF57;
                case "steadfast" -> 0xB5F;
                default -> null;
            });

        // Astral Sorcery's illuminator flares are dyed; its crystals render near white.
        ModLightColors.register(lookup, output, "astralsorcery:blockflarelight",
            state -> ModLightColors.namedDyeColor(state, "color", ""));
        ModLightColors.register(lookup, output, "astralsorcery:blockcustomflower",
            state -> "glow_flower".equals(ModLightColors.namedProperty(state, "flower")) ? 0xCF9 : null);

        hue(lookup, output, 0xEFB, "legendgear:starbeam_torch");
        ModLightColors.register(lookup, output, "legendgear:mystic_shrub",
            state -> switch (String.valueOf(ModLightColors.namedProperty(state, "type"))) {
                case "plain" -> 0xBFF;
                case "charged" -> 0xFD9;
                case "cut" -> 0xAFF;
                default -> null;
            });
        hue(lookup, output, 0x28F, "naturalpledge:aqua_glass", "naturalpledge:aqua_pane");
        ModLightColors.register(lookup, output, "naturalpledge:storage",
            state -> "aquamarine".equals(ModLightColors.namedProperty(state, "type")) ? 0x28F : null);
        hue(lookup, output, 0xF22, "naturalpledge:circuit_leaves", "naturalpledge:circuit_log",
            "naturalpledge:circuit_planks", "naturalpledge:circuit_sapling");

        hue(lookup, output, 0x2CF, "cyclicmagic:fire_frost");
        hue(lookup, output, 0xC3F, "cyclicmagic:fire_dark");
        hue(lookup, output, 0x4AF, "mystcraft:blockcrystal");
        hue(lookup, output, 0xAFF, "moremystcraft:nexus_controller");
    }

    private static void registerWorlds(Function<ResourceLocation, Block> lookup,
        BiConsumer<IBlockState, Integer> output) {
        // More Planets names each glowing ice after a dye; "silver" is light gray.
        for (EnumDyeColor dye : EnumDyeColor.values())
            hue(lookup, output, RgbDefaultPalette.glassTransmittance(dye),
                "moreplanets:" + dye.getName() + "_glowing_hardened_ice");
        hue(lookup, output, 0x9BF, "moreplanets:dungeon_glowstone");
        hue(lookup, output, 0xA8F, "moreplanets:infected_purlonite_torch", "moreplanets:infected_purlonite_crystal");
        hue(lookup, output, 0xA7F, "moreplanets:infected_purlonite_lava_fluid");
        hue(lookup, output, 0x6F1, "moreplanets:nuclear_waste_fluid");
        hue(lookup, output, 0xF53, "moreplanets:infected_torch");
        hue(lookup, output, 0xFA9, "moreplanets:infected_sea_lantern");
        hue(lookup, output, 0x9DF, "moreplanets:electrical_fire");
        hue(lookup, output, 0xB9F, "moreplanets:vein_portal");
        hue(lookup, output, 0x511, "moreplanets:fronos_redstone_ore", "moreplanets:infected_redstone_ore");
        // Only the lit furnace states emit.
        hue(lookup, output, 0xDCA, "moreplanets:infected_furnace", "moreplanets:terrastone_furnace");
        hue(lookup, output, 0xBDF, "moreplanets:terrapuff_herb");
        hue(lookup, output, 0x8BF, "moreplanets:terrashroom");
        hue(lookup, output, 0xF42, "moreplanets:vealium_vines");

        hue(lookup, output, 0xF82, "nyx:meteorite_rock_hot");
        hue(lookup, output, 0xCEF, "nyx:frezarite_rock");
        hue(lookup, output, 0xF41, "nyx:kreknorite_rock");
        hue(lookup, output, 0xBDF, "nyx:cyber_crystal");
        hue(lookup, output, 0x7FE, "vs_world:valkyrium_ore");
        hue(lookup, output, 0xF61, "conarm:soft_obsidian");
        hue(lookup, output, 0xCFA, "oe:sea_pickle");
    }

    private static void registerDecor(Function<ResourceLocation, Block> lookup,
        BiConsumer<IBlockState, Integer> output) {
        hue(lookup, output, 0xFDB, "sakura:stone_lantern", "sakura:cobblestone_lantern",
            "sakura:mossy_stone_lantern", "sakura:white_lantern", "sakura:andon");
        hue(lookup, output, 0xF43, "sakura:red_lantern");
        hue(lookup, output, 0xFCA, "sakura:bamboo_lantern", "sakura:campfire_lit", "sakura:campfire_pot_lit");
        hue(lookup, output, 0x8AF, "sakura:kitunebi");
        hue(lookup, output, 0xFCD, "sakura:sakuraleaves");

        hue(lookup, output, 0xDA8, "tofucraft:tofutorch_kinu", "tofucraft:tofutorch_momen",
            "tofucraft:tofutorch_ishi", "tofucraft:tofutorch_metal", "tofucraft:tofutorch_zunda",
            "darkutils:sneaky_torch", "torchmaster:mega_torch");
        hue(lookup, output, 0xDCA, "tofucraft:saltfurnace_lit", "tofucraft:tfoven_lit");
        hue(lookup, output, 0xFC2, "torchmaster:feral_flare_lantern", "torchmaster:invisible_light");

        ModLightColors.register(lookup, output, "darkutils:monolith",
            state -> switch (String.valueOf(ModLightColors.namedProperty(state, "variant"))) {
                case "exp" -> 0xBF3;
                case "spawning" -> 0xF04;
                default -> null;
            });
        hue(lookup, output, 0x72B, "darkutils:ender_hopper", "darkutils:ender_pearl_hopper");
        hue(lookup, output, 0x0FF, "openblocks:projector");
        hue(lookup, output, 0x9EF, "threng:big_assembler");
    }

    private static void hue(Function<ResourceLocation, Block> lookup, BiConsumer<IBlockState, Integer> output,
        int color, String... ids) {
        for (String id : ids)
            ModLightColors.register(lookup, output, id, state -> color);
    }

}
