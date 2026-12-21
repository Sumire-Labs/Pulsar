/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.util.*;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.api.ColoredLightSource;
import com.sumirelabs.pulsar.rgb.DyePaletteReference;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.IStringSerializable;
import net.minecraft.util.ResourceLocation;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Optional mod palette lookup with synthetic registry entries")
class ModLightColorsTest {

    // XU2 PropertyEnumSimple serializes ordinary enums, not IStringSerializable.
    enum GlassVariant {
        CLEAR, GLOWSTONE, REDSTONE, DARK
    }
    private static final net.minecraft.block.properties.PropertyHelper<GlassVariant> DECOR = new net.minecraft.block.properties.PropertyHelper<>(
        "decorstates", GlassVariant.class) {

        public Collection<GlassVariant> getAllowedValues() {
            return List.of(GlassVariant.values());
        }
        public String getName(GlassVariant value) {
            return switch (value) {
                case CLEAR -> "glass";
                case GLOWSTONE -> "glass_glowstone";
                case REDSTONE -> "glass_redstone";
                case DARK -> "darkglass";
            };
        }
        public com.google.common.base.Optional<GlassVariant> parseValue(String value) {
            for (var variant : GlassVariant.values())
                if (getName(variant).equals(value))
                    return com.google.common.base.Optional.of(variant);
            return com.google.common.base.Optional.absent();
        }

    };
    static class DecorativeGlass extends Block {

