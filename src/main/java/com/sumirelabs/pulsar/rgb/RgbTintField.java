/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.nio.ByteBuffer;

/**
 * Planar tint across one block, for objects drawn without per-vertex colors (tile entity models).
 * One constant per block steps at every block edge where the light changes hue; this field instead
 * follows the corner tints that neighboring blocks and terrain vertices share. Each channel is the
 * least-squares plane fitted to the eight corners, written as fixed-function texgen planes that read
 * an identity cube texture back as the tint. Linear light gradients meet exactly at shared faces; a
 * plane cannot follow every kink of block-light falloff, so a faint seam can remain where hues mix.
 */
final class RgbTintField {

    /** Linear filtering of texels 0 and 255 maps coordinate 0.25 + SCALE * value back to value. */
    static final float SCALE = .5f / 255;

    /** Corner tints in ABGR, indexed dx | dy << 1 | dz << 2. */
    final int[] corners = new int[8];
    /** Object-space texgen planes for red (S), green (T) and blue (R), four floats each. */
    final float[] planes = new float[12];

    /**
     * Samples the corners of block x, y, z and fits the planes for a renderer that draws the block at
     * (originX, originY, originZ). The constant tint sampled at the block center equals corner 7.
     *
     * @return false when every corner matches, so the constant multiplier is already exact
     */
    boolean sample(int x, int y, int z, int center, double originX, double originY, double originZ) {
        for (int i = 0; i < 7; i++)
            corners[i] = RgbClient.tintAbgr(0xFFFFFFFF, x + (i & 1), y + (i >> 1 & 1), z + (i >> 2));
        corners[7] = center;
        return fit(originX, originY, originZ);
    }
    boolean fit(double originX, double originY, double originZ) {
        int first = corners[0] & 0xFFFFFF;
        boolean flat = true;
        for (int i = 1; i < 8 && flat; i++)
            flat = (corners[i] & 0xFFFFFF) == first;
        if (flat)
            return false;
        // Planes take positions relative to the block center, which the renderer puts at origin + 0.5.
        double cx = originX + .5, cy = originY + .5, cz = originZ + .5;
        for (int c = 0; c < 3; c++) {
            int shift = c * 8;
            float sum = 0, gx = 0, gy = 0, gz = 0;
            for (int i = 0; i < 8; i++) {
                float v = corners[i] >>> shift & 255;
                sum += v;
                gx += (i & 1) != 0 ? v : -v;
                gy += (i & 2) != 0 ? v : -v;
                gz += (i & 4) != 0 ? v : -v;
            }
            // Orthogonal corner design: the mean and face differences are the least-squares fit.
            gx *= .25f;
            gy *= .25f;
            gz *= .25f;
            int p = c * 4;
            planes[p] = gx * SCALE;
            planes[p + 1] = gy * SCALE;
            planes[p + 2] = gz * SCALE;
            planes[p + 3] = (float) (.25 + (sum * .125 - gx * cx - gy * cy - gz * cz) * SCALE);
        }
        return true;
    }
    /** 2x2x2 RGBA texels whose red, green and blue follow the S, T and R texel index. */
    static void cube(ByteBuffer texels) {
        for (int i = 0; i < 8; i++)
            texels.put((byte) ((i & 1) * 255)).put((byte) ((i >> 1 & 1) * 255)).put((byte) ((i >> 2) * 255))
                .put((byte) 255);
    }

}
