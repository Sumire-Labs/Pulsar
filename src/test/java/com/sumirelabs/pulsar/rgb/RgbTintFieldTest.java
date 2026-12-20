/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.world.chunk.Chunk;

import static org.junit.jupiter.api.Assertions.*;

class RgbTintFieldTest {

    // A camera off the block grid, so the planes have to carry the renderer origin correctly.
    private static final double CAMERA_X = 3.25, CAMERA_Y = 70.5, CAMERA_Z = -2.75;
    private static final byte[] CUBE = new byte[32];
    static {
        var texels = ByteBuffer.allocate(32);
        RgbTintField.cube(texels);
        texels.flip();
        texels.get(CUBE);
    }

    private Map<Long, Object> views;
    private RgbTintBlendMode mode;

    /** GL_LINEAR with CLAMP_TO_EDGE on the 2x2x2 cube: texel space is 2 * coordinate - 0.5 on each axis. */
    private static float[] sample(float s, float t, float r) {
        float u = 2 * s - .5f, v = 2 * t - .5f, w = 2 * r - .5f;
        int i0 = (int) Math.floor(u), j0 = (int) Math.floor(v), k0 = (int) Math.floor(w);
        float a = u - i0, b = v - j0, c = w - k0;
        float[] out = new float[4];
        for (int corner = 0; corner < 8; corner++) {
            int di = corner & 1, dj = corner >> 1 & 1, dk = corner >> 2;
            int i = Math.max(0, Math.min(1, i0 + di)), j = Math.max(0, Math.min(1, j0 + dj)),
                k = Math.max(0, Math.min(1, k0 + dk));
            float weight = (di == 1 ? a : 1 - a) * (dj == 1 ? b : 1 - b) * (dk == 1 ? c : 1 - c);
            int texel = (i + 2 * j + 4 * k) * 4;
            for (int channel = 0; channel < 4; channel++)
                out[channel] += weight * (CUBE[texel + channel] & 255);
        }
        return out;
    }
    private static float coordinate(float[] planes, int at, double x, double y, double z) {
        return (float) (planes[at] * x + planes[at + 1] * y + planes[at + 2] * z + planes[at + 3]);
    }
    /** The multiplier the reserved unit applies at a world point: eye-linear texgen, then the cube. */
    private static float[] gpu(float[] planes, double x, double y, double z) {
        double ex = x - CAMERA_X, ey = y - CAMERA_Y, ez = z - CAMERA_Z;
        return sample(coordinate(planes, 0, ex, ey, ez), coordinate(planes, 4, ex, ey, ez),
            coordinate(planes, 8, ex, ey, ez));
    }
    private static float[] field(RgbTintField field, int x, int y, int z) {
        assertTrue(field.fit(x - CAMERA_X, y - CAMERA_Y, z - CAMERA_Z), "corners differ, so a field is expected");
        return field.planes.clone();
    }
    private static int lattice(int x, int y, int z) {
        int r = 40 + 12 * x - 3 * z, g = 200 - 7 * y + 2 * x, b = 90 + 9 * z;
        return 0xFF000000 | b << 16 | g << 8 | r;
    }
    private static float[] latticeField(RgbTintField field, int x, int y, int z) {
        for (int i = 0; i < 8; i++)
            field.corners[i] = lattice(x + (i & 1), y + (i >> 1 & 1), z + (i >> 2));
        return field(field, x, y, z);
    }
    @Test
    void linearCornerTintsComeBackExactlyAndNeighborsShareTheirFace() {
        var field = new RgbTintField();
        float[] a = latticeField(field, 2, 3, 4), b = latticeField(field, 3, 3, 4);
        for (int i = 0; i < 8; i++) {
            int x = 2 + (i & 1), y = 3 + (i >> 1 & 1), z = 4 + (i >> 2), expected = lattice(x, y, z);
            float[] actual = gpu(a, x, y, z);
            for (int c = 0; c < 3; c++)
                assertEquals(expected >>> c * 8 & 255, actual[c], .05, "corner " + i + " channel " + c);
            assertEquals(255, actual[3], .001);
        }
        for (double y = 3; y <= 4; y += .25)
            for (double z = 4; z <= 5; z += .25) {
                float[] left = gpu(a, 3, y, z), right = gpu(b, 3, y, z);
                for (int c = 0; c < 3; c++)
                    assertEquals(left[c], right[c], .05, "shared face at y=" + y + " z=" + z);
            }
    }
    @Test
    void matchingCornersKeepTheConstantMultiplier() {
        var field = new RgbTintField();
        java.util.Arrays.fill(field.corners, 0xFF4080C0);
        field.corners[3] = 0x7F4080C0;
        assertFalse(field.fit(-.5, 2, 7));
        field.corners[5] = 0xFF4080C1;
        assertTrue(field.fit(-.5, 2, 7));
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() throws Exception {
        Field f = RgbClient.class.getDeclaredField("VIEWS");
        f.setAccessible(true);
        views = (Map<Long, Object>) f.get(null);
        views.clear();
        flag("active", true);
        flag("skyActive", false);
        flag("skyScale", 1f);
        mode = RgbTintBlendMode.current;
        // The configured default, not the prototype formula the class starts with.
        RgbTintBlendMode.current = RgbTintBlendMode.SQUARED_WEIGHT;
        RgbAmbientFloor.update(null);
    }
    @AfterEach
    void clear() throws Exception {
        views.clear();
        flag("active", false);
        flag("skyActive", false);
        flag("skyScale", 1f);
        RgbTintBlendMode.current = mode;
    }
    private static void flag(String name, Object value) throws Exception {
        Field f = RgbClient.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }
    private static int falloff(int x, int y, int z, int sx, int sy, int sz) {
        return Math.max(0, 15 - Math.abs(x - sx) - Math.abs(y - sy) - Math.abs(z - sz));
    }
    /** Chunk 0, 0 lit by a red light at 2, 65, 2 and a blue light at 13, 65, 13 with block-light falloff. */
    private void twoColoredLights() throws Exception {
        byte[][][] data = new byte[3][1][2048];
        byte[][] canonical = new byte[1][2048];
        for (int y = 64; y < 80; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    int red = falloff(x, y, z, 2, 65, 2), blue = falloff(x, y, z, 13, 65, 13);
                    int index = x | z << 4 | (y & 15) << 8, shift = (index & 1) * 4;
                    data[0][0][index >> 1] |= (byte) (red << shift);
                    data[2][0][index >> 1] |= (byte) (blue << shift);
                    canonical[0][index >> 1] |= (byte) (Math.max(red, blue) << shift);
                }
        Constructor<?> view = Class.forName(RgbClient.class.getName() + "$View").getDeclaredConstructor(Chunk.class,
            RgbSnapshot.class, RgbSnapshot.class, byte[][].class);
        view.setAccessible(true);
        views.put(RgbClient.viewKey(0, 0), view.newInstance(null, new RgbSnapshot(4, 1, data, canonical), null,
            new byte[1][]));
    }
    private static int center(int x, int y, int z) {
        return RgbClient.tintAbgr(0xFFFFFFFF, x + .5, y + .5, z + .5);
    }
    /** Planes the bed is drawn with; matching corners keep the constant tint, written here as flat planes. */
    private static float[] sampled(RgbTintField field, int x, int y, int z) {
        int center = center(x, y, z);
        if (field.sample(x, y, z, center, x - CAMERA_X, y - CAMERA_Y, z - CAMERA_Z))
            return field.planes.clone();
        float[] flat = new float[12];
        for (int c = 0; c < 3; c++)
            flat[c * 4 + 3] = .25f + (center >>> c * 8 & 255) * RgbTintField.SCALE;
        return flat;
    }
    private static int step(int a, int b) {
        int step = 0;
        for (int c = 0; c < 3; c++)
            step = Math.max(step, Math.abs((a >>> c * 8 & 255) - (b >>> c * 8 & 255)));
        return step;
    }
    /** Largest channel difference between two fields over the bed-high part of a shared face. */
    private static float seam(float[] a, float[] b, boolean alongX, int x, int y, int z) {
        float seam = 0;
        for (double u = 0; u <= 1; u += .125)
            for (double v = 0; v <= .5625; v += .0625) {
                double px = alongX ? x : x + u, pz = alongX ? z + u : z;
                float[] left = gpu(a, px, y + v, pz), right = gpu(b, px, y + v, pz);
                for (int c = 0; c < 3; c++)
                    seam = Math.max(seam, Math.abs(left[c] - right[c]));
            }
        return seam;
    }
    @Test
    void adjacentBedsInTwoColoredLightsMeetWhereConstantTintsStepped() throws Exception {
        twoColoredLights();
        var field = new RgbTintField();
        int y = 64, worstStep = 0, totalStep = 0;
        float worstSeam = 0, totalSeam = 0;
        for (int x = 2; x <= 13; x++)
            for (int z = 2; z <= 13; z++) {
                float[] here = sampled(field, x, y, z), east = sampled(field, x + 1, y, z),
                    south = sampled(field, x, y, z + 1);
                // One constant per tile entity, which is what the beds showed before.
                int steps = Math.max(step(center(x, y, z), center(x + 1, y, z)),
                    step(center(x, y, z), center(x, y, z + 1)));
                float seams = Math.max(seam(here, east, true, x + 1, y, z), seam(here, south, false, x, y, z + 1));
                worstStep = Math.max(worstStep, steps);
                worstSeam = Math.max(worstSeam, seams);
                totalStep += steps;
                totalSeam += seams;
            }
        assertTrue(worstStep >= 40, "the scene should reproduce visible per-block hue steps, got " + worstStep);
        // A plane cannot follow every kink of block-light falloff, so some seam remains where hues mix.
        assertTrue(worstSeam * 2.5f <= worstStep, "worst seam " + worstSeam + " against step " + worstStep);
        assertTrue(totalSeam * 2.5f <= totalStep, "seams " + totalSeam + " against steps " + totalStep);
    }

}
