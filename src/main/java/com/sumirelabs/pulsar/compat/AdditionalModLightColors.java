/* SPDX-License-Identifier: LGPL-3.0-only
 * Registry/state names checked against 1.12.2 mod sources and release assets.
 * Presets define chromaticity while preserving native emission.
 */
package com.sumirelabs.pulsar.compat;

import java.util.function.BiConsumer;
import java.util.function.Function;

import com.sumirelabs.pulsar.rgb.RgbDefaultPalette;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.ResourceLocation;

/** Additional optional mod source hues; never creates emission or changes native on/off logic. */
final class AdditionalModLightColors {

    private AdditionalModLightColors() {}

    static void registerDefaults(Function<ResourceLocation, Block> lookup, BiConsumer<IBlockState, Integer> output) {
        registerAuditedDefaults(lookup, output);
        registerCoverageGaps(lookup, output);
        // MIA's redstone lantern is switched by redstone; its flame is a warm white.
        hue(lookup, output, 0xFCA, "advancedrocketry:thermitetorch", "rustic:lantern_wood", "mia:torch_gold",
            "mia:redstone_lantern");
        hue(lookup, output, 0xF83, "endreborn:block_end_magma", "iceandfire:dragonforge_fire_core");
        hue(lookup, output, 0xC9F, "endreborn:block_purpur_lamp", "thaumadditions:taintkin_lit");
        hue(lookup, output, 0x8DF, "iceandfire:dread_torch", "iceandfire:dragonforge_ice_core",
            "integrateddynamics:menril_torch", "integrateddynamics:menril_torch_stone");
        hue(lookup, output, 0x8F8, "nuclearcraft:tritium_lamp");
        hue(lookup, output, 0xFC7, "thaumadditions:amber_lamp");
        // This release registers one stone block; ancient_light is a model/state name.
        ModLightColors.register(lookup, output, "thaumicaugmentation:stone", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "ta_stone_type"))) {
            case "ancient_light" -> 0xBDF;
            case "stone_crusted_glowing" -> 0xC9F;
            default -> null;
        });

        ModLightColors.register(lookup, output, "techguns:lamp0", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "lamp_type"))) {
            case "yellow", "yellow_lantern" -> 0xFCA;
            case "white", "white_lantern" -> 0xFFF;
            default -> null;
        });

        // Random Things' lapis lamp deliberately emits only on the client. Its native
        // contextual light value still decides whether it illuminates a server world.
        hue(lookup, output, 0x58F, "randomthings:lapislamp");
        hue(lookup, output, 0xFFF, "randomthings:quartzlamp");
        ModLightColors.register(lookup, output, "randomthings:rainbowlamp", state -> {
            EnumDyeColor dye = ModLightColors.dye(state);
            return dye == null ? null : RgbDefaultPalette.glassTransmittance(dye);
        });

        // Model names such as lampblock/floorlamp are not Simply Light registry IDs.
        // Inverted lamps keep their own contextual redstone/on property behavior.
        hue(lookup, output, 0xFFF, "simplylight:illuminant_block", "simplylight:illuminant_block_on",
            "simplylight:illuminant_slab", "simplylight:illuminant_panel", "simplylight:edge_light",
            "simplylight:rodlamp", "simplylight:lightbulb", "simplylight:wall_lamp");

        hue(lookup, output, 0x8DF, "theaurorian:moontemplelamp");
        hue(lookup, output, 0xFEB, "theaurorian:moontorch");
        hue(lookup, output, 0xDAF, "theaurorian:mushroomcrystal");
        hue(lookup, output, 0xDA8, "theaurorian:silentwoodtorch");
        hue(lookup, output, 0x2AF, "theaurorian:runestonelamp");
        hue(lookup, output, 0x1BF, "theaurorian:darkstonelamp");

        hue(lookup, output, 0xFE8, "aether_legacy:ambrosium_torch");
        // Dungeon traps disguise themselves as the same stones.
        for (String id : new String[]{"aether_legacy:dungeon_block", "aether_legacy:locked_dungeon_block",
            "aether_legacy:dungeon_trap"})
            ModLightColors.register(lookup, output, id, state -> switch (String.valueOf(
                ModLightColors.namedProperty(state, "aether_legacy_dungeon_stone"))) {
                case "sentry_stone" -> 0xFC7;
                case "light_angelic_stone" -> 0xFED;
                case "light_hellfire_stone" -> 0xFA6;
                default -> null;
            });
        hue(lookup, output, 0xBDF, "lost_aether:light_gale_stone", "lost_aether:locked_light_gale_stone");
        hue(lookup, output, 0xFCA, "betternether:cincinnasite_lantern");
        hue(lookup, output, 0xFFF, "xtones:lamp_flat");

        // Journey normalizes its legacy camel-case registry names to lower case.
        hue(lookup, output, 0xF88, "journey:bloodlamp", "journey:bloodcatalyst");
        hue(lookup, output, 0xF83, "journey:boilinglamp", "journey:nethiclamp");
        hue(lookup, output, 0x8F8, "journey:corbalamp");
        hue(lookup, output, 0xFFF, "journey:cloudialamp");
        hue(lookup, output, 0x8DF, "journey:frozenlamp", "journey:depths_lamp", "journey:depthslight");
        hue(lookup, output, 0xC9F, "journey:terranialamp");
        hue(lookup, output, 0xDA8, "journey:dungeonlamp", "journey:dungeonlampstairs", "journey:dungeonlampfence");
        // Runes and the ancient obelisk's model are gold; the obelisk block is orange red.
        hue(lookup, output, 0xFD3, "journey:euca_runic_bricks", "journey:euca_square_runic_bricks",
            "journey:euca_runic_lamp", "journey:ancient_stone_runic_0", "journey:ancient_stone_runic_1",
            "journey:ancient_stone_runic_2", "journey:ancient_stone_runic_3", "journey:ancient_obelisk");
        hue(lookup, output, 0xF64, "journey:obelisk");

        // Unseen's Nether Backport retains its native level-10 soul lights.
        hue(lookup, output, 0x8DF, "nb:soul_torch", "nb:soul_lantern", "nb:soul_fire");
        hue(lookup, output, 0xFC7, "nb:shroom_light");
        hue(lookup, output, 0xFCA, "da:fire_stone_lit", "da:aza_vines_berries");
        // The farum lantern's model uses the yellow lightning lantern texture.
        hue(lookup, output, 0xFE8, "da:farum_lantern");

        // Wild Caves 4 1.0.1 registers every glowing plant as one cap block: types 0-5 are
        // glowcaps and gloweed, 6-9 iceshrooms. Hues are the average texture colors.
        ModLightColors.register(lookup, output, "wildcaves4:cap", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "type"))) {
            case "0", "1", "2", "3", "4", "5" -> 0x7F5;
            case "6", "7", "8", "9" -> 0x5BF;
            default -> null;
        });
    }

    /** Additional native emitters found by auditing 1.12.2 registrations and emission implementations. */
    private static void registerAuditedDefaults(Function<ResourceLocation, Block> lookup,
        BiConsumer<IBlockState, Integer> output) {
        hue(lookup, output, 0xF44, "actuallyadditions:block_crystal_cluster_redstone");
        hue(lookup, output, 0x48F, "actuallyadditions:block_crystal_cluster_lapis");
        hue(lookup, output, 0x6DF, "actuallyadditions:block_crystal_cluster_diamond");
        hue(lookup, output, 0x6F8, "actuallyadditions:block_crystal_cluster_emerald");
        hue(lookup, output, 0xFFF, "actuallyadditions:block_crystal_cluster_iron",
            "actuallyadditions:block_crystal_cluster_coal");
        hue(lookup, output, 0xFCA, "actuallyadditions:block_grinder", "actuallyadditions:block_grinder_double");
        hue(lookup, output, 0x8FA, "actuallyadditions:block_item_repairer");
        hue(lookup, output, 0x8DF, "biomesoplenty:blue_fire", "iceandfire:dread_portal");
        hue(lookup, output, 0xFC7, "iceandfire:myrmex_desert_biolight");
        hue(lookup, output, 0x8FA, "iceandfire:myrmex_jungle_biolight");

        ModLightColors.register(lookup, output, "botania:dreamwood",
            state -> "glimmering".equals(ModLightColors.namedProperty(state, "variant")) ? 0x08F : null);
        hue(lookup, output, 0x611, "botania:animatedTorch");
        hue(lookup, output, 0xF83, "tconstruct:firewood", "tconstruct:firewood_slab",
            "tconstruct:firewood_stairs", "tconstruct:lavawood_stairs");

        hue(lookup, output, 0xFCA, "rustic:candle", "rustic:candle_double", "rustic:candle_lever",
            "rustic:candle_gold", "rustic:candle_double_gold", "rustic:candle_lever_gold",
            "rustic:candle_silver", "rustic:candle_double_silver", "rustic:candle_lever_silver",
            "rustic:iron_lantern", "rustic:golden_lantern", "rustic:silver_lantern");
        for (String id : new String[]{"randomthings:luminousblock", "randomthings:luminousstainedbrick",
            "randomthings:translucentluminousblock"})
            ModLightColors.register(lookup, output, id, state -> {
                EnumDyeColor dye = ModLightColors.dye(state);
                return dye == null ? null : RgbDefaultPalette.glassTransmittance(dye);
            });
        hue(lookup, output, 0xF83, "randomthings:blazingfire");

        hue(lookup, output, 0xFCA, "quark:blaze_rod");
        hue(lookup, output, 0xFD3, "quark:glowstone_dust_block");
        hue(lookup, output, 0xF83, "quark:magma_bricks", "quark:magma_bricks_slab",
            "quark:magma_bricks_slab_double", "quark:magma_bricks_stairs");

        hue(lookup, output, 0xFCA, "thaumcraft:cinderpearl", "thaumcraft:lamp_arcane",
            "thaumcraft:lamp_fertility", "thaumcraft:lamp_growth");
        hue(lookup, output, 0xBDF, "thaumcraft:shimmerleaf", "thaumcraft:log_silverwood");
        hue(lookup, output, 0xC9F, "thaumcraft:vishroom", "thaumcraft:taint_fibre", "thaumcraft:vis_battery");
        hue(lookup, output, 0xF83, "thaumcraft:infernal_furnace", "thaumcraft:smelter_basic",
            "thaumcraft:smelter_thaumium", "thaumcraft:smelter_void", "thaumadditions:adaminite_smelter",
            "thaumadditions:mithminite_smelter", "thaumadditions:mithrillium_smelter");
        hue(lookup, output, 0xC9F, "thaumicaugmentation:taint_flower", "thaumicaugmentation:strange_crystal",
            "thaumicaugmentation:rift_barrier");
        hue(lookup, output, 0xBDF, "thaumicaugmentation:obelisk");
        hue(lookup, output, 0x8F8, "twilightforest:moonworm");
        hue(lookup, output, 0xFE8, "aether_legacy:quicksoil_glass");
        hue(lookup, output, 0xFCA, "betternether:cincinnasite_fire_bowl", "betternether:cincinnasite_forge");
        hue(lookup, output, 0xCF7, "betternether:lucis_mushroom", "betternether:lucis_spore");
        hue(lookup, output, 0xC9F, "nb:cry_obi", "nb:respawn_anchor");
        hue(lookup, output, 0x8DF, "theaurorian:mysticalbarrier", "theaurorian:aurorianportal");
        hue(lookup, output, 0xFDF, "theaurorian:crystal");
        hue(lookup, output, 0xF83, "theaurorian:aurorianfurnacelit");
        hue(lookup, output, 0xBDF, "da:cold_brick_lamp", "da:frost_icicle");
        hue(lookup, output, 0x8F8, "journey:bog_shrooms_small", "journey:bog_shroom_tall");
        hue(lookup, output, 0xC9F, "journey:enchanted_shrooms_small", "journey:enchanted_shroom_tall",
            "journey:tallterramushroom");
        hue(lookup, output, 0xFFF, "journey:cloudiabrick", "journey:cloudiawall", "journey:cloudiatile");
        hue(lookup, output, 0xB5F, "journey:cloudialeaves");
        // Only fluids with native luminosity receive a source preset. Potion colors
        // and tank contents are contextual and cannot be represented by one hue.
        hue(lookup, output, 0xF22, "thermalfoundation:fluid_redstone");
        hue(lookup, output, 0x4FB, "thermalfoundation:fluid_ender");
        hue(lookup, output, 0xF83, "thermalfoundation:fluid_pyrotheum");
        hue(lookup, output, 0x48F, "thermalfoundation:fluid_mana");
        hue(lookup, output, 0x9F4, "taiga:tiberium_block", "taiga:tiberium_ore");
        hue(lookup, output, 0xDBF, "taiga:prometheum_block", "taiga:prometheum_ore");

    }

    /** Lit blocks of covered mods that still lacked a preset. Found by dumping every lit state of a
     * large 1.12.2 pack and by reading the sources of covered mods outside it; hues follow textures. */
    private static void registerCoverageGaps(Function<ResourceLocation, Block> lookup,
        BiConsumer<IBlockState, Integer> output) {
        // Thermal Foundation's other glowing metals, and the ores that release its luminous fluids.
        for (String id : new String[]{"thermalfoundation:storage_alloy", "thermalfoundation:glass_alloy",
            "thermalfoundation:ore", "thermalfoundation:storage", "thermalfoundation:glass"})
            ModLightColors.register(lookup, output, id, state -> switch (String.valueOf(
                ModLightColors.namedProperty(state, "type"))) {
                case "lumium" -> 0xFF0;
                case "signalum" -> 0xF73;
                case "enderium" -> 0x5FF;
                case "mithril" -> 0x8DF;
                default -> null;
            });
        ModLightColors.register(lookup, output, "thermalfoundation:ore_fluid", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "type"))) {
            case "redstone" -> 0xF22;
            case "glowstone" -> 0xFC7;
            case "ender" -> 0x4FB;
            default -> null;
        });

        hue(lookup, output, 0xC6F, "thaumcraft:taint_feature");
        hue(lookup, output, 0x94F, "iceandfire:dragonforge_lightning_core");
        // Only the burning states emit.
        hue(lookup, output, 0xDCA, "betternether:netherrack_furnace", "tconstruct:seared_furnace_controller");
        ModLightColors.register(lookup, output, "embersconstruct:bloomery",
            state -> "true".equals(ModLightColors.namedProperty(state, "burning")) ? 0xDCA : null);
        ModLightColors.register(lookup, output, "arsmagica2:inscription_table",
            state -> "true".equals(ModLightColors.namedProperty(state, "tier_2")) ? 0xDA8 : null);
        hue(lookup, output, 0xFE6, "natura:nether_thorn_vines");
        hue(lookup, output, 0x9FB, "galacticraftplanets:cavern_vines");
        ModLightColors.register(lookup, output, "techguns:nethermetal",
            state -> "border_lava".equals(ModLightColors.namedProperty(state, "type")) ? 0xFCA : null);
        ModLightColors.register(lookup, output, "techguns:basicore",
            state -> "ore_uranium".equals(ModLightColors.namedProperty(state, "type")) ? 0x8F8 : null);
        hue(lookup, output, 0x5F1, "techguns:bioblob");

        ModLightColors.register(lookup, output, "biomesoplenty:coral",
            state -> "glowing".equals(ModLightColors.namedProperty(state, "variant")) ? 0xA7F : null);
        ModLightColors.register(lookup, output, "biomesoplenty:flower_0", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "variant"))) {
            case "glowflower" -> 0xFEB;
            case "burning_blossom" -> 0xF94;
            default -> null;
        });
        ModLightColors.register(lookup, output, "biomesoplenty:terrarium", state -> switch (String.valueOf(
            ModLightColors.namedProperty(state, "variant"))) {
            case "glowshroom" -> 0x6F4;
            case "nether" -> 0xF96;
            default -> null;
        });
        ModLightColors.register(lookup, output, "forestry:wood_pile",
            state -> "true".equals(ModLightColors.namedProperty(state, "active")) ? 0xF83 : null);

        hue(lookup, output, 0x8DF, "journey:icestone");
        hue(lookup, output, 0xA8F, "journey:fire");
        hue(lookup, output, 0xFC6, "journey:eucaportal");
        hue(lookup, output, 0xF83, "journey:boilingportal", "journey:incubator_lit");
        hue(lookup, output, 0x8EE, "journey:frozenportal");
        hue(lookup, output, 0xE8E, "journey:terraniaportal", "journey:cloudiaportal", "journey:terralight_lamp");
        hue(lookup, output, 0xF88, "journey:glowshroom_red", "journey:tall_glowshroom_red", "journey:bleedstoneore");
        hue(lookup, output, 0x8F8, "journey:glowshroom_green", "journey:tall_glowshroom_green");
        hue(lookup, output, 0x8BF, "journey:glowshroom_blue", "journey:tall_glowshroom_blue");
        hue(lookup, output, 0xB9F, "journey:smithstoneore");
        hue(lookup, output, 0x8AF, "journey:flairiumore", "journey:desore");
        hue(lookup, output, 0xFE9, "journey:senterianmellowlamp");
        hue(lookup, output, 0xF94, "journey:senterianguardianlamp");
        hue(lookup, output, 0xBF8, "journey:swamplamp", "journey:cavevine");

        // The Aurorian's molten metals draw colored textures without a fluid tint.
        hue(lookup, output, 0x6CF, "theaurorian:tamoltencerulean");
        hue(lookup, output, 0xA6F, "theaurorian:tamoltenauroriansteel");
        hue(lookup, output, 0xEF5, "taiga:triberium_block");
        hue(lookup, output, 0xFB5, "taiga:palladium_block", "taiga:palladium_ore");
        hue(lookup, output, 0xFB9, "taiga:aurorium_ore");
        hue(lookup, output, 0x5ED, "da:darkglow_lit_bricks", "da:darkglow_lit_decoration_bricks",
            "da:darkglow_pillar_lit", "da:darkglow_pillar_eye");
        hue(lookup, output, 0x3DC, "da:gaelon_crystal");
        hue(lookup, output, 0xE66, "da:coralite_lamp");

        // Charm's rune portal extends the vanilla end portal.
        hue(lookup, output, 0x7FB, "charm:rune_portal");
        hue(lookup, output, 0x611, "inspirations:redstone_charge");
        hue(lookup, output, 0xFC5, "embers:glow");
        hue(lookup, output, 0x6DF, "thaumadditions:puriflower");
        hue(lookup, output, 0x72B, "netherex:nether_portal");
        hue(lookup, output, 0xA5F, "endreborn:block_essence_ore");
        hue(lookup, output, 0x8DF, "integrateddynamics:menril_leaves");
    }

    private static void hue(Function<ResourceLocation, Block> lookup, BiConsumer<IBlockState, Integer> output,
        int color, String... ids) {
        for (String id : ids)
            ModLightColors.register(lookup, output, id, state -> color);
    }

}
