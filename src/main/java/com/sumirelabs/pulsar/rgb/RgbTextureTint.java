/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.nio.FloatBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;

import com.sumirelabs.pulsar.mixin.MixinRgbActiveTexture;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;

/**
 * Scoped fixed-function multiplier. A 1D dummy leaves shader 2D bindings untouched. Once a session loads a
 * tint field, a 3D identity cube read through eye-linear texgen replaces the dummy until the session ends.
 */
final class RgbTextureTint {

    private static final int[] ENV = {GL11.GL_TEXTURE_ENV_MODE, GL13.GL_COMBINE_RGB, GL13.GL_SOURCE0_RGB,
        GL13.GL_SOURCE1_RGB, GL13.GL_OPERAND0_RGB, GL13.GL_OPERAND1_RGB, GL13.GL_COMBINE_ALPHA,
        GL13.GL_SOURCE0_ALPHA, GL13.GL_OPERAND0_ALPHA, GL13.GL_RGB_SCALE, GL11.GL_ALPHA_SCALE};
    private static final int[] TARGETS = {GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_3D,
        GL13.GL_TEXTURE_CUBE_MAP};
    private static final int[] COORDINATES = {GL11.GL_S, GL11.GL_T, GL11.GL_R, GL11.GL_Q};
    private static final int[] GENERATORS = {GL11.GL_TEXTURE_GEN_S, GL11.GL_TEXTURE_GEN_T, GL11.GL_TEXTURE_GEN_R,
        GL11.GL_TEXTURE_GEN_Q};
    private final int[] saved = new int[ENV.length];
    private final boolean[] enabled = new boolean[TARGETS.length], generated = new boolean[GENERATORS.length];
    private final FloatBuffer oldColor = BufferUtils.createFloatBuffer(4), color = BufferUtils.createFloatBuffer(4),
        plane = BufferUtils.createFloatBuffer(4);
    private int sessions, unitIndex = -1, texture, oldBinding, currentTint, cube, oldCube;
    private boolean configured, oldTextureCache, fieldConfigured, sampling;

