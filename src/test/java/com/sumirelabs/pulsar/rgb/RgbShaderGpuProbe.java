/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** Hidden 1x1 framebuffer test of the shipped GLSL; does not open a game or user world. */
public final class RgbShaderGpuProbe {

    private static int program, indexTexture, checkedPixels;
    public static void main(String[] args) throws Exception {
        if (!glfwInit())
            throw new AssertionError("GLFW initialization failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(16, 16, "Pulsar GPU test", 0, 0);
            if (window == 0)
                throw new AssertionError("OpenGL context unavailable");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println("GPU: " + glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
            String vertex = """
                #version 330 core
                uniform mat4 iris_ModelViewMatrix;
                uniform vec4 iris_Vertex;
                void main() {
                    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
                }
                """;
            String fragment = """
                #version 330 core
                uniform sampler2D lightmap;
                uniform vec2 coordinates;
                out vec4 result;
                void main() { result = texture(lightmap, coordinates); }
                """;
            var patched = RgbShaderSourcePatcher.patch(vertex, fragment, false);
            if (patched.lightmapSites() != 1)
                throw new AssertionError("Expected one patched lightmap sample");
            program = glCreateProgram();
            glAttachShader(program, compile(GL_VERTEX_SHADER, patched.vertex()));
            glAttachShader(program, compile(GL_FRAGMENT_SHADER, patched.fragment()));
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == 0)
                throw new AssertionError(glGetProgramInfoLog(program));
            glUseProgram(program);
            float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
            glUniformMatrix4fv(location("iris_ModelViewMatrix"), false, identity);
            glUniformMatrix4fv(location("gbufferModelViewInverse"), false, identity);
            glActiveTexture(GL_TEXTURE3);
            glBindTexture(GL_TEXTURE_2D, glGenTextures());
            nearest();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 1, 1, 0, GL_RGBA, GL_FLOAT,
                new float[]{.8f, .7f, .6f, .25f});
            glUniform1i(location("lightmap"), 3);
            indexTexture = glGenTextures();
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, indexTexture);
            nearest();
            glUniform1i(location("pulsarLightIndex"), 0);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, glGenTextures());
            nearest();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R32UI, 1, 1, 0, GL_RED_INTEGER, GL_UNSIGNED_INT, new int[]{0});
            glUniform1i(location("pulsarLightData"), 1);
            int fbo = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glActiveTexture(GL_TEXTURE2);
            int target = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, target);
            nearest();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 1, 1, 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new AssertionError("Incomplete framebuffer");
            glViewport(0, 0, 1, 1);
            glBindVertexArray(glGenVertexArrays());
            glUniform1i(location("pulsarLightSide"), 1);
            glUniform1i(location("pulsarLightSections"), 1);
            glUniform1i(location("pulsarHasSky"), 1);
            glUniform1i(location("pulsarLightEnabled"), 1);
            glUniform1f(location("pulsarSkyScale"), 1);
            glUniform4f(location("iris_Vertex"), 8, 8, 8, 1);
            glUniform2f(location("coordinates"), .5f, .5f);
            field(0xF00, 0x00F, 15, 15);
            expect("mixed RGB_MAX", .8f, 0, .8f, .25f);
            glUniform1i(location("pulsarLightEnabled"), 0);
            expect("disabled", .8f, .7f, .6f, .25f);
            glUniform1i(location("pulsarLightEnabled"), 1);
            glUniform2f(location("coordinates"), 1, 1);
            expect("fullbright", .8f, .7f, .6f, .25f);
            glUniform2f(location("coordinates"), .5f, .5f);
            glUniform4f(location("iris_Vertex"), -8, 8, 8, 1);
            expect("unloaded neighbour", .8f, .7f, .6f, .25f);
            glUniform4f(location("iris_Vertex"), 8, 8, 8, 1);
            field(0, 0, 15, 0);
            expect("absorbed VANILLA", .8f * .6f / 15.6f, .7f * .6f / 15.6f, .6f * .6f / 15.6f, .25f);
            field(0xFFF, 0xFFF, 15, 15);
            expect("white", .8f, .7f, .6f, .25f);
            field(0x700, 0, 7, 0);
            expect("dim red glass", .8f, 0, 0, .25f);
            field(0, 0x600, 0, 6);
            glUniform1f(location("pulsarSkyScale"), 4 / 15f);
            expect("filtered night sky", .8f, .7f, .6f, .25f);
            // Put two distinct colours in adjacent cells on the second atlas row.
            glActiveTexture(GL_TEXTURE0);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 1, 1, GL_RGBA_INTEGER, GL_INT, new int[]{1, 0, 0, 0});
            glActiveTexture(GL_TEXTURE1);
            int[] atlas = new int[2 * 4096];
            int cell = 4096 + 3 + 16 * 5 + 256 * 7;
            atlas[cell] = RgbShaderLightData.pack(0xF00, 0, 15, 0);
            atlas[cell + 1] = RgbShaderLightData.pack(0x00F, 0, 15, 0);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R32UI, 4096, 2, 0, GL_RED_INTEGER, GL_UNSIGNED_INT, atlas);
            glUniform4f(location("iris_Vertex"), 3.5f, 7.5f, 5.5f, 1);
            expect("atlas red cell", .8f, 0, 0, .25f);
            glUniform4f(location("iris_Vertex"), 4.5f, 7.5f, 5.5f, 1);
            expect("atlas blue cell", 0, 0, .8f, .25f);
            if (glGetError() != GL_NO_ERROR)
                throw new AssertionError("OpenGL error");
            System.out.println("RGB_GPU_PASS cases=" + checkedPixels);
        } finally {
            if (window != 0)
                glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
    private static int compile(int type, String text) {
        int shader = glCreateShader(type);
        glShaderSource(shader, text);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0)
            throw new AssertionError(glGetShaderInfoLog(shader));
        return shader;
    }
    private static int location(String name) {
        return glGetUniformLocation(program, name);
    }
    private static void nearest() {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    }
    private static void field(int block, int sky, int canonical, int skyCanonical) {
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, indexTexture);
        int[] entries = new int[256 * 4];
        entries[0] = -2;
        entries[1] = RgbShaderLightData.pack(block, sky, canonical, skyCanonical);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32I, 256, 1, 0, GL_RGBA_INTEGER, GL_INT, entries);
    }
    private static void expect(String name, float... expected) {
        glDrawArrays(GL_TRIANGLES, 0, 3);
        var values = BufferUtils.createFloatBuffer(4);
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_FLOAT, values);
        for (int i = 0; i < 4; i++)
            if (!Float.isFinite(values.get(i)) || Math.abs(values.get(i) - expected[i]) > .0002f)
                throw new AssertionError(
                    name + " component=" + i + " expected=" + expected[i] + " actual=" + values.get(i));
        checkedPixels++;
    }

}
