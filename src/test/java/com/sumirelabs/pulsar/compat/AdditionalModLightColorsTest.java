/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.compat;

import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.api.ColoredLightSource;
import com.sumirelabs.pulsar.rgb.DyePaletteReference;
import com.sumirelabs.pulsar.rgb.RgbLight;
import com.sumirelabs.pulsar.rgb.RgbLightAccess;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.IStringSerializable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Additional palette mappings with synthetic mod states")
class AdditionalModLightColorsTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static class Plain extends Block {

        Plain() {
            super(Material.ROCK);
        }

    }
    private static Map<IBlockState, Integer> colors(Map<String, Block> blocks) {
        Map<IBlockState, Integer> result = new IdentityHashMap<>();
        ModLightColors.registerDefaults(id -> blocks.get(id.toString()), result::put);
        return result;
    }
    private static final PropertyBool ON = PropertyBool.create("on");
    private static final PropertyInteger LEVEL = PropertyInteger.create("level", 0, 15);
    private static class ContextualLamp extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, ON, LEVEL);
        }
        @Override
        public int getLightValue(IBlockState state, IBlockAccess world, BlockPos pos) {
            return state.getValue(ON) ? state.getValue(LEVEL) : 0;
        }

    }
    @Test
    void lookupTablePreservesFixtureOnOffAndContextualLevels() {
        for (String id : new String[]{"simplylight:illuminant_block", "simplylight:illuminant_block_on",
            "mia:redstone_lantern", "xtones:lamp_flat", "iceandfire:dragonforge_fire_core",
            "actuallyadditions:block_grinder", "actuallyadditions:block_item_repairer",
            "thaumcraft:vis_battery", "thaumcraft:smelter_basic", "nb:respawn_anchor",
            "betternether:cincinnasite_forge", "thermalfoundation:fluid_redstone"}) {
            Block lamp = new ContextualLamp();
            var registered = colors(Map.of(id, lamp));
            assertEquals(32, registered.size(), id);
            for (var state : lamp.getBlockState().getValidStates()) {
                int scalar = state.getLightValue(null, BlockPos.ORIGIN);
                for (boolean projected : new boolean[]{false, true}) {
                    int emitted = RgbLightAccess.effectiveEmission(RgbLight.normalize(registered.get(state)), scalar,
                        projected);
                    assertEquals(scalar, Math.max(emitted >> 8, Math.max(emitted >> 4 & 15, emitted & 15)), id);
                }
            }
        }
    }

    enum Stone implements IStringSerializable {

        CARVED_STONE, SENTRY_STONE, ANGELIC_STONE, LIGHT_ANGELIC_STONE, HELLFIRE_STONE, LIGHT_HELLFIRE_STONE;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<Stone> STONE = PropertyEnum.create("aether_legacy_dungeon_stone", Stone.class);
    private static class DungeonStone extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, STONE);
        }

    }
    @Test
    void aetherUsesSerializedVariantsInsteadOfInventingModelRegistryIds() {
        Block stone = new DungeonStone();
        var registered = colors(Map.of("aether_legacy:dungeon_block", stone));
        assertEquals(3, registered.size());
        assertEquals(0xFC7, registered.get(stone.getDefaultState().withProperty(STONE, Stone.SENTRY_STONE)));
        assertEquals(0xFED, registered.get(stone.getDefaultState().withProperty(STONE, Stone.LIGHT_ANGELIC_STONE)));
        assertEquals(0xFA6, registered.get(stone.getDefaultState().withProperty(STONE, Stone.LIGHT_HELLFIRE_STONE)));
        assertFalse(registered.containsKey(stone.getDefaultState().withProperty(STONE, Stone.ANGELIC_STONE)));
        assertTrue(colors(Map.of("aether_legacy:dungeon_block", new Plain())).isEmpty());
        assertTrue(colors(Map.of("aether_legacy:light_angelic_stone", new Plain(),
            "simplylight:lampblock", new Plain(), "simplylight:floorlamp", new Plain())).isEmpty());
    }

    private static final PropertyEnum<EnumDyeColor> COLOR = PropertyEnum.create("color", EnumDyeColor.class);
    private static class RainbowLamp extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, COLOR);
        }

    }
    @Test
    void rainbowLampTableSelectsDyeStatesAndRejectsUnrecognizedLayouts() {
        Block lamp = new RainbowLamp().setLightLevel(1);
        var registered = colors(Map.of("randomthings:rainbowlamp", lamp));
        assertEquals(16, registered.size());
        for (EnumDyeColor dye : EnumDyeColor.values())
            assertEquals(DyePaletteReference.color(dye),
                registered.get(lamp.getDefaultState().withProperty(COLOR, dye)));
        assertTrue(colors(Map.of("randomthings:rainbowlamp", new Plain())).isEmpty());
    }

    enum LampType implements IStringSerializable {

        YELLOW, WHITE, YELLOW_LANTERN, WHITE_LANTERN, UNKNOWN;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<LampType> LAMP_TYPE = PropertyEnum.create("lamp_type", LampType.class);
    private static class TechgunsLamp extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, LAMP_TYPE);
        }

    }
    @Test
    void techgunsLampAndLanternVariantsUseRegistryIdAndLeaveUnknownTypesAlone() {
        Block lamp = new TechgunsLamp().setLightLevel(1);
        var registered = colors(Map.of("techguns:lamp0", lamp));
        assertEquals(4, registered.size());
        assertEquals(0xFCA, registered.get(lamp.getDefaultState().withProperty(LAMP_TYPE, LampType.YELLOW_LANTERN)));
        assertEquals(0xFFF, registered.get(lamp.getDefaultState().withProperty(LAMP_TYPE, LampType.WHITE)));
        assertFalse(registered.containsKey(lamp.getDefaultState().withProperty(LAMP_TYPE, LampType.UNKNOWN)));
        assertTrue(colors(Map.of("techguns:lamp0", new Plain(), "techguns:lamp_white", new Plain())).isEmpty());
    }

    private static class CustomSource extends Plain implements ColoredLightSource {

        public int getColoredLightEmission(IBlockState state) {
            return 0x246;
        }

    }
    @Test
    void absentModsDarkBlocksAndCustomColorApisAreNotTurnedIntoNewSources() {
        assertTrue(colors(Map.of()).isEmpty());
        assertTrue(colors(Map.of("nb:soul_torch", new CustomSource())).isEmpty());
        for (String id : new String[]{"randomthings:lapislamp", "theaurorian:moontorch", "journey:bloodcatalyst"}) {
            Block dark = new Plain();
            int hue = colors(Map.of(id, dark)).get(dark.getDefaultState());
            for (boolean projected : new boolean[]{false, true})
                assertEquals(0, RgbLightAccess.effectiveEmission(RgbLight.normalize(hue), 0, projected));
        }
    }
    @Test
    void existingDefaultsKeepTheirColorsAndSoulLightsKeepTheirNativeStrength() {
        Block oldTorch = new Plain().setLightLevel(.9375f);
        Block soul = new Plain().setLightLevel(.7f);
        var registered = colors(Map.of("actuallyadditions:block_tiny_torch", oldTorch, "nb:soul_torch", soul));
        assertEquals(0xDA8, registered.get(oldTorch.getDefaultState()));
        int emitted = RgbLightAccess.effectiveEmission(RgbLight.normalize(registered.get(soul.getDefaultState())),
            soul.getDefaultState().getLightValue(), true);
        assertEquals(10, Math.max(emitted >> 8, Math.max(emitted >> 4 & 15, emitted & 15)));
    }

    enum AncientStone implements IStringSerializable {

        ANCIENT_LIGHT, STONE_CRUSTED_GLOWING, ANCIENT_STONE, UNKNOWN;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<AncientStone> TA_STONE = PropertyEnum.create("ta_stone_type", AncientStone.class);
    private static class AncientBlock extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, TA_STONE);
        }

    }
    @Test
    void augmentationTableSelectsLuminousVariantsOfConfiguredStone() {
        Block stone = new AncientBlock();
        var registered = colors(Map.of("thaumicaugmentation:stone", stone));
        assertEquals(2, registered.size());
        assertEquals(0xBDF, registered.get(stone.getDefaultState().withProperty(TA_STONE, AncientStone.ANCIENT_LIGHT)));
        assertEquals(0xC9F,
            registered.get(stone.getDefaultState().withProperty(TA_STONE, AncientStone.STONE_CRUSTED_GLOWING)));
        assertTrue(colors(Map.of("thaumicaugmentation:ancient_light", new Plain(),
            "thaumicaugmentation:stone", new Plain())).isEmpty());
    }

    // Wild Caves 4 has types 0-9; 10 and 11 stand in for types a later release might add.
    private static final PropertyInteger CAP_TYPE = PropertyInteger.create("type", 0, 11);
    private static class WildCavesCap extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, CAP_TYPE);
        }

    }
    @Test
    void wildCavesGlowcapsAreGreenAndIceshroomsBlueAtTheirConfiguredLevel() {
        Block cap = new WildCavesCap().setLightLevel(5F / 15F);
        var registered = colors(Map.of("wildcaves4:cap", cap));
        assertEquals(10, registered.size());
        for (int type = 0; type < 12; type++) {
            IBlockState state = cap.getDefaultState().withProperty(CAP_TYPE, type);
            if (type >= 10) {
                assertFalse(registered.containsKey(state), "type=" + type);
                continue;
            }
            assertEquals(type < 6 ? 0x7F5 : 0x5BF, registered.get(state), "type=" + type);
            for (boolean projected : new boolean[]{false, true})
                assertEquals(type < 6 ? 0x252 : 0x245,
                    RgbLightAccess.effectiveEmission(RgbLight.normalize(registered.get(state)), state.getLightValue(),
                        projected),
                    "type=" + type);
        }
        assertTrue(colors(Map.of("wildcaves4:cap", new Plain())).isEmpty());
        assertTrue(colors(Map.of("wildcaves4:cap", new CustomSource())).isEmpty());
    }
    @Test
    void idsThatNoReleaseRegistersGetNoPreset() {
        // Quark's panes are one crystal_pane block; Railcraft 1.12 and TAIGA never shipped the rest.
        for (String name : new String[]{"white", "red", "orange", "yellow", "green", "blue", "indigo", "violet",
            "black"})
            assertTrue(colors(Map.of("quark:crystal_" + name + "_pane", new Plain().setLightLevel(1))).isEmpty());
        assertTrue(colors(Map.of("railcraft:lantern", new Plain().setLightLevel(1),
            "taiga:seismodium_block", new Plain().setLightLevel(1),
            "taiga:bysmuid_block", new Plain().setLightLevel(1))).isEmpty());
    }
    @Test
    void huesFollowTheBlocksTextures() {
        Map<String, Integer> expected = Map.ofEntries(Map.entry("journey:ancient_stone_runic_0", 0xFD3),
            Map.entry("journey:euca_runic_lamp", 0xFD3), Map.entry("journey:ancient_obelisk", 0xFD3),
            Map.entry("journey:obelisk", 0xF64), Map.entry("journey:cloudialeaves", 0xB5F),
            Map.entry("journey:cloudiabrick", 0xFFF), Map.entry("theaurorian:crystal", 0xFDF),
            Map.entry("theaurorian:mushroomcrystal", 0xDAF), Map.entry("theaurorian:moontorch", 0xFEB),
            Map.entry("theaurorian:moontemplelamp", 0x8DF), Map.entry("theaurorian:runestonelamp", 0x2AF),
            Map.entry("theaurorian:darkstonelamp", 0x1BF), Map.entry("taiga:dilithium_ore", 0xBDD),
            Map.entry("mia:redstone_lantern", 0xFCA), Map.entry("enderio:block_cold_fire", 0xEC0),
            Map.entry("da:farum_lantern", 0xFE8), Map.entry("thaumcraft:crystal_vitium", 0x707),
            Map.entry("taiga:tiberium_ore", 0x9F4), Map.entry("nuclearcraft:glowing_mushroom", 0xFC3));
        expected.forEach((id, hue) -> {
            Block block = new Plain().setLightLevel(1);
            assertEquals(hue, colors(Map.of(id, block)).get(block.getDefaultState()), id);
        });
    }
    @Test
    void dungeonTrapsShareTheDungeonStonesTheyDisguiseAs() {
        Block trap = new DungeonStone();
        var registered = colors(Map.of("aether_legacy:dungeon_trap", trap));
        assertEquals(3, registered.size());
        assertEquals(0xFC7, registered.get(trap.getDefaultState().withProperty(STONE, Stone.SENTRY_STONE)));
        assertEquals(0xFA6, registered.get(trap.getDefaultState().withProperty(STONE, Stone.LIGHT_HELLFIRE_STONE)));
    }

    enum GapType implements IStringSerializable {

        GLOWFLOWER, BURNING_BLOSSOM, ENDERLOTUS, GLOWSHROOM, NETHER, MYSTIC, GLOWING, REDSTONE, GLOWSTONE, IRON,
        COKE_OVEN, ELECTRIC_LANTERN, FIRESTONE, BORDER_LAVA, ORE_URANIUM, JET_FLAME, ENCASED_JET_FLAME, TRANS,
        MUSHGLOOM, TORCHBERRY, ENDER, TIME, SORT;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<GapType> GAP_VARIANT = PropertyEnum.create("variant", GapType.class);
    private static final PropertyEnum<GapType> GAP_TYPE = PropertyEnum.create("type", GapType.class);
    private static class GapVariantBlock extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, GAP_VARIANT);
        }

    }
    private static class GapTypeBlock extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, GAP_TYPE);
        }

    }
    private static Map<GapType, Integer> gapColors(String id, Block block, PropertyEnum<GapType> property) {
        Map<GapType, Integer> result = new java.util.EnumMap<>(GapType.class);
        colors(Map.of(id, block)).forEach((state, hue) -> result.put(state.getValue(property), hue));
        return result;
    }
    @Test
    void multiPurposeBlocksColorOnlyTheirLuminousVariants() {
        assertEquals(Map.of(GapType.GLOWFLOWER, 0xFEB, GapType.BURNING_BLOSSOM, 0xF94),
            gapColors("biomesoplenty:flower_0", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.GLOWSHROOM, 0x6F4, GapType.NETHER, 0xF96),
            gapColors("biomesoplenty:terrarium", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.GLOWING, 0xA7F),
            gapColors("biomesoplenty:coral", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.FIRESTONE, 0xF61),
            gapColors("railcraft:ore_magic", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.JET_FLAME, 0xFCA, GapType.ENCASED_JET_FLAME, 0xFCA),
            gapColors("twilightforest:fire_jet", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.TIME, 0xFFC, GapType.TRANS, 0x8FF),
            gapColors("twilightforest:magic_log_core", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.MUSHGLOOM, 0x420, GapType.TORCHBERRY, 0xFEC),
            gapColors("twilightforest:twilight_plant", new GapVariantBlock(), GAP_VARIANT));
        assertEquals(Map.of(GapType.REDSTONE, 0x611, GapType.GLOWSTONE, 0xFD3),
            gapColors("nuclearcraft:solid_fission_sink", new GapTypeBlock(), GAP_TYPE));
        assertEquals(Map.of(GapType.REDSTONE, 0xF22, GapType.GLOWSTONE, 0xFC7, GapType.ENDER, 0x4FB),
            gapColors("thermalfoundation:ore_fluid", new GapTypeBlock(), GAP_TYPE));
        assertEquals(Map.of(GapType.COKE_OVEN, 0xDCA),
            gapColors("immersiveengineering:stone_device", new GapTypeBlock(), GAP_TYPE));
        assertEquals(Map.of(GapType.ELECTRIC_LANTERN, 0xDA8),
            gapColors("immersiveengineering:metal_device1", new GapTypeBlock(), GAP_TYPE));
        assertEquals(Map.of(GapType.BORDER_LAVA, 0xFCA),
            gapColors("techguns:nethermetal", new GapTypeBlock(), GAP_TYPE));
        assertEquals(Map.of(GapType.ORE_URANIUM, 0x8F8),
            gapColors("techguns:basicore", new GapTypeBlock(), GAP_TYPE));
        // The same IDs without the expected property stay untouched.
        for (String id : new String[]{"biomesoplenty:flower_0", "nuclearcraft:cooler", "railcraft:ore_magic",
            "twilightforest:fire_jet", "immersiveengineering:stone_device", "thermalfoundation:ore_fluid"})
            assertTrue(colors(Map.of(id, new Plain().setLightLevel(1))).isEmpty(), id);
    }
    private static final PropertyBool BURNING = PropertyBool.create("burning");
    private static final PropertyBool ACTIVE = PropertyBool.create("active");
    private static class Bloomery extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, BURNING);
        }

    }
    private static class WoodPile extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, ACTIVE);
        }

    }
    @Test
    void burningStatesAreSelectedByTheirBooleanProperties() {
        Block bloomery = new Bloomery();
        assertEquals(Map.of(bloomery.getDefaultState().withProperty(BURNING, true), 0xDCA),
            colors(Map.of("embersconstruct:bloomery", bloomery)));
        Block pile = new WoodPile();
        assertEquals(Map.of(pile.getDefaultState().withProperty(ACTIVE, true), 0xF83),
            colors(Map.of("forestry:wood_pile", pile)));
    }
    @Test
    void luminousDyeFamiliesRespectAllColorsAndCustomApis() {
        for (String id : new String[]{"randomthings:luminousblock", "randomthings:luminousstainedbrick",
            "randomthings:translucentluminousblock"}) {
            Block block = new RainbowLamp();
            var registered = colors(Map.of(id, block));
            assertEquals(16, registered.size());
            for (EnumDyeColor dye : EnumDyeColor.values())
                assertEquals(DyePaletteReference.color(dye),
                    registered.get(block.getDefaultState().withProperty(COLOR, dye)));
            assertTrue(colors(Map.of(id, new Plain())).isEmpty());
            assertTrue(colors(Map.of(id, new CustomSource())).isEmpty());
        }
    }

}
