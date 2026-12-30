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

class PacketMixinCompatibilityTest {

    @TempDir Path directory;

    @Test
    void packetsRetainLightAndSpongeSnapshotsInEitherMixinOrder() throws Exception {
        Path config = directory.resolve("packet-mixins.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(config))) {
            for (String resource : List.of("pulsar-packet-test.mixins.json", "pulsar-sponge-packet-test.mixins.json",
                "pulsar-overwritten-chunk-update-test.mixins.json", "pulsar-sections-in-data-test.mixins.json")) {
                try (var input = getClass().getResourceAsStream("/" + resource)) {
                    assertNotNull(input);
                    jar.putNextEntry(new JarEntry(resource));
                    input.transferTo(jar);
                    jar.closeEntry();
                }
            }
        }
        for (String mode : List.of("vanilla", "sponge-first", "sponge-last", "overwritten-update",
            "sections-in-data")) {
            boolean sponge = mode.startsWith("sponge-");
            boolean overwritten = mode.equals("overwritten-update"), sectionsInData = mode.equals("sections-in-data");
            Path log = directory.resolve(mode + ".log");
            var command = List.of(
                "-Dfoundation.loadsall=true", "-Dissue24.packet=true", "-Dissue24.sponge=" + sponge,
                "-Dissue24.spongeFirst=" + mode.equals("sponge-first"),
                "-Dpulsar.overwrittenChunkUpdate=" + overwritten, "-Dpulsar.sectionsInData=" + sectionsInData,
                "-Djdk.net.unixdomain.tmpdir=" + directory.toAbsolutePath(), "-cp",
                config + System.getProperty("path.separator") + ProbeJvm.classpath("classpath"),
                com.sumirelabs.pulsar.test.ProbeJvm.LAUNCHER, "--gameDir", directory.toString(),
                "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
                "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker");
            Process child = ProbeJvm.builder(log.getParent(), command).directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
            if (!child.waitFor(60, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                fail("Packet probe timed out: " + Files.readString(log));
            }
            String output = Files.readString(log);
            assertEquals(0, child.exitValue(), mode + "\n" + output);
            assertTrue(output.contains("PACKET_LIGHT_PASS cases=12 sponge=" + sponge), output);
            assertTrue(output.contains("PACKET_SCALAR_SEAMS_PASS cases=2"), output);
            assertTrue(output.contains("BLOCK_EVENT_ORDER_PASS"), output);
            if (mode.equals("vanilla") || sectionsInData) {
                assertTrue(output.contains("CANONICAL_HANDSHAKE_PASS"), output);
                assertTrue(output.contains("CANONICAL_INITIAL_SYNC_PASS coordinates=49 packets=2"), output);
                assertTrue(output.contains("SECTION_PACKET_PASS type=BLOCK"), output);
            }
            if (overwritten)
                assertTrue(output.contains("OVERWRITTEN_CHUNK_UPDATE_PASS"), output);
            assertFalse(output.contains("@Redirect conflict"), output);
            System.out.println(mode + ": PACKET_LIGHT_PASS cases=12");
        }
    }

}
