/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

class RegionExclusionTest {

    @TempDir Path directory;
    @Test
    void overlappingReadHalosMatchSerialLightAndNeverEscapeWriteRegions() throws Exception {
        run(false);
    }
    @Test
    @EnabledIfSystemProperty(named = "pulsar.benchmark.region", matches = "true")
    void measureNativeRegionTasks() throws Exception {
        run(true);
    }
    private void run(boolean benchmark) throws Exception {
        Path config = directory.resolve("region-mixins.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config))) {
            for (String resource : List.of("pulsar-region-test.mixins.json", "pulsar-region-audit.mixins.json")) {
                try (var input = getClass().getResourceAsStream("/" + resource)) {
                    assertNotNull(input);
                    jar.putNextEntry(new JarEntry(resource));
                    input.transferTo(jar);
                    jar.closeEntry();
                }
            }
        }
        Path log = directory.resolve("region.log");
        boolean audit = !benchmark && !Boolean.getBoolean("pulsar.region.noAudit");
        var command = List.of(
            benchmark ? "-da" : "-ea", "-Dfoundation.loadsall=true", "-Dpulsar.region=true",
            "-Dpulsar.region.audit=" + audit,
            "-Dpulsar.region.rounds=" + Integer.getInteger("pulsar.region.rounds", 8),
            "-Dpulsar.region.benchmark=" + benchmark,
            "-Dpulsar.region.distance=" + Integer.getInteger("pulsar.region.distance", 4),
            "-Dpulsar.region.scheduler=" + Boolean.getBoolean("pulsar.region.scheduler"),
            "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(), "-cp",
            config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
            com.sumirelabs.pulsar.test.ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
            "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
            "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker");
        Process child = ProbeJvm.builder(log.getParent(), command).directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile()).start();
        if (!child.waitFor(120, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("Region probe timed out: " + Files.readString(log));
        }
        String output = Files.readString(log);
        assertEquals(0, child.exitValue(), output);
        if (benchmark) {
            checkBenchmark(output, Integer.getInteger("pulsar.region.distance", 4),
                Boolean.getBoolean("pulsar.region.scheduler"));
        } else {
            assertTrue(output.contains("REGION_CHECK_PASS audit=" + audit), output);
            if (audit)
                assertFalse(output.contains("writes=0"), output);
        }
        output.lines().filter(line -> line.startsWith("REGION") || line.startsWith("PIPELINE"))
            .forEach(System.out::println);
    }

    private static void checkBenchmark(String output, int distance, boolean scheduler) {
        List<String> regions = output.lines().filter(line -> line.startsWith("REGION ")).toList();
        List<String> pipelines = output.lines().filter(line -> line.startsWith("PIPELINE ")).toList();
        assertEquals(6, regions.size(), output);
        assertEquals(scheduler ? 6 : 0, pipelines.size(), output);
        for (int spacing : new int[]{0, 4, 5}) {
            for (boolean shapes : new boolean[]{false, true}) {
                String scenario = " spacing=" + spacing + " shapes=" + shapes;
                var format = Pattern.compile("REGION distance=" + distance + scenario
                    + " medianNs=([1-9][0-9]*) p95Ns=([1-9][0-9]*) maxJobs=[1-9][0-9]* hash=-?[0-9]+");
                var row = regions.stream().map(format::matcher).filter(matcher -> matcher.matches()).findFirst();
                assertTrue(row.isPresent(), () -> "Missing or malformed REGION" + scenario + "\n" + regions);
                assertTrue(Long.parseLong(row.get().group(1)) <= Long.parseLong(row.get().group(2)), row.get().group());
                if (scheduler) {
                    var pipeline = Pattern.compile("PIPELINE warmup=[0-9]+ samples=[1-9][0-9]*"
                        + " tasksPerBatch=([0-9]+\\.[0-9]+)" + scenario);
                    var tasks = pipelines.stream().map(pipeline::matcher).filter(matcher -> matcher.matches())
                        .findFirst();
                    assertTrue(tasks.isPresent(), () -> "Missing or malformed PIPELINE" + scenario + "\n" + pipelines);
                    assertTrue(Double.parseDouble(tasks.get().group(1)) > 0, tasks.get().group());
                }
            }
        }
    }

}
