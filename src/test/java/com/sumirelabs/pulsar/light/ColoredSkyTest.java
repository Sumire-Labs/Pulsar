/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

class ColoredSkyTest {

    /** Worlds that went wrong before, each for another reason. */
    private static final String WORLDS = "RGB_MAX/openRoof,RGB_MAX/true/0,RGB_MAX/true/203,RGB_MAX/true/1174,"
        + "RGB_MAX/true/1402,RGB_MAX/false/93,RGB_MAX/false/669,VANILLA/true/4,VANILLA/true/12,"
        + "SCALAR/false/283,SCALAR/false/490,SCALAR/false/809";
    @TempDir Path directory;

    @Test
    void skyLightNearStainedGlassMatchesRelightAfterLargeBuilds() throws Exception {
        Files.createDirectories(directory.resolve("config"));
        Files.writeString(directory.resolve("config/pulsar.cfg"),
            "general {\n I:configVersion=2\n S:lightingMode=RGB\n}\n");
        Path config = directory.resolve("colored-sky-probe.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config));
            var input = getClass().getResourceAsStream("/pulsar-palette-test.mixins.json")) {
            assertNotNull(input);
            jar.putNextEntry(new JarEntry("pulsar-palette-test.mixins.json"));
            input.transferTo(jar);
            jar.closeEntry();
        }
        Path log = directory.resolve("probe.log");
        Process process = ProbeJvm.builder(log.getParent(),
            "-ea:com.sumirelabs...", "-Dfoundation.loadsall=true", "-Dpulsar.coloredSkyProbe=true",
            "-Dpulsar.coloredSky.worlds=" + System.getProperty("pulsar.coloredSky.worlds", WORLDS),
            "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(),
            "-cp", config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
            ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
            "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
            "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker")
            .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(300, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Colored sky probe timed out");
        }
        String output = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        output.lines().filter(line -> line.startsWith("COLORED_SKY")).forEach(System.out::println);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("COLORED_SKY_PASS"), output);
    }

}
