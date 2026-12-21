/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.util.function.BiConsumer;

import com.sumirelabs.pulsar.api.ColoredLightSource;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.IFluidBlock;

/**
 * Luminous Forge fluids take their fluid's own tint. Tinkers'-style molten fluids draw one grey
 * texture in that tint, so it is the color the fluid shows. A white tint means the texture carries
 * the color and is left to an explicit preset. Registered after every ID preset, which win.
 */
final class FluidLightColors {

    private FluidLightColors() {}

    static void registerDefaults(Iterable<Block> blocks, BiConsumer<IBlockState, Integer> output) {
        for (Block block : blocks) {
            if (!(block instanceof IFluidBlock fluidBlock) || block instanceof ColoredLightSource)
                continue;
            Integer hue;
            try {
                Fluid fluid = fluidBlock.getFluid();
                hue = fluid == null || fluid.getLuminosity() <= 0 ? null : hue(fluid.getColor());
            } catch (RuntimeException | LinkageError e) {
                // A broken optional fluid only loses its tint.
                continue;
            }
            if (hue == null)
                continue;
            for (IBlockState state : block.getBlockState().getValidStates())
                output.accept(state, hue);
        }
    }

    /** Returns the 4-bit hue of an ARGB tint, or {@code null} for black and white. Alpha is ignored. */
    static Integer hue(int argb) {
        int r = argb >> 16 & 255;
        int g = argb >> 8 & 255;
        int b = argb & 255;
        int max = Math.max(r, Math.max(g, b));
        if (max == 0)
            return null;
        int hue = (r * 15 + max / 2) / max << 8 | (g * 15 + max / 2) / max << 4 | (b * 15 + max / 2) / max;
        return hue == 0xFFF ? null : hue;
    }

}
