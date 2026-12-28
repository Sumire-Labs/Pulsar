/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sumirelabs.pulsar.test.ProbeJvm;

import static org.junit.jupiter.api.Assertions.*;

class ChunkBorderLightTest {

    @TempDir Path directory;

    @Test
    void lightAcrossChunksMatchesOneFloodOverAllOfThem() throws Exception {
        Path log = directory.resolve("chunk-border.log");
        var child = ProbeJvm.builder(log.getParent(),
            "-cp", ProbeJvm.classpath("classpath"), ChunkBorderLightProbe.class.getName(), "0", "12", "40")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!child.waitFor(120, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("Chunk border probe timeout");
        }
        String output = new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, child.exitValue(), output);
        assertTrue(output.contains("CHUNK_BORDER_PASS"), output);
    }

}
