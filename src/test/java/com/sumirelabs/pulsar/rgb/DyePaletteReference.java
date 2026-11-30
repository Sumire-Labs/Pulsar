/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.rgb;

import net.minecraft.item.EnumDyeColor;

/** Frozen SuperNova BRIGHT_DYE_PALETTE reference in wool metadata order, in compact RGB. */
public final class DyePaletteReference {

    private static final int[] COLORS = {0xFFF, 0xFCA, 0xF0F, 0x08F, 0xFF0, 0x8F0, 0xF7A, 0x555,
        0xAAA, 0x0FF, 0xA0F, 0x00F, 0x830, 0x0F0, 0xF00, 0x111};
    private DyePaletteReference() {}
    public static int color(EnumDyeColor dye) {
        return COLORS[dye.getMetadata()];
    }

}
