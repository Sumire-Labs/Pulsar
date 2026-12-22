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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

class SpongeSpawnerCompatibilityTest {

    @TempDir Path directory;

    @Test
    void spawnFilterLoadsBesideSpongesSpawnerInEitherMixinOrder() throws Exception {
        Path config = directory.resolve("spawner-mixins.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config))) {
            for (String resource : List.of("pulsar-spawner-test.mixins.json",
                "pulsar-sponge-spawner-test.mixins.json")) {
                try (var input = getClass().getResourceAsStream("/" + resource)) {
                    assertNotNull(input);
                    jar.putNextEntry(new JarEntry(resource));
                    input.transferTo(jar);
                    jar.closeEntry();
                }
            }
        }
        for (boolean spongeFirst : new boolean[]{true, false}) {
            String mode = spongeFirst ? "sponge-first" : "sponge-last";
            Path log = directory.resolve(mode + ".log");
            var command = List.of(
                "-Dfoundation.loadsall=true", "-Dpulsar.spongeSpawner=true",
                "-Dpulsar.spongeSpawner.first=" + spongeFirst,
                "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(), "-cp",
                config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
                ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
                "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
                "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker");
            Process child = ProbeJvm.builder(log.getParent(), command).directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
            if (!child.waitFor(60, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                fail("Sponge spawner probe timed out: " + Files.readString(log));
            }
            String output = Files.readString(log);
            assertEquals(0, child.exitValue(), mode + "\n" + output);
            assertTrue(output.contains("SPONGE_SPAWNER_PASS spawned=3"), mode + "\n" + output);
            System.out.println(mode + ": SPONGE_SPAWNER_PASS");
        }
    }

}
