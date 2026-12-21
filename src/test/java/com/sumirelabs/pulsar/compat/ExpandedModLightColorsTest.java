/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.compat;

import java.util.EnumMap;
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
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.IStringSerializable;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Presets for mods first covered by the lit-block audit")
class ExpandedModLightColorsTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static class Plain extends Block {

        Plain() {
            super(Material.ROCK);
        }

    }
    private static class CustomSource extends Plain implements ColoredLightSource {

        public int getColoredLightEmission(IBlockState state) {
            return 0x246;
        }

    }
    private static Map<IBlockState, Integer> colors(Map<String, Block> blocks) {
        Map<IBlockState, Integer> result = new IdentityHashMap<>();
        ModLightColors.registerDefaults(id -> blocks.get(id.toString()), result::put);
        return result;
    }

    @Test
    void perAspectBlocksFollowThaumcraftsCrystals() {
        for (String aspect : ModLightColors.ASPECTS)
            for (String id : new String[]{"thaumcraft:crystal_" + aspect, "thaumicfracture:" + aspect + "_void_crystal",
                "thaumicfracture:infused_void_stone_" + aspect, "kami:elemental_fire_" + aspect}) {
                if (id.equals("kami:elemental_fire_vitium"))
                    continue;
                Block block = new Plain();
                assertEquals(ModLightColors.aspectHue(aspect), colors(Map.of(id, block)).get(block.getDefaultState()),
                    id);
            }
        assertTrue(colors(Map.of("thaumicfracture:mixed_void_crystal", new Plain(),
            "thaumicfracture:primal_void_crystal", new Plain(), "thaumicfracture:eldritch_void_crystal", new Plain(),
            "kami:elemental_fire_vitium", new Plain())).isEmpty());
    }
    @Test
    void glowingIceTakesTheDyeInItsRegistryName() {
        for (EnumDyeColor dye : EnumDyeColor.values()) {
            Block ice = new Plain();
            assertEquals(DyePaletteReference.color(dye),
                colors(Map.of("moreplanets:" + dye.getName() + "_glowing_hardened_ice", ice))
                    .get(ice.getDefaultState()), dye.getName());
        }
        // 1.12 calls light gray "silver".
        assertTrue(colors(Map.of("moreplanets:light_gray_glowing_hardened_ice", new Plain())).isEmpty());
    }
    @Test
    void singleHueBlocksUseTheirTextureColors() {
        Map<String, Integer> expected = Map.ofEntries(Map.entry("sakura:andon", 0xFDB),
            Map.entry("sakura:red_lantern", 0xF43), Map.entry("sakura:kitunebi", 0x8AF),
            Map.entry("tofucraft:tofutorch_zunda", 0xDA8), Map.entry("torchmaster:feral_flare_lantern", 0xFC2),
            Map.entry("moreplanets:infected_torch", 0xF53), Map.entry("moreplanets:dungeon_glowstone", 0x9BF),
            Map.entry("nyx:meteorite_rock_hot", 0xF82), Map.entry("bloodmagic:blood_light", 0xF33),
            Map.entry("mystcraft:blockcrystal", 0x4AF), Map.entry("vs_world:valkyrium_ore", 0x7FE),
            Map.entry("ic2:pahoehoe_lava", 0xFA3), Map.entry("tconstruct:blazing_blood", 0xF90),
            Map.entry("cyclicmagic:amber", 0xF61), Map.entry("extrabotany:fluidedmana", 0x0AF));
        expected.forEach((id, hue) -> {
            Block block = new Plain().setLightLevel(1);
            assertEquals(hue, colors(Map.of(id, block)).get(block.getDefaultState()), id);
        });
    }

    enum Kind implements IStringSerializable {

        RAW, CORROSIVE, DESTRUCTIVE, VENGEFUL, STEADFAST, PLAIN, CHARGED, CUT, EXP, SPAWNING, AQUAMARINE,
        GLOW_FLOWER, OTHER;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<Kind> TYPE = PropertyEnum.create("type", Kind.class);
    private static final PropertyEnum<Kind> VARIANT = PropertyEnum.create("variant", Kind.class);
    private static final PropertyEnum<Kind> FLOWER = PropertyEnum.create("flower", Kind.class);
    private static class Typed extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, TYPE);
        }

    }
    private static class Varied extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, VARIANT);
        }

    }
    private static class Flower extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, FLOWER);
        }

    }
    private static Map<Kind, Integer> kinds(String id, Block block, PropertyEnum<Kind> property) {
        Map<Kind, Integer> result = new EnumMap<>(Kind.class);
        colors(Map.of(id, block)).forEach((state, hue) -> result.put(state.getValue(property), hue));
        return result;
    }
    @Test
    void variantBlocksColorOnlyTheirNamedStates() {
        assertEquals(Map.of(Kind.RAW, 0x5FF, Kind.CORROSIVE, 0x6F5, Kind.DESTRUCTIVE, 0xFD5, Kind.VENGEFUL, 0xF57,
            Kind.STEADFAST, 0xB5F), kinds("bloodmagic:demon_light", new Typed(), TYPE));
        assertEquals(Map.of(Kind.PLAIN, 0xBFF, Kind.CHARGED, 0xFD9, Kind.CUT, 0xAFF),
            kinds("legendgear:mystic_shrub", new Typed(), TYPE));
        assertEquals(Map.of(Kind.AQUAMARINE, 0x28F), kinds("naturalpledge:storage", new Typed(), TYPE));
        assertEquals(Map.of(Kind.EXP, 0xBF3, Kind.SPAWNING, 0xF04),
            kinds("darkutils:monolith", new Varied(), VARIANT));
        assertEquals(Map.of(Kind.GLOW_FLOWER, 0xCF9), kinds("astralsorcery:blockcustomflower", new Flower(), FLOWER));
        for (String id : new String[]{"bloodmagic:demon_light", "legendgear:mystic_shrub", "darkutils:monolith",
            "astralsorcery:blockcustomflower"})
            assertTrue(colors(Map.of(id, new Plain().setLightLevel(1))).isEmpty(), id);
    }

    private static final PropertyEnum<EnumDyeColor> COLOR = PropertyEnum.create("color", EnumDyeColor.class);
    private static class Flare extends Plain {

        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, COLOR);
        }

    }
    @Test
    void illuminatorFlaresFollowTheirDye() {
        Block flare = new Flare();
        var registered = colors(Map.of("astralsorcery:blockflarelight", flare));
        assertEquals(16, registered.size());
        for (EnumDyeColor dye : EnumDyeColor.values())
            assertEquals(DyePaletteReference.color(dye),
                registered.get(flare.getDefaultState().withProperty(COLOR, dye)), dye.getName());
    }
    @Test
    void customColorApisAndDarkBlocksAreNotTurnedIntoNewSources() {
        assertTrue(colors(Map.of("sakura:andon", new CustomSource(), "bloodmagic:demon_light", new CustomSource(),
            "moreplanets:white_glowing_hardened_ice", new CustomSource(),
            "thaumicfracture:aer_void_crystal", new CustomSource())).isEmpty());
        for (String id : new String[]{"sakura:andon", "torchmaster:mega_torch", "moreplanets:infected_furnace",
            "openblocks:projector"}) {
            Block dark = new Plain();
            int hue = colors(Map.of(id, dark)).get(dark.getDefaultState());
            for (boolean projected : new boolean[]{false, true})
                assertEquals(0, RgbLightAccess.effectiveEmission(RgbLight.normalize(hue), 0, projected), id);
        }
    }

}
