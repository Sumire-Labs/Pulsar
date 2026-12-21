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
    void crystalPanesHaveSeparateRegistryIdsWithoutAColorProperty() {
        String[] names = {"white", "red", "orange", "yellow", "green", "blue", "indigo", "violet", "black"};
        int[] expected = {0xFFF, 0xF00, 0xF80, 0xFF0, 0x0F0, 0x0FF, 0x00F, 0xF0F, 0xFFF};
        for (int i = 0; i < names.length; i++) {
            Block pane = new Plain().setLightLevel(11F / 15F);
            assertEquals(expected[i],
                colors(Map.of("quark:crystal_" + names[i] + "_pane", pane)).get(pane.getDefaultState()));
        }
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
