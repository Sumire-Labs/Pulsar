/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.memory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "pulsar.test.memoryBenchmark", matches = "true")
class MemoryFootprintTest {

    @TempDir Path directory;
    @Test
    void measureOwnedStructuresWithInstrumentation() throws Exception {
        Path agent = directory.resolve("agent.jar");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", MemoryAgent.class.getName());
        String resource = MemoryAgent.class.getName().replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(agent), manifest);
            var in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in);
            out.putNextEntry(new JarEntry(resource));
            in.transferTo(out);
            out.closeEntry();
        }
        for (int run = 0; run < 3; run++) {
            Path log = directory.resolve("memory-" + run + ".log");
            var process = ProbeJvm.builder(log.getParent(),
                "-Xmx512m", "-XX:+UseCompressedOops",
                "-javaagent:" + agent, "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
                "-cp", ProbeJvm.classpath("classpath"), "com.sumirelabs.pulsar.rgb.MemoryFootprintProbe")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                fail("Memory probe timeout");
            }
            String output = new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            checkMeasurements(output);
        }
    }

    private static void checkMeasurements(String output) {
        Set<String> missing = new HashSet<>(List.of("MEMORY alfheim-initial-queue-model",
            "MEMORY scalar-metadata-4096-empty-chunks", "MEMORY rgb-metadata-4096-empty-chunks",
            "MEMORY sky-import-256-gradient", "SKY_IMPORT"));
        for (int sections : new int[]{16, 64})
            for (String type : List.of("scalar-engines", "rgb-engines", "rgb-storage"))
                missing.add("MEMORY " + type + "-" + sections);
        for (String kind : List.of("empty", "gray", "colored", "flat", "sky")) {
            for (String type : List.of("snapshots-256-", "snapshot-plus-canonical-copy-",
                "snapshot-plus-canonical-shared-"))
                missing.add("MEMORY " + type + kind);
            missing.add("PUBLICATION " + kind);
        }
        for (boolean optimized : new boolean[]{false, true}) {
            for (int writes : new int[]{1, 3})
                missing.add("SKY_IMPORT writes=" + writes + " optimized=" + optimized);
            for (String shape : List.of("open", "roof", "dense")) {
                missing.add("MEMORY client-sky-" + shape + "-" + optimized);
                missing.add("CLIENT_SKY " + shape + " optimized=" + optimized);
            }
        }
        output.lines().filter(line -> line.startsWith("MEMORY ") || line.startsWith("PUBLICATION ")
            || line.startsWith("SKY_IMPORT ") || line.startsWith("CLIENT_SKY ")).forEach(line -> {
                boolean footprint = line.startsWith("MEMORY ");
                int fields = line.indexOf(footprint ? " bytes=" : " medianNs=");
                assertTrue(fields > 0, line);
                assertTrue(missing.remove(line.substring(0, fields)), "Unknown or duplicate measurement: " + line);
                assertTrue(line.substring(fields).matches(footprint
                    ? " bytes=[1-9][0-9]*"
                    : " medianNs=[1-9][0-9]* allocatedBytes=[0-9]+"), line);
                System.out.println(line);
            });
        assertTrue(missing.isEmpty(), () -> "Missing memory measurements: " + missing);
    }

}