        DecorativeGlass() {
            super(Material.GLASS);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, DECOR);
        }
        public int getLightValue(IBlockState state) {
            return state.getValue(DECOR) == GlassVariant.GLOWSTONE ? 15 : 0;
        }

    }
    @Test
    void extraUtilitiesTwoUsesSerializedVariantAndDoesNotTreatRedstoneGlassAsALight() {
        DecorativeGlass glass = new DecorativeGlass();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        var id = new ResourceLocation("extrautils2:decorativeglass");
        ModLightColors.registerDefaults(key -> key.equals(id) ? glass : null, output::put);
        assertEquals(Map.of(glass.getDefaultState().withProperty(DECOR, GlassVariant.GLOWSTONE), 0xFD3), output);
        for (var state : glass.getBlockState().getValidStates())
            if (state.getValue(DECOR) != GlassVariant.GLOWSTONE)
                assertEquals(0, state.getLightValue());
        output.clear();
        ModLightColors.registerDefaults(key -> key.equals(id) ? new Plain() : null, output::put);
        assertTrue(output.isEmpty());
    }
    enum AlloyType implements IStringSerializable {

        LUMIUM, SIGNALUM, ENDERIUM, MITHRIL, STEEL;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<AlloyType> ALLOY = PropertyEnum.create("type", AlloyType.class);
    static class Alloy extends Block {

        Alloy() {
            super(Material.IRON);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, ALLOY);
        }

    }
    @Test
    void legacyPresetTableUsesConfiguredIdsAndPreservesOffStates() {
        Map<String, Integer> expected = Map.ofEntries(
            Map.entry("thermalfoundation:fluid_glowstone", 0xFC7), Map.entry("thermalexpansion:cell", 0x800),
            Map.entry("buildcraftcore:marker_volume", 0x037), Map.entry("buildcraftcore:marker_path", 0x070),
            Map.entry("forestry:beehives", 0x431),
            Map.entry("bibliocraft:lanterngold", 0xFED), Map.entry("bibliocraft:lanterniron", 0xFED),
            Map.entry("bibliocraft:lampgold", 0xFFF), Map.entry("bibliocraft:lampiron", 0xFFF),
            Map.entry("bibliocraft:desk", 0x775),
            Map.entry("opencomputers:assembler", 0x055), Map.entry("opencomputers:capacitor", 0x052),
            Map.entry("opencomputers:carpetedcapacitor", 0x052), Map.entry("opencomputers:geolyzer", 0x320),
            Map.entry("opencomputers:powerdistributor", 0x550), Map.entry("opencomputers:hologram1", 0xFFF),
            Map.entry("opencomputers:hologram2", 0xFFF), Map.entry("opencomputers:screen1", 0xFFF),
            Map.entry("opencomputers:screen2", 0xFFF), Map.entry("opencomputers:screen3", 0xFFF),
            Map.entry("galacticraftcore:arclamp", 0xFFF), Map.entry("galacticraftcore:bright_air", 0xFFF),
            Map.entry("galacticraftcore:bright_breathable_air", 0xFFF),
            Map.entry("galacticraftcore:unlit_torch_lit", 0xDA8),
            Map.entry("galacticraftcore:unlit_torch_stone_lit", 0xDA8),
            Map.entry("galacticraftcore:unlit_torch", 0x321), Map.entry("galacticraftcore:unlit_torch_stone", 0x321),
            Map.entry("galacticraftcore:glowstone_torch", 0xFD3));
        Map<ResourceLocation, Block> blocks = new HashMap<>();
        expected.keySet().forEach(id -> blocks.put(new ResourceLocation(id), new Plain()));
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(expected.size(), output.size());
        expected.forEach((id, hue) -> {
            var state = blocks.get(new ResourceLocation(id)).getDefaultState();
            assertEquals(hue, output.get(state));
            assertEquals(0, com.sumirelabs.pulsar.rgb.RgbLightAccess.effectiveEmission(
                com.sumirelabs.pulsar.rgb.RgbLight.normalize(hue), 0, true));
        });
    }
    @Test
    void glowingThermalMetalsSelectNamedTypesWithoutColoringOtherMetalsOrGuessingMetadata() {
        for (String id : new String[]{"thermalfoundation:storage_alloy", "thermalfoundation:glass_alloy",
            "thermalfoundation:storage"}) {
            Alloy alloy = new Alloy();
            Map<IBlockState, Integer> output = new IdentityHashMap<>();
            ModLightColors.registerDefaults(key -> key.equals(new ResourceLocation(id)) ? alloy : null, output::put);
            assertEquals(Map.of(alloy.getDefaultState().withProperty(ALLOY, AlloyType.LUMIUM), 0xFF0,
                alloy.getDefaultState().withProperty(ALLOY, AlloyType.SIGNALUM), 0xF73,
                alloy.getDefaultState().withProperty(ALLOY, AlloyType.ENDERIUM), 0x5FF,
                alloy.getDefaultState().withProperty(ALLOY, AlloyType.MITHRIL), 0x8DF), output, id);
        }
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(
            id -> id.equals(new ResourceLocation("thermalfoundation:storage_alloy")) ? new Plain() : null, output::put);
        assertTrue(output.isEmpty());
    }
    private static final PropertyEnum<EnumDyeColor> COLOR = PropertyEnum.create("color", EnumDyeColor.class);
    private static final PropertyEnum<Variant> VARIANT = PropertyEnum.create("variant", Variant.class);
    enum Variant implements IStringSerializable {

        MANA, NATURA, GAIA, UNKNOWN, GLIMMERING, GLOWSHROOM;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    enum MushroomType implements IStringSerializable {

        GREEN, BLUE, PURPLE, AMBER, UNKNOWN;
        public String getName() {
            return name().toLowerCase(Locale.ROOT);
        }

    }
    private static final PropertyEnum<MushroomType> TYPE = PropertyEnum.create("type", MushroomType.class);
    static class Mushroom extends Block {

        Mushroom() {
            super(Material.PLANTS);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, TYPE);
        }

    }
    static class Flower extends Block {

        Flower() {
            super(Material.PLANTS);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, COLOR);
        }

    }
    static class Pylon extends Block {

        Pylon() {
            super(Material.IRON);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, VARIANT);
        }

    }
    static class Plain extends Block {

        Plain() {
            super(Material.ROCK);
        }

    }
    private static final net.minecraft.block.properties.PropertyBool LIT = net.minecraft.block.properties.PropertyBool
        .create("lit");
    static class Campfire extends Block {

        Campfire() {
            super(Material.WOOD);
        }
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, LIT);
        }
        public int getLightValue(IBlockState state) {
            return state.getValue(LIT) ? 15 : 0;
        }

    }
    static class CustomFlower extends Flower implements ColoredLightSource {

        public int getColoredLightEmission(IBlockState state) {
            throw new AssertionError("Preset must not call mod APIs");
        }

    }
    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }
    @Test
    void futureMcHuesKeepSoulBrightnessAndExtinguishedCampfiresDark() {
        Plain lantern = new Plain(), soul = new Plain();
        Campfire fire = new Campfire();
        lantern.setLightLevel(1f);
        soul.setLightLevel(10f / 15f);
        var blocks = Map.of(new ResourceLocation("futuremc:lantern"), (Block) lantern,
            new ResourceLocation("futuremc:soul_fire_lantern"), soul,
            new ResourceLocation("futuremc:campfire"), fire);
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(4, output.size());
        for (boolean projected : new boolean[]{false, true}) {
            int warm = com.sumirelabs.pulsar.rgb.RgbLightAccess.effectiveEmission(output.get(lantern.getDefaultState()),
                15, projected);
            int cool = com.sumirelabs.pulsar.rgb.RgbLightAccess.effectiveEmission(output.get(soul.getDefaultState()),
                10, projected);
            assertEquals(15, warm >>> 8);
            assertEquals(10, cool & 15);
            assertTrue((cool & 15) > (cool >>> 8));
            for (boolean lit : new boolean[]{false, true}) {
                var state = fire.getDefaultState().withProperty(LIT, lit);
                int value = com.sumirelabs.pulsar.rgb.RgbLightAccess.effectiveEmission(output.get(state),
                    state.getLightValue(), projected);
                assertEquals(lit ? 0xFCA : 0, value);
            }
        }
    }
    @Test
    void optionalMissingModsAndUnknownStatesStayUntouched() {
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(id -> null, output::put);
        assertTrue(output.isEmpty());
        ModLightColors.registerDefaults(
            id -> id.equals(new ResourceLocation("botania", "shinyFlower")) ? new Pylon() : null, output::put);
        assertTrue(output.isEmpty());
        ModLightColors.registerDefaults(id -> new CustomFlower(), output::put);
        assertTrue(output.isEmpty());
    }
    @Test
    void fixturePropertiesSelectAllSixteenColorsAndConfiguredPylons() {
        Flower flowers = new Flower();
        Pylon pylons = new Pylon();
        Map<ResourceLocation, Block> blocks = Map.of(new ResourceLocation("botania", "shinyFlower"), flowers,
            new ResourceLocation("botania", "pylon"), pylons);
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(19, output.size());
        for (var state : flowers.getBlockState().getValidStates())
            assertEquals(DyePaletteReference.color(state.getValue(COLOR)), output.get(state));
        assertEquals(0x08F, output.get(pylons.getDefaultState().withProperty(VARIANT, Variant.MANA)));
        assertEquals(0x0F0, output.get(pylons.getDefaultState().withProperty(VARIANT, Variant.NATURA)));
        assertEquals(0xFAD, output.get(pylons.getDefaultState().withProperty(VARIANT, Variant.GAIA)));
        assertFalse(output.containsKey(pylons.getDefaultState().withProperty(VARIANT, Variant.UNKNOWN)));
    }
    @Test
    void remainingBotaniaPresetsMatchSupernovaIncludingDimPaletteRounding() {
        // Independent SuperNova DIM_DYE_PALETTE values, in wool metadata order.
        int[] expected = {0x888, 0x865, 0x808, 0x048, 0x880, 0x480, 0x845, 0x333,
            0x555, 0x088, 0x508, 0x008, 0x420, 0x080, 0x800, 0x111};
        for (String name : new String[]{"buriedPetals", "mushroom"}) {
            Flower block = new Flower();
            Map<IBlockState, Integer> output = new IdentityHashMap<>();
            ModLightColors.registerDefaults(id -> id.equals(new ResourceLocation("botania", name)) ? block : null,
                output::put);
            assertEquals(16, output.size());
            for (var state : block.getBlockState().getValidStates()) {
                int hue = expected[state.getValue(COLOR).getMetadata()];
                assertEquals(hue, output.get(state));
                // A dim palette changes hue ratios, not the contextual light level.
                for (int level : new int[]{0, 7, 15}) {
                    int actual = com.sumirelabs.pulsar.rgb.RgbLightAccess.effectiveEmission(
                        com.sumirelabs.pulsar.rgb.RgbLight.normalize(output.get(state)), level, true);
                    assertEquals(level, Math.max(actual >>> 8, Math.max(actual >>> 4 & 15, actual & 15)));
                }
            }
        }
        Plain blaze = new Plain();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(id -> id.equals(new ResourceLocation("botania:blazeBlock")) ? blaze : null,
            output::put);
        assertEquals(0xFF0, output.get(blaze.getDefaultState()));
        assertEquals(0, blaze.getDefaultState().getLightValue());
    }
    @Test
    void twilightForceFieldsUseNamedColorsInsteadOfAssumingMetadataOrder() {
        Flower field = new Flower();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(
            id -> id.equals(new ResourceLocation("twilightforest:force_field")) ? field : null, output::put);
        assertEquals(5, output.size());
        assertEquals(0x201, output.get(field.getDefaultState().withProperty(COLOR, EnumDyeColor.PURPLE)));
        assertEquals(0x012, output.get(field.getDefaultState().withProperty(COLOR, EnumDyeColor.BLUE)));
        assertFalse(output.containsKey(field.getDefaultState().withProperty(COLOR, EnumDyeColor.WHITE)));
    }
    @Test
    void onlyGlimmeringLivingwoodGetsTheSourcePreset() {
        Pylon wood = new Pylon();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(id -> id.equals(new ResourceLocation("botania:livingwood")) ? wood : null,
            output::put);
        assertEquals(Map.of(wood.getDefaultState().withProperty(VARIANT, Variant.GLIMMERING), 0x480), output);
    }
    @Test
    void thaumcraftSixUsesAspectIdsAndLowercasedTranslationKeys() {
        Plain crystal = new Plain(), candle = new Plain(), nitor = new Plain();
        Map<ResourceLocation, Block> blocks = Map.of(new ResourceLocation("thaumcraft:crystal_terra"), crystal,
            new ResourceLocation("thaumcraft:candle_lightblue"), candle, new ResourceLocation("thaumcraft:nitor_red"),
            nitor);
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(3, output.size());
        assertEquals(0x070, output.get(crystal.getDefaultState()));
        assertEquals(0x68C, output.get(candle.getDefaultState()));
        assertEquals(0xF00, output.get(nitor.getDefaultState()));
    }
    @Test
    void naturaUsesNamesNotTheOldGreenPurpleBlueMetadataOrder() {
        Mushroom mushroom = new Mushroom();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(
            id -> id.equals(new ResourceLocation("natura:nether_glowshroom")) ? mushroom : null, output::put);
        assertEquals(4, output.size());
        assertEquals(0x091, output.get(mushroom.getDefaultState().withProperty(TYPE, MushroomType.GREEN)));
        assertEquals(0x039, output.get(mushroom.getDefaultState().withProperty(TYPE, MushroomType.BLUE)));
        assertEquals(0x708, output.get(mushroom.getDefaultState().withProperty(TYPE, MushroomType.PURPLE)));
        assertEquals(0xFA3, output.get(mushroom.getDefaultState().withProperty(TYPE, MushroomType.AMBER)));
        assertFalse(output.containsKey(mushroom.getDefaultState().withProperty(TYPE, MushroomType.UNKNOWN)));
    }
    @Test
    void bopColorsOnlyGlowshroomAndSkipsMissingOrWrongProperties() {
        Pylon variants = new Pylon();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ResourceLocation id = new ResourceLocation("biomesoplenty:mushroom");
        ModLightColors.registerDefaults(key -> key.equals(id) ? variants : null, output::put);
        assertEquals(Map.of(variants.getDefaultState().withProperty(VARIANT, Variant.GLOWSHROOM), 0x940), output);
        output.clear();
        ModLightColors.registerDefaults(key -> key.equals(id) ? new Mushroom() : null, output::put);
        assertTrue(output.isEmpty());
        ModLightColors.registerDefaults(
            key -> key.equals(new ResourceLocation("natura:nether_glowshroom")) ? variants : null, output::put);
        assertTrue(output.isEmpty());
    }
    @Test
    void renamedSourcesAndSplitChiselBlocksUseExplicitIdsWithoutChangingBrightness() {
        Map<String, Integer> expected = Map.ofEntries(
            Map.entry("tconstruct:stone_torch", 0xDA8), Map.entry("biomesoplenty:crystal", 0x0BF),
            Map.entry("appliedenergistics2:quartz_vibrant_glass", 0xFFF),
            Map.entry("appliedenergistics2:quartz_fixture", 0xEEE),
            Map.entry("natura:nether_green_large_glowshroom", 0x091),
            Map.entry("natura:nether_blue_large_glowshroom", 0x039),
            Map.entry("natura:nether_purple_large_glowshroom", 0x708),
            Map.entry("chisel:glowstone", 0xFD3), Map.entry("chisel:glowstone1", 0xFD3),
            Map.entry("chisel:glowstone2", 0xFD3));
        Map<ResourceLocation, Block> blocks = new HashMap<>();
        expected.keySet().forEach(id -> blocks.put(new ResourceLocation(id), new Plain()));
        blocks.put(new ResourceLocation("chisel:lavastone"), new Plain());
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(expected.size(), output.size());
        expected.forEach(
            (id, hue) -> assertEquals(hue, output.get(blocks.get(new ResourceLocation(id)).getDefaultState())));
        blocks.values().forEach(block -> assertEquals(0, block.getDefaultState().getLightValue(),
            "Registering a hue must not turn a block into a light source"));
        assertFalse(output.containsKey(blocks.get(new ResourceLocation("chisel:lavastone")).getDefaultState()));
    }
    @Test
    void rekindledMageLightFollowsAllDyeStatesAndSkipsUnknownLayouts() {
        Flower light = new Flower();
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ResourceLocation id = new ResourceLocation("arsmagica2:block_mage_light");
        ModLightColors.registerDefaults(key -> key.equals(id) ? light : null, output::put);
        assertEquals(16, output.size());
        for (var state : light.getBlockState().getValidStates())
            assertEquals(DyePaletteReference.color(state.getValue(COLOR)), output.get(state));
        output.clear();
        ModLightColors.registerDefaults(key -> key.equals(id) ? new Plain() : null, output::put);
        assertTrue(output.isEmpty());
        ModLightColors.registerDefaults(key -> key.equals(id) ? new CustomFlower() : null, output::put);
        assertTrue(output.isEmpty());
    }
    @Test
    void legacyAmberAndRekindledFixedSourcesPreserveOriginalLightLevels() {
        Map<String, Integer> expected = Map.of(
            "natura:nether_amber_large_glowshroom", 0xFA3,
            "arsmagica2:vinteum_torch", 0xADF, "arsmagica2:warding_candle", 0xDA8,
            "arsmagica2:otherworld_aura", 0xF0B, "arsmagica2:celestial_prism", 0xFFF);
        Map<ResourceLocation, Block> blocks = new HashMap<>();
        expected.keySet().forEach(id -> blocks.put(new ResourceLocation(id), new Plain().setLightLevel(0.6f)));
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        ModLightColors.registerDefaults(blocks::get, output::put);
        assertEquals(expected.size(), output.size());
        expected.forEach((id, hue) -> {
            IBlockState state = blocks.get(new ResourceLocation(id)).getDefaultState();
            assertEquals(hue, output.get(state));
            assertEquals(9, state.getLightValue());
        });
    }

}
