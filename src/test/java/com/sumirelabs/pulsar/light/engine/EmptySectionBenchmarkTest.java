/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "pulsar.test.emptySectionBenchmark", matches = "true")
class EmptySectionBenchmarkTest {

    @TempDir Path directory;
    @Test
    void compareRealAccessorAcrossIsolatedJvms() throws Exception {
        for (int round = 0; round < 3; round++)
            for (boolean fast : new boolean[]{false, true}) {
                Path log = directory.resolve(round + "-" + fast + ".log");
                var process = ProbeJvm.builder(log.getParent(),
                    "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-Dpulsar.light.emptySectionFastPath=" + fast, "-cp", ProbeJvm.classpath("classpath"),
                    EmptySectionProbe.class.getName())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    fail("Accessor benchmark timed out");
                }
                // Keep the child exit status and ASCII measurement lines usable even if a
                // native diagnostic writes a message in the platform's code page.
                String output = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
                assertEquals(0, process.exitValue(), output);
                for (boolean populated : new boolean[]{false, true})
                    assertTrue(output.lines().anyMatch(line -> line.startsWith(
                        "EMPTY_ACCESS fast=" + fast + " populated=" + populated + " medianNs=")), output);
                output.lines().filter(line -> line.startsWith("EMPTY_ACCESS")).forEach(System.out::println);
            }
    }

}
