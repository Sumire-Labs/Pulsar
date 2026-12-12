package com.sumirelabs.pulsar.dynamic;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Per-section light lists must give exactly what testing every light gave. */
class DynamicLightClientCullingTest {

    @AfterEach
    void clear() throws Exception {
        install(Map.of(), Map.of());
    }

    @Test
    void sectionCullingMatchesTestingEveryLight() throws Exception {
        var random = new Random(7);
        var fields = new HashMap<Integer, DynamicLightField>();
        var sources = new HashMap<Integer, DynamicLightRenderSource>();
        for (int id = 0; id < 120; id++) {
            int radius = 1 + random.nextInt(14), size = DynamicLightField.cube(radius);
            short[] cells = new short[size], losses = new short[size * 4];
            for (int i = 0; i < size; i++) {
                cells[i] = (short) random.nextInt(65536);
                for (int lane = 0; lane < 4; lane++)
                    losses[4 * i
                        + lane] = (short) (random.nextInt(8) == 0 ? DynamicLightField.BLOCKED : random.nextInt(900));
            }
            int x = random.nextInt(96) - 48, y = 40 + random.nextInt(40), z = random.nextInt(96) - 48;
            // A third of the lights carry no visual data and use the propagated cells instead.
            var field = new DynamicLightField(x, y, z, radius, cells, id % 3 == 0 ? null : losses);
            fields.put(id, field);
            if (id % 5 != 0)
                sources.put(id, DynamicLightRenderSource.at(field, x + random.nextDouble() * 3, y + random.nextDouble(),
                    z + random.nextDouble() * 3));
        }
        install(fields, sources);
        Object view = read("publication");
        Method sampleCell = DynamicLightClient.class.getDeclaredMethod("sampleCell", view.getClass(), int.class,
            int.class,
            int.class);
        sampleCell.setAccessible(true);
        float[] culled = new float[4], expected = new float[4];
        for (int i = 0; i < 20_000; i++) {
            double x = random.nextDouble() * 110 - 55, y = 30 + random.nextDouble() * 60,
                z = random.nextDouble() * 110 - 55;
            int nx = random.nextInt(3) - 1, ny = nx == 0 ? random.nextInt(3) - 1 : 0, nz = nx == 0 && ny == 0 ? 1 : 0;
            DynamicLightClient.sampleSurface(x, y, z, nx, ny, nz, culled);
            java.util.Arrays.fill(expected, 0);
            for (var source : sources.values())
                DynamicLightVisualSample.mergeSurface(source.field(), source.x(), source.y(), source.z(), x, y, z,
                    x + nx * .501, y + ny * .501, z + nz * .501, false, expected);
            assertArrayEquals(expected, culled, "surface at " + x + "," + y + "," + z);

            int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
            assertEquals(bruteCell(fields, sources, bx, by, bz), (int) sampleCell.invoke(null, view, bx, by, bz),
                "cell at " + bx + "," + by + "," + bz);
        }
    }

    /** The sampling sampleCell did before culling. */
    private static int bruteCell(Map<Integer, DynamicLightField> fields, Map<Integer, DynamicLightRenderSource> sources,
        int x, int y, int z) {
        int value = 0;
        float[] light = new float[4];
        for (var entry : fields.entrySet()) {
            var field = entry.getValue();
            var source = sources.get(entry.getKey());
            if (!field.hasVisualData() || source == null || source.field() != field)
                value = DynamicLightField.merge(value, field.get(x, y, z));
            else
                source.sample(x + .5, y + .5, z + .5, false, light);
        }
        int sampled = (int) light[2] | (int) light[1] << 4 | (int) light[0] << 8 | (int) light[3] << 12;
        return DynamicLightField.merge(value, sampled);
    }

    private static void install(Map<Integer, DynamicLightField> fields, Map<Integer, DynamicLightRenderSource> sources)
        throws Exception {
        write("fields", Map.copyOf(fields));
        write("renderSources", Map.copyOf(sources));
        DynamicLightClient.publish();
    }
    private static void write(String name, Object value) throws Exception {
        Field field = DynamicLightClient.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }
    private static Object read(String name) throws Exception {
        Field field = DynamicLightClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

}
