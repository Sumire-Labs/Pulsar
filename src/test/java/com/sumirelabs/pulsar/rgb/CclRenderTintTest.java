/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

/** GregTech blocks draw through CodeChickenLib's dispatcher subclass; they must receive the same RGB tint. */
class CclRenderTintTest {

    @TempDir Path home;
    @Test
    void cclDispatcherBlocksReceiveRgbTint() throws Exception {
        Files.createDirectories(home.resolve("config"));
        Files.writeString(home.resolve("config/pulsar.cfg"),
            "general {\nI:configVersion=2\nS:lightingMode=RGB\n}\n");
        Path log = home.resolve("probe.log");
        var command = List.of("-Dfoundation.loadsall=true", "-Dpulsar.cclRenderProbe=true", "-cp",
            ProbeJvm.classpath("classpath"), com.sumirelabs.pulsar.test.ProbeJvm.LAUNCHER, "--gameDir", home.toString(),
            "--tweakClass", "com.sumirelabs.pulsar.light.nativeprobe.CornerLightTweaker",
            "--tweakClass", "org.spongepowered.asm.launch.MixinTweaker");
        Process child = ProbeJvm.builder(home, command).directory(home.toFile()).redirectErrorStream(true)
            .redirectOutput(log.toFile()).start();
        if (!child.waitFor(60, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("CCL render probe timed out");
        }
        String output = Files.readString(log);
        output.lines().filter(line -> line.startsWith("CCL_")).forEach(System.out::println);
        assertEquals(0, child.exitValue(), output);
        assertTrue(output.contains("CCL_RENDER_PASS"), output);
    }

}
