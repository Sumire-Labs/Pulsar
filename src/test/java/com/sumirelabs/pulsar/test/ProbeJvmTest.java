/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.test;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ProbeJvmTest {

    @TempDir Path directory;

    private static List<String> trickyArguments(String name) {
        return List.of("", "a b", "a\"b", "C:\\some path\\", "#comment", "@literal",
            "\tline one\nline two\r\f", name);
    }

    @Test
    void actualChildRetainsLongClasspathOrderAndQuotedArguments() throws Exception {
        // The @argument file under test needs Java 9; Java 8 children take their classpath from CLASSPATH.
        org.junit.jupiter.api.Assumptions.assumeFalse(ProbeJvm.legacyLauncher(), "Needs @argument files (Java 9+)");
        var charset = Charset.forName(System.getProperty("native.encoding")).newEncoder();
        String name = charset.canEncode("日本語ソ表") ? "日本語ソ表" : charset.canEncode("é") ? "é" : "portable";
        Path first = Files.createDirectory(directory.resolve("first " + name));
        Path second = Files.createDirectory(directory.resolve("second " + name));
        Files.writeString(first.resolve("pulsar-probe-order.txt"), "first");
        Files.writeString(second.resolve("pulsar-probe-order.txt"), "second");
        String testClasses = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
        String entry = File.pathSeparator + first;
        String classpath = String.join(File.pathSeparator, first.toString(), second.toString(), testClasses)
            + entry.repeat(32_768 / entry.length() + 1);
        assertTrue(classpath.length() > 32_767);
        Path expected = directory.resolve("expected.txt");
        Files.writeString(expected, classpath);
        var arguments = new ArrayList<>(List.of("-cp", classpath, Child.class.getName(), expected.toString(), name));
        arguments.addAll(trickyArguments(name));
        Path log = directory.resolve("child.log");
        var builder = ProbeJvm.builder(directory, arguments).directory(second.toFile());
        assertEquals(2, builder.command().size());
        Process child = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!child.waitFor(30, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            fail("Probe JVM timed out");
        }
        assertEquals(0, child.exitValue(),
            new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8));
    }

    public static final class Child {

        public static void main(String[] args) throws Exception {
            if (!Files.readString(Path.of(args[0])).equals(System.getProperty("java.class.path")))
                throw new AssertionError("Child classpath differs");
            try (var resource = Child.class.getResourceAsStream("/pulsar-probe-order.txt")) {
                if (resource == null
                    || !new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).equals("first"))
                    throw new AssertionError("Child resource order differs");
            }
            if (!Path.of("").toRealPath().getFileName().toString().equals("second " + args[1]))
                throw new AssertionError("Child working directory differs");
            if (!Arrays.asList(args).subList(2, args.length).equals(trickyArguments(args[1])))
                throw new AssertionError("Child arguments differ");
        }

    }

}
