/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.compat;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.api.ColoredLightSource;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidBlock;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Luminous fluids take their fluid's tint")
class FluidLightColorsTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static final PropertyInteger LEVEL = PropertyInteger.create("level", 0, 15);
    private static Fluid fluid(String name, int color, int luminosity) {
        ResourceLocation texture = new ResourceLocation("pulsartest", "blocks/" + name);
        return new Fluid(name, texture, texture).setColor(color).setLuminosity(luminosity);
    }
    private static class FluidBlock extends Block implements IFluidBlock {

        private final Fluid fluid;
        FluidBlock(Fluid fluid) {
            super(Material.LAVA);
            this.fluid = fluid;
        }
        @Override
        protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, LEVEL);
        }
        public Fluid getFluid() {
            return fluid;
        }
        public int place(World world, BlockPos pos, FluidStack fluidStack, boolean doPlace) {
            return 0;
        }
        public FluidStack drain(World world, BlockPos pos, boolean doDrain) {
            return null;
        }
        public boolean canDrain(World world, BlockPos pos) {
            return false;
        }
        public float getFilledPercentage(World world, BlockPos pos) {
            return 1;
        }

    }
    private static class BrokenFluidBlock extends FluidBlock {

        private final RuntimeException runtime;
        BrokenFluidBlock(RuntimeException runtime) {
            super(null);
            this.runtime = runtime;
        }
        @Override
        public Fluid getFluid() {
            if (runtime != null)
                throw runtime;
            throw new NoClassDefFoundError("optional/Dependency");
        }

    }
    private static class CustomFluidBlock extends FluidBlock implements ColoredLightSource {

        CustomFluidBlock(Fluid fluid) {
            super(fluid);
        }
        public int getColoredLightEmission(IBlockState state) {
            return 0x246;
        }

    }

    @Test
    void tintsBecomeHuesWithoutAlphaWhileWhiteAndBlackCarryNone() {
        assertEquals(0xF22, FluidLightColors.hue(0xFFA81212));
        assertEquals(0xFCA, FluidLightColors.hue(0x77FFCCAA));
        assertEquals(0x72F, FluidLightColors.hue(0xFF2C0D59));
        assertNull(FluidLightColors.hue(0xFFFFFFFF));
        assertNull(FluidLightColors.hue(0xFF808080));
        assertNull(FluidLightColors.hue(0xFF000000));
        assertNull(FluidLightColors.hue(0));
    }
    @Test
    void onlyLuminousTintedFluidsAreColoredAndBrokenOnesAreSkipped() {
        Block molten = new FluidBlock(fluid("molten_iron", 0xFFA81212, 10));
        List<Block> blocks = List.of(new BrokenFluidBlock(new IllegalStateException()), molten,
            new BrokenFluidBlock(null), new FluidBlock(fluid("dark_iron", 0xFFA81212, 0)),
            new FluidBlock(fluid("starlight", 0xFFFFFFFF, 15)), new FluidBlock(null),
            new CustomFluidBlock(fluid("custom", 0xFF2882D4, 15)), new Block(Material.ROCK));
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        FluidLightColors.registerDefaults(blocks, output::put);
        assertEquals(16, output.size());
        for (IBlockState state : molten.getBlockState().getValidStates())
            assertEquals(0xF22, output.get(state));
    }
    @Test
    void explicitPresetsWinOverTheFluidTint() {
        Block glowstone = new FluidBlock(fluid("glowstone", 0xFFFFFF00, 15));
        Map<IBlockState, Integer> output = new IdentityHashMap<>();
        BiConsumer<IBlockState, Integer> firstWins = output::putIfAbsent;
        ModLightColors.registerDefaults(
            id -> id.equals(new ResourceLocation("thermalfoundation:fluid_glowstone")) ? glowstone : null, firstWins);
        FluidLightColors.registerDefaults(List.of(glowstone), firstWins);
        assertEquals(16, output.size());
        for (IBlockState state : glowstone.getBlockState().getValidStates())
            assertEquals(0xFC7, output.get(state));
    }

}
