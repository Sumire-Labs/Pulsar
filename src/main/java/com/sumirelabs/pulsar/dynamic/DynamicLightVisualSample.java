package com.sumirelabs.pulsar.dynamic;

/** Continuous object-light sampling of the same immutable loss mask used by terrain. RGBA = RGB + scalar. */
public final class DynamicLightVisualSample {

    private DynamicLightVisualSample() {}
    public static void merge(DynamicLightField field, double sx, double sy, double sz, double x, double y, double z,
        boolean ownSource, float[] light) {
        mergeSurface(field, sx, sy, sz, x, y, z, x, y, z, ownSource, light);
    }
    public static void mergeSurface(DynamicLightField field, double sx, double sy, double sz, double x, double y,
        double z,
        double maskX, double maskY, double maskZ, boolean ownSource, float[] light) {
        int emission = field.emission();
        if (ownSource) {
            // An emitter illuminates itself at its source strength, including near opaque floors.
            // This only applies to the matching source entity; it never bypasses filters for another object.
            for (int channel = 0; channel < 4; channel++) {
                int lane = channel == 0 ? 2 : channel == 2 ? 0 : channel;
                light[channel] = Math.max(light[channel], emission >>> (lane * 4) & 15);
            }
            return;
        }
        double dx = x - sx, dy = y - sy, dz = z - sz, distanceSq = dx * dx + dy * dy + dz * dz;
        // Terrain meshes call this per vertex and source: reject before the square root.
        if (!(distanceSq < DynamicLightField.RANGE * DynamicLightField.RANGE) || !field.hasVisualData())
            return;
        double distance = Math.sqrt(distanceSq);
        int bx = (int) Math.floor(maskX - .5), by = (int) Math.floor(maskY - .5), bz = (int) Math.floor(maskZ - .5);
        double fx = maskX - .5 - bx, fy = maskY - .5 - by, fz = maskZ - .5 - bz;
        int ox = bx - field.x + field.radius, oy = by - field.y + field.radius, oz = bz - field.z + field.radius;
        // The share of each channel that arrives, summed over the eight cells around the point. Without colored
        // filters nearby all channels lose the same, and one sum serves them all.
        boolean shared = field.sharesLoss();
        double red = 0, green = 0, blue = 0, scalar = 0;
        for (int yy = 0; yy < 2; yy++)
            for (int zz = 0; zz < 2; zz++)
                for (int xx = 0; xx < 2; xx++) {
                    int px = ox + xx, py = oy + yy, pz = oz + zz;
                    if (px < 0 || py < 0 || pz < 0 || px >= field.side || py >= field.side || pz >= field.side)
                        continue;
                    int cell = px + field.side * (pz + field.side * py);
                    double weight = (xx == 0 ? 1 - fx : fx) * (yy == 0 ? 1 - fy : fy) * (zz == 0 ? 1 - fz : fz);
                    red += arriving(distance, field.visualLoss(cell, 2)) * weight;
                    if (shared)
                        continue;
                    green += arriving(distance, field.visualLoss(cell, 1)) * weight;
                    blue += arriving(distance, field.visualLoss(cell, 0)) * weight;
                    scalar += arriving(distance, field.visualLoss(cell, 3)) * weight;
                }
        if (shared)
            green = blue = scalar = red;
        light[0] = Math.max(light[0], (float) (red * (emission >>> 8 & 15)));
        light[1] = Math.max(light[1], (float) (green * (emission >>> 4 & 15)));
        light[2] = Math.max(light[2], (float) (blue * (emission & 15)));
        light[3] = Math.max(light[3], (float) (scalar * (emission >>> 12 & 15)));
    }
    /** What is left of a light's strength after a distance and the extra loss of one cell. */
    private static double arriving(double distance, int loss) {
        return loss == DynamicLightField.BLOCKED
            ? 0
            : Math.max(0, 1 - (distance + loss / 256.0) / DynamicLightField.RANGE);
    }

}
