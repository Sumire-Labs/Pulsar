/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

/** FluidLightBridge looks for Fluidlogged API only once, so this runs in a JVM where it is present. */
class ExtendedFluidLightTest {

    @TempDir Path directory;

    @Test
    void storedFluidsAreFoundAndSampledAtEveryHeight() throws Exception {
        Files.createDirectories(directory.resolve("config"));
        Files.writeString(directory.resolve("config/pulsar.cfg"),
            "general {\n I:configVersion=2\n S:lightingMode=RGB\n}\n");
        Path config = directory.resolve("fluid-probe.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config));
            var input = getClass().getResourceAsStream("/pulsar-fluid-test.mixins.json")) {
            assertNotNull(input);
            jar.putNextEntry(new JarEntry("pulsar-fluid-test.mixins.json"));
            input.transferTo(jar);
            jar.closeEntry();
        }
        Path log = directory.resolve("probe.log");
        var process = ProbeJvm.builder(directory,
            "-Dfoundation.loadsall=true", "-Dpulsar.fluidProbe=true",
            "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(),
            "-cp", config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
            ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
            "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
            "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker")
            .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Fluid probe timed out");
        }
        String output = new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("EXTENDED_FLUID_PASS"), output);
    }

}
