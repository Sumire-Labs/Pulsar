package com.sumirelabs.pulsar.dynamic;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Per-section light lists and remembered cells must give exactly what testing every light gave. */
class DynamicLightClientCullingTest {

    @AfterEach
    void clear() throws Exception {
        write("clientThread", null);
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

    /** Blocks out of reach of every light are left out early, but none that a light still reaches. */
    @Test
    void lightReachesAsFarAsItsFieldAndPosition() throws Exception {
        int size = DynamicLightField.cube(DynamicLightField.CAPTURE_RADIUS);
        short[] cells = new short[size];
        java.util.Arrays.fill(cells, (short) 0xFFFF);
        var plain = new DynamicLightField(100, 64, -100, DynamicLightField.CAPTURE_RADIUS, cells);
        var drawn = new DynamicLightField(100, 64, -100, DynamicLightField.CAPTURE_RADIUS, cells, new short[size * 4]);
        for (int way = 0; way < 7; way++) {
            // As far from the center of its field as a light is drawn, one way after another; the last has no position.
            double far = way % 2 == 0 ? DynamicLightField.MAX_RENDER_OFFSET : -DynamicLightField.MAX_RENDER_OFFSET;
            Map<Integer, DynamicLightField> fields = Map.of(1, way == 6 ? plain : drawn);
            Map<Integer, DynamicLightRenderSource> sources = way == 6 ? Map.of()
                : Map.of(1, DynamicLightRenderSource.at(drawn, 100.5 + (way < 2 ? far : 0),
                    64.5 + (way == 2 || way == 3 ? far : 0), -99.5 + (way > 3 ? far : 0)));
            install(fields, sources);
            int lit = 0;
            for (int x = 83; x <= 117; x++)
                for (int y = 47; y <= 81; y++)
                    for (int z = -117; z <= -83; z++) {
                        int expected = bruteCell(fields, sources, x, y, z);
                        if (expected != cell(x, y, z))
                            fail("Light " + way + " at " + x + "," + y + "," + z + ": " + cell(x, y, z) + " instead of "
                                + expected);
                        lit += expected != 0 ? 1 : 0;
                    }
            assertTrue(lit > 1000, "Only " + lit + " blocks were lit");
        }
    }

    /** The client thread and every other one compute a cell once, until the lights change. */
    @Test
    void cellsAreRememberedForOnePublication() throws Exception {
        int radius = 9, size = DynamicLightField.cube(radius);
        short[] cells = new short[size], losses = new short[size];
        cells[size / 2] = (short) 0xFFFF;
        var field = DynamicLightField.fromOwned(0, 64, 0, radius, cells, losses);
        // Dark, but with it the lights reach over all the places below.
        var distant = new DynamicLightField(1 << 20, 64 + (1 << 20), 1 << 20, 0, new short[1]);
        var fields = Map.of(1, field, 2, distant);
        for (Thread client : new Thread[]{null, Thread.currentThread()}) {
            write("clientThread", client);
            java.util.Arrays.fill(losses, (short) 0);
            install(fields, Map.of(1, DynamicLightRenderSource.at(field, .5, 64.5, .5)));
            int before = cell(2, 64, 0);
            assertEquals(0xBBBB, before);
            // The same field gives something else now, which only a cell computed again shows.
            java.util.Arrays.fill(losses, (short) 512);
            assertEquals(before, cell(2, 64, 0), "Computed again without a new publication");
            // Cells this far apart share a slot, however large the cache is.
            for (int[] far : new int[][]{{1 << 20, 0, 0}, {0, 1 << 20, 0}, {0, 0, 1 << 20}}) {
                assertEquals(0, cell(2 + far[0], 64 + far[1], far[2]), "Got what another place gave");
                assertEquals(0x7777, cell(2, 64, 0), "Got what another place gave");
            }
            // A mesh keeps the publication it began with, whatever is published and sampled meanwhile.
            java.util.Arrays.fill(losses, (short) 0);
            DynamicLightClient.publish();
            var pinned = (DynamicLightClient.ReadView) read("publication");
            assertEquals(before, cell(2, 64, 0), "A new publication got the cell of the last one");
            install(fields, Map.of(1, DynamicLightRenderSource.at(field, 1.5, 64.5, .5)));
            assertEquals(0xDDDD, cell(2, 64, 0));
            assertEquals(before, DynamicLightClient.sample(pinned, 2, 64, 0));
            assertEquals(0xDDDD, cell(2, 64, 0));
        }
    }
    private static int cell(int x, int y, int z) throws Exception {
        return DynamicLightClient.sample((DynamicLightClient.ReadView) read("publication"), x, y, z);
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
