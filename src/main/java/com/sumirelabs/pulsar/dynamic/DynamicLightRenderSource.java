package com.sumirelabs.pulsar.dynamic;

/** Immutable CPU render position paired with the server's occlusion/filter field. */
public record DynamicLightRenderSource(DynamicLightField field, double x, double y, double z) {

    /** Farther than this from its field's centre, a source has teleported rather than outrun the field. */
    static final double TELEPORT_OFFSET = 16;

    public static DynamicLightRenderSource at(DynamicLightField field, double x, double y, double z) {
        double cx = field.x + .5, cy = field.y + .5, cz = field.z + .5;
        double dx = x - cx, dy = y - cy, dz = z - cz;
        double distanceSq = dx * dx + dy * dy + dz * dz;
        // Never drag an old mask through a teleport.
        if (!Double.isFinite(distanceSq) || distanceSq > TELEPORT_OFFSET * TELEPORT_OFFSET)
            return new DynamicLightRenderSource(field, cx, cy, cz);
        if (distanceSq <= DynamicLightField.MAX_RENDER_OFFSET * DynamicLightField.MAX_RENDER_OFFSET)
            return new DynamicLightRenderSource(field, x, y, z);
        // A fast source outruns its field until the server's replacement arrives. Snapping back to the field
        // centre made the light jump behind the source and forward again with every new field, which flickers;
        // stop at the edge of the captured geometry on the way to the source instead.
        double scale = DynamicLightField.MAX_RENDER_OFFSET / Math.sqrt(distanceSq);
        return new DynamicLightRenderSource(field, cx + dx * scale, cy + dy * scale, cz + dz * scale);
    }
    public boolean movedFrom(DynamicLightRenderSource previous) {
        return previous == null || previous.field != field || Math.abs(x - previous.x) > .1
            || Math.abs(y - previous.y) > .1 || Math.abs(z - previous.z) > .1;
    }
    public void sample(double px, double py, double pz, boolean own, float[] light) {
        DynamicLightVisualSample.merge(field, x, y, z, px, py, pz, own, light);
    }

}