    boolean inSession() {
        return sessions != 0;
    }
    int unit() {
        return unitIndex < 0 ? -1 : OpenGlHelper.defaultTexUnit + unitIndex;
    }
    void open() {
        ++sessions;
    }
    private static long active() {
        return (long) GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE) << 32
            | (MixinRgbActiveTexture.pulsar$activeTextureIndex() & 0xFFFFFFFFL);
    }
    private void select(long previous) {
        if ((int) previous == unitIndex)
            OpenGlHelper.setActiveTexture(unit());
        else
            GlStateManager.setActiveTexture(unit());
    }
    private static void restoreActive(long previous) {
        int cachedUnit = OpenGlHelper.defaultTexUnit + (int) previous;
        GlStateManager.setActiveTexture(cachedUnit);
        int actualUnit = (int) (previous >>> 32);
        if (actualUnit != cachedUnit)
            OpenGlHelper.setActiveTexture(actualUnit);
    }
    private void configure() {
        if (unitIndex < 0) {
            unitIndex = RgbLegacyTexture.units() - 1;
            if (unitIndex < 3)
                throw new IllegalStateException("RGB object lighting requires four fixed-function texture units");
        }
        for (int i = 0; i < ENV.length; i++)
            saved[i] = RgbLegacyTexture.get(ENV[i]);
        oldColor.clear();
        RgbLegacyTexture.getColor(oldColor);
        for (int i = 0; i < TARGETS.length; i++)
            enabled[i] = RgbLegacyTexture.emulated()
                ? i == 1 && RgbLegacyTexture.enabled2d()
                : GL11.glIsEnabled(TARGETS[i]);
        int target = RgbLegacyTexture.emulated() ? GL11.GL_TEXTURE_2D : GL11.GL_TEXTURE_1D;
        oldBinding = GL11
            .glGetInteger(RgbLegacyTexture.emulated() ? GL11.GL_TEXTURE_BINDING_2D : GL11.GL_TEXTURE_BINDING_1D);
        oldTextureCache = RgbTextureCache.get(unitIndex);
        if (texture == 0) {
            texture = GL11.glGenTextures();
            GL11.glBindTexture(target, texture);
            GL11.glTexParameteri(target, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(target, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            var pixel = BufferUtils.createByteBuffer(4);
            pixel.putInt(-1).flip();
            if (RgbLegacyTexture.emulated())
                GL11.glTexImage2D(target, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
            else
                GL11.glTexImage1D(target, 0, GL11.GL_RGBA8, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        } else
            GL11.glBindTexture(target, texture);
        if (RgbLegacyTexture.emulated())
            RgbLegacyTexture.enable2d(true);
        else {
            for (int i = 1; i < TARGETS.length; i++)
                GL11.glDisable(TARGETS[i]);
            GL11.glEnable(GL11.GL_TEXTURE_1D);
        }
        RgbLegacyTexture.set(GL11.GL_TEXTURE_ENV_MODE, GL13.GL_COMBINE);
        RgbLegacyTexture.set(GL13.GL_COMBINE_RGB, GL11.GL_MODULATE);
        RgbLegacyTexture.set(GL13.GL_SOURCE0_RGB, GL13.GL_PREVIOUS);
        RgbLegacyTexture.set(GL13.GL_SOURCE1_RGB, GL13.GL_CONSTANT);
        RgbLegacyTexture.set(GL13.GL_OPERAND0_RGB, GL11.GL_SRC_COLOR);
        RgbLegacyTexture.set(GL13.GL_OPERAND1_RGB, GL11.GL_SRC_COLOR);
        RgbLegacyTexture.set(GL13.GL_COMBINE_ALPHA, GL11.GL_REPLACE);
        RgbLegacyTexture.set(GL13.GL_SOURCE0_ALPHA, GL13.GL_PREVIOUS);
        RgbLegacyTexture.set(GL13.GL_OPERAND0_ALPHA, GL11.GL_SRC_ALPHA);
        RgbLegacyTexture.set(GL13.GL_RGB_SCALE, 1);
        RgbLegacyTexture.set(GL11.GL_ALPHA_SCALE, 1);
        configured = true;
        currentTint = 0;
        sampling = false;
    }
    private void reserve() {
        if (unitIndex < 0)
            unitIndex = RgbLegacyTexture.units() - 1;
        if (unitIndex < 3)
            throw new IllegalStateException("RGB object lighting requires four fixed-function texture units");
    }
    /**
     * Raw GL only: GlStateManager caches texgen for whichever unit is active, as if there were just one.
     * Texgen modes and planes of this reserved unit stay as written; enables and bindings are restored.
     */
    private void configureField() {
        oldCube = GL11.glGetInteger(GL12.GL_TEXTURE_BINDING_3D);
        for (int i = 0; i < GENERATORS.length; i++)
            generated[i] = GL11.glIsEnabled(GENERATORS[i]);
        if (cube == 0) {
            cube = GL11.glGenTextures();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, cube);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
            var texels = BufferUtils.createByteBuffer(32);
            RgbTintField.cube(texels);
            texels.flip();
            GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL11.GL_RGBA8, 2, 2, 2, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE,
                texels);
        } else
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, cube);
        GL11.glDisable(GL11.GL_TEXTURE_1D);
        GL11.glEnable(GL12.GL_TEXTURE_3D);
        for (int i = 0; i < 3; i++) {
            GL11.glTexGeni(COORDINATES[i], GL11.GL_TEXTURE_GEN_MODE, GL11.GL_EYE_LINEAR);
            GL11.glEnable(GENERATORS[i]);
        }
        GL11.glDisable(GL11.GL_TEXTURE_GEN_Q);
        fieldConfigured = true;
    }
    /**
     * Loads the planes of a tint field while the modelview is still the one they were written for: eye
     * planes are fixed at that moment, so later model transforms move geometry through the field.
     *
     * @return false when this context cannot sample a field; the scope then keeps its constant tint
     */
    boolean field(float[] planes) {
        if (RgbLegacyTexture.emulated() || RgbLegacyTexture.recording())
            return false;
        if (sessions == 0)
            throw new IllegalStateException("RGB multiplier outside a draw session");
        long previous = active();
        try {
            reserve();
            select(previous);
            if (!configured)
                configure();
            if (!fieldConfigured)
                configureField();
            for (int i = 0; i < 3; i++) {
                plane.clear();
                plane.put(planes, i * 4, 4).flip();
                GL11.glTexGen(COORDINATES[i], GL11.GL_EYE_PLANE, plane);
            }
            if (!sampling) {
                RgbLegacyTexture.set(GL13.GL_SOURCE1_RGB, GL11.GL_TEXTURE);
                sampling = true;
            }
        } finally {
            restoreActive(previous);
        }
        return true;
    }
    void update(RgbDrawState state) {
        if (RgbShaderRuntime.active())
            return;
        boolean field = fieldConfigured && state.field();
        // While the field is sampled the constant color is unused, so it is left as it is.
        int tint = field ? currentTint : state.uniform() ? state.tint() : 0xFFFFFFFF;
        if (!configured && (tint & 0xFFFFFF) == 0xFFFFFF)
            return;
        if (configured && tint == currentTint && field == sampling)
            return;
        if (RgbLegacyTexture.recording())
            return;
        if (sessions == 0)
            throw new IllegalStateException("RGB multiplier outside a draw session");
        long previous = active();
        try {
            if (!configured)
                reserve();
            select(previous);
            if (!configured)
                configure();
            if (tint != currentTint) {
                color.clear();
                color.put((tint & 255) / 255f).put((tint >>> 8 & 255) / 255f).put((tint >>> 16 & 255) / 255f).put(1)
                    .flip();
                RgbLegacyTexture.setColor(color);
                currentTint = tint;
            }
            if (field != sampling) {
                RgbLegacyTexture.set(GL13.GL_SOURCE1_RGB, field ? GL11.GL_TEXTURE : GL13.GL_CONSTANT);
                sampling = field;
            }
        } finally {
            restoreActive(previous);
        }
    }
    void close() {
        if (sessions <= 0)
            throw new IllegalStateException("Unbalanced RGB draw session");
        if (--sessions != 0 || !configured)
            return;
        long previous = active();
        try {
            select(previous);
            for (int i = 0; i < ENV.length; i++)
                RgbLegacyTexture.set(ENV[i], saved[i]);
            oldColor.position(0);
            oldColor.limit(4);
            RgbLegacyTexture.setColor(oldColor);
            GL11.glBindTexture(RgbLegacyTexture.emulated() ? GL11.GL_TEXTURE_2D : GL11.GL_TEXTURE_1D, oldBinding);
            if (RgbLegacyTexture.emulated()) {
                RgbLegacyTexture.enable2d(enabled[1]);
                return;
            }
            if (fieldConfigured) {
                GL11.glBindTexture(GL12.GL_TEXTURE_3D, oldCube);
                for (int i = 0; i < GENERATORS.length; i++)
                    if (generated[i])
                        GL11.glEnable(GENERATORS[i]);
                    else
                        GL11.glDisable(GENERATORS[i]);
            }
            boolean finalCache = RgbTextureCache.get(unitIndex);
            for (int i = 0; i < TARGETS.length; i++) {
                boolean value = i == 1 && finalCache != oldTextureCache ? finalCache : enabled[i];
                if (value)
                    GL11.glEnable(TARGETS[i]);
                else
                    GL11.glDisable(TARGETS[i]);
            }
        } finally {
            configured = false;
            fieldConfigured = false;
            sampling = false;
            restoreActive(previous);
        }
    }

}
