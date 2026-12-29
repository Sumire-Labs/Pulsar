package com.sumirelabs.pulsar.dynamic;
import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightVisualSampleTest {

    private static DynamicLightField field(int x, int emission, boolean filtered) {
        int radius = DynamicLightField.CAPTURE_RADIUS, side = radius * 2 + 1, n = DynamicLightField.cube(radius);
        short[] cells = new short[n], loss = new short[n * 4];
        cells[radius + side * (radius + side * radius)] = (short) emission;
        if (filtered)
            for (int i = 0; i < n; i++) {
                loss[i * 4] = (short) DynamicLightField.BLOCKED;
                loss[i * 4 + 1] = (short) DynamicLightField.BLOCKED;
            }
        return new DynamicLightField(x, 0, 0, radius, cells, loss);
    }
    @Test
    void movingEmitterKeepsItsOwnStrengthAcrossFieldAndCellBoundaries() {
        for (int frame = 0; frame < 240; frame++) {
            double x = -2 + frame / 60.0;
            float[] light = new float[4];
            DynamicLightVisualSample.merge(field((int) Math.floor(x - .7), 0xEEB8, false), x, .125, .5, x, .125, .5,
                true, light);
            assertArrayEquals(new float[]{14, 11, 8, 14}, light);
        }
    }
    @Test
    void nearbyObjectsUseContinuousDistanceInsteadOfQuantizedCells() {
        float previous = 0;
        for (int frame = 0; frame < 240; frame++) {
            double sx = -2 + frame / 240.0;
            float[] light = new float[4];
            DynamicLightVisualSample.merge(field((int) Math.floor(sx), 0xEEB8, false), sx, .5, .5, 1.25, .5, .5, false,
                light);
            assertEquals(14 * (1 - (1.25 - sx) / DynamicLightField.RANGE), light[0], 1e-5);
            if (frame > 0)
                assertTrue(Math.abs(light[0] - previous) < .01);
            previous = light[0];
        }
    }
    @Test
    void filteredChannelsAndUnknownGeometryCannotAddEnergy() {
        float[] light = new float[4];
        DynamicLightVisualSample.merge(field(0, 0xFFFF, true), .5, .5, .5, 1.25, .5, .5, false, light);
        assertTrue(light[0] > 0);
        assertEquals(0, light[1]);
        assertEquals(0, light[2]);
        assertTrue(light[3] > 0);
        Arrays.fill(light, 0);
        var missing = new DynamicLightField(0, 0, 0, 0, new short[]{(short) 0xFFFF});
        DynamicLightVisualSample.merge(missing, .5, .5, .5, 1, .5, .5, false, light);
        assertArrayEquals(new float[4], light);
        DynamicLightVisualSample.merge(field(0, 0xFFFF, false), .5, .5, .5, 20, .5, .5, false, light);
        assertArrayEquals(new float[4], light);
    }
    @Test
    void blendingSourcesUsesMaximumNotAddition() {
        float[] light = new float[4];
        var red = field(0, 0xFF00, false);
        var blue = field(0, 0xF00F, false);
        DynamicLightVisualSample.merge(red, .5, .5, .5, .5, .5, .5, false, light);
        DynamicLightVisualSample.merge(blue, .5, .5, .5, .5, .5, .5, false, light);
        assertArrayEquals(new float[]{15, 0, 15, 15}, light);
    }
    /** One walk over the cells, or one sum for all channels, must not change a single bit of any channel. */
    @Test
    void everyChannelGetsWhatItsOwnSumGives() {
        var random = new Random(5);
        int radius = 9, n = DynamicLightField.cube(radius), lit = 0;
        for (int round = 0; round < 40; round++) {
            boolean shared = round % 2 == 0;
            short[] cells = new short[n], loss = new short[shared ? n : n * 4];
            // Some channels of some lights are 0.
            cells[n / 2] = (short) (random.nextInt(65536) & (round % 5 == 0 ? 0xF0FF : 0xFFFF));
            for (int i = 0; i < loss.length; i++)
                loss[i] = (short) (random.nextInt(6) == 0 ? DynamicLightField.BLOCKED : random.nextInt(1500));
            var field = DynamicLightField.fromOwned(3, 70, -5, radius, cells, loss);
            assertEquals(shared, field.sharesLoss());
            for (int i = 0; i < 2000; i++) {
                double sx = 3.5 + random.nextGaussian(), sy = 70.5 + random.nextGaussian(),
                    sz = -4.5 + random.nextGaussian();
                double x = sx + random.nextGaussian() * 5, y = sy + random.nextGaussian() * 5,
                    z = sz + random.nextGaussian() * 5;
                double maskX = x + random.nextInt(3) * .501 - .501;
                float[] light = {random.nextInt(3), random.nextInt(3), 0, 0}, expected = light.clone();
                DynamicLightVisualSample.mergeSurface(field, sx, sy, sz, x, y, z, maskX, y, z, false, light);
                mergeEachChannel(field, sx, sy, sz, x, y, z, maskX, y, z, expected);
                assertArrayEquals(expected, light);
                lit += light[3] > 0 ? 1 : 0;
            }
        }
        assertTrue(lit > 20_000, "Only " + lit + " points were lit");
    }
    /** What one channel at a time gave. */
    private static void mergeEachChannel(DynamicLightField field, double sx, double sy, double sz, double x, double y,
        double z, double maskX, double maskY, double maskZ, float[] light) {
        double dx = x - sx, dy = y - sy, dz = z - sz, distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance >= DynamicLightField.RANGE)
            return;
        int bx = (int) Math.floor(maskX - .5), by = (int) Math.floor(maskY - .5), bz = (int) Math.floor(maskZ - .5);
        double fx = maskX - .5 - bx, fy = maskY - .5 - by, fz = maskZ - .5 - bz;
        for (int channel = 0; channel < 4; channel++) {
            int lane = new int[]{2, 1, 0, 3}[channel];
            double value = 0;
            for (int corner = 0; corner < 8; corner++) {
                int xx = corner & 1, zz = corner >> 1 & 1, yy = corner >> 2;
                int px = bx + xx - field.x + field.radius, py = by + yy - field.y + field.radius,
                    pz = bz + zz - field.z + field.radius;
                if (px < 0 || py < 0 || pz < 0 || px >= field.side || py >= field.side || pz >= field.side)
                    continue;
                int loss = field.visualLoss(px + field.side * (pz + field.side * py), lane);
                if (loss != DynamicLightField.BLOCKED)
                    value += Math.max(0, 1 - (distance + loss / 256.0) / DynamicLightField.RANGE)
                        * ((xx == 0 ? 1 - fx : fx) * (yy == 0 ? 1 - fy : fy) * (zz == 0 ? 1 - fz : fz));
            }
            light[channel] = Math.max(light[channel], (float) (value * (field.emission() >>> lane * 4 & 15)));
        }
    }

}
