/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.test;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/** Starts the same JDK as the test worker with the original, ordered application classpath. */
public final class ProbeJvm {

    private ProbeJvm() {}

    /** Main class that starts the game for a probe: LaunchWrapper, which Forge and its forks share. */
    public static final String LAUNCHER = "net.minecraft.launchwrapper.Launch";

    public static String classpath(String name) throws IOException {
        String file = System.getProperty("pulsar.test.classpathsFile");
        String value;
        if (file == null) {
            // Standalone test runners can still supply the original properties directly.
            value = System.getProperty("pulsar.test." + name);
        } else {
            Properties paths = new Properties();
            try (var reader = Files.newBufferedReader(Path.of(file))) {
                paths.load(reader);
            }
            value = paths.getProperty(name);
        }
        if (value == null && name.equals("celeritasClasspath"))
            return "";
        if (value == null || value.isEmpty() && !name.equals("celeritasClasspath"))
            throw new IllegalStateException("Missing probe classpath: " + name);
        return value;
    }

    public static ProcessBuilder builder(Path argumentDirectory, String... arguments) throws IOException {
        return builder(argumentDirectory, List.of(arguments));
    }

    /** Java 8, which Forge runs on, has no @argument files. */
    public static boolean legacyLauncher() {
        return System.getProperty("java.specification.version").startsWith("1.");
    }

    /**
     * Java 8: the classpath, the only argument long enough to pass the command-line limit, goes through
     * the CLASSPATH variable and the rest onto the command line.
     */
    private static ProcessBuilder legacyBuilder(List<String> arguments) {
        var command = new java.util.ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classpath = null;
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (classpath == null && (argument.equals("-cp") || argument.equals("-classpath")))
                classpath = arguments.get(++i);
            else
                command.add(argument);
        }
        var builder = new ProcessBuilder(command);
        if (classpath != null) {
            if (classpath.length() > 32_000)
                throw new IllegalStateException("Probe classpath too long for Java 8: " + classpath.length());
            builder.environment().put("CLASSPATH", classpath);
        }
        return builder;
    }

    public static ProcessBuilder builder(Path argumentDirectory, List<String> arguments) throws IOException {
        if (legacyLauncher())
            return legacyBuilder(arguments);
        Path file = Files.createTempFile(argumentDirectory, "java-", ".args").toAbsolutePath();
        // The native JDK launcher reads @files before Java's UTF-8 default charset is active.
        var encoder = Charset.forName(System.getProperty("native.encoding")).newEncoder();
        try (var out = new BufferedOutputStream(Files.newOutputStream(file))) {
            for (String argument : arguments) {
                out.write('"');
                var bytes = encoder.encode(CharBuffer.wrap(argument));
                while (bytes.hasRemaining()) {
                    int b = Byte.toUnsignedInt(bytes.get());
                    // The launcher tokenizes bytes. In MS932 even a character such as 表
                    // contains a trailing 0x5c which must survive the quoted-token parser.
                    switch (b) {
                        case '\\', '"' -> {
                            out.write('\\');
                            out.write(b);
                        }
                        case '\n' -> {
                            out.write('\\');
                            out.write('n');
                        }
                        case '\r' -> {
                            out.write('\\');
                            out.write('r');
                        }
                        case '\t' -> {
                            out.write('\\');
                            out.write('t');
                        }
                        case '\f' -> {
                            out.write('\\');
                            out.write('f');
                        }
                        case 0 -> throw new IllegalArgumentException("Null byte in probe argument");
                        default -> out.write(b);
                    }
                }
                out.write('"');
                out.write('\n');
            }
        }
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + file);
    }

}
