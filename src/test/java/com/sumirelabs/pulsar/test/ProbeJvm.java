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

    public static ProcessBuilder builder(Path argumentDirectory, List<String> arguments) throws IOException {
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
