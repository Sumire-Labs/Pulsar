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

class SkyBatchTest {

    @TempDir Path directory;

    @Test
    void incrementalSkylightMatchesRelightAfterGameLikeEditBatches() throws Exception {
        Path config = directory.resolve("sky-batch-mixins.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config))) {
            try (var input = getClass().getResourceAsStream("/pulsar-region-test.mixins.json")) {
                assertNotNull(input);
                jar.putNextEntry(new JarEntry("pulsar-region-test.mixins.json"));
                input.transferTo(jar);
                jar.closeEntry();
            }
        }
        Path log = directory.resolve("sky-batch.log");
        var command = List.of("-ea", "-Dfoundation.loadsall=true", "-Dpulsar.skyBatch=true",

            "-Dpulsar.skyBatch.seeds=" + Integer.getInteger("pulsar.skyBatch.seeds", 40),
            "-Dpulsar.skyBatch.batches=" + Integer.getInteger("pulsar.skyBatch.batches", 30),
            "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(), "-cp",
            config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
            com.sumirelabs.pulsar.test.ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
            "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
            "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker");
        Process child = ProbeJvm.builder(log.getParent(), command).directory(directory.toFile())
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!child.waitFor(300, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("Sky batch probe timed out: " + Files.readString(log));
        }
        String output = Files.readString(log);
        output.lines().filter(line -> line.startsWith("SKY_BATCH")).forEach(System.out::println);
        assertEquals(0, child.exitValue(), output);
        output.lines().filter(line -> line.startsWith("SKY_PACKET")).forEach(System.out::println);
        assertTrue(output.contains("SKY_PACKET_PASS"), output);
        assertTrue(output.contains("SKY_BATCH_PASS"), output.lines().filter(l -> l.startsWith("SKY_BATCH"))
            .reduce("", (a, b) -> a + "\n" + b));
    }

}
