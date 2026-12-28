/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.light.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceLightSolverTest {

    @TempDir Path directory;
    @Test
    void propagationAndIncrementalEditsMatchIndependentRelaxation() throws Exception {
        String output = run();
        assertTrue(output.contains("REFERENCE_LIGHT_PASS comparisons=1488 cellsPerComparison=16384"), output);
        output.lines().filter(s -> s.startsWith("REFERENCE_LIGHT_PASS")).forEach(System.out::println);
    }

    @Test
    void randomEditsMatchIndependentRelaxation() throws Exception {
        String output = run("6", "30");
        assertTrue(output.contains("RANDOM_EDITS_PASS"), output);
    }

    private String run(String... arguments) throws Exception {
        Path log = directory.resolve("reference.log");
        var command = new ArrayList<>(
            List.of("-cp", ProbeJvm.classpath("classpath"), ReferenceLightProbe.class.getName()));
        command.addAll(List.of(arguments));
        Process child = ProbeJvm.builder(log.getParent(), command)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!child.waitFor(60, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("Reference solver timeout");
        }
        String output = new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, child.exitValue(), output);
        return output;
    }

}
