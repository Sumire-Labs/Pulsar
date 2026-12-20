/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Explicit opt-in: CI without a GPU still runs the shader contract/unit tests. */
class RgbShaderGpuTest {

    @TempDir Path directory;
    @Test
    void actualGpuCompilesAndRendersTheLightfield() throws Exception {
        assumeTrue(Boolean.getBoolean("pulsar.test.gpu"), "Enable with -PpulsarGpuTests=true");
        Path log = directory.resolve("gpu.log");
        var process = ProbeJvm.builder(log.getParent(),
            "-cp", ProbeJvm.classpath("gpuClasspath") + System.getProperty("path.separator")
                + ProbeJvm.classpath("classpath"),
            "com.sumirelabs.pulsar.rgb.RgbShaderGpuProbe")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("GPU probe timeout");
        }
        String output = Files.readString(log);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.lines().anyMatch("RGB_GPU_PASS cases=10"::equals), output);
        System.out.println(output);
    }

}
