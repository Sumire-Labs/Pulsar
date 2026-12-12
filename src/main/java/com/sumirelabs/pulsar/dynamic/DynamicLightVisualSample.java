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
        // The eight stencil corners are the same for every channel; resolve them once.
        int[] index = CORNERS.get();
        double[] weight = WEIGHTS.get();
        int ox = bx - field.x + field.radius, oy = by - field.y + field.radius, oz = bz - field.z + field.radius;
        int corner = 0;
        for (int yy = 0; yy < 2; yy++)
            for (int zz = 0; zz < 2; zz++)
                for (int xx = 0; xx < 2; xx++, corner++) {
                    int px = ox + xx, py = oy + yy, pz = oz + zz;
                    if (px < 0 || py < 0 || pz < 0 || px >= field.side || py >= field.side || pz >= field.side) {
                        index[corner] = -1;
                        continue;
                    }
                    index[corner] = px + field.side * (pz + field.side * py);
                    weight[corner] = (xx == 0 ? 1 - fx : fx) * (yy == 0 ? 1 - fy : fy) * (zz == 0 ? 1 - fz : fz);
                }
        for (int channel = 0; channel < 4; channel++) {
            int lane = channel == 0 ? 2 : channel == 2 ? 0 : channel;
            int strength = emission >>> (lane * 4) & 15;
            if (strength == 0)
                continue; // Contributes nothing: light is never negative.
            double value = 0;
            for (corner = 0; corner < 8; corner++) {
                if (index[corner] < 0)
                    continue;
                int loss = field.visualLoss(index[corner], lane);
                if (loss == DynamicLightField.BLOCKED)
                    continue;
                value += Math.max(0, 1 - (distance + loss / 256.0) / DynamicLightField.RANGE) * weight[corner];
            }
            light[channel] = Math.max(light[channel], (float) (value * strength));
        }
    }

    private static final ThreadLocal<int[]> CORNERS = ThreadLocal.withInitial(() -> new int[8]);
    private static final ThreadLocal<double[]> WEIGHTS = ThreadLocal.withInitial(() -> new double[8]);

}
