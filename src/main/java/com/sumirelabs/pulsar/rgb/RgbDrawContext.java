/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import org.lwjgl.opengl.GL11;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;

/** Client-only scoped bridge; material colors are never rewritten. */
public final class RgbDrawContext {

    private static final class Context {

        final RgbDrawState state = new RgbDrawState();
        final RgbTintField field = new RgbTintField();
        RgbTextureTint texture;
        RgbTextureTint texture() {
            if (texture == null)
                texture = new RgbTextureTint();
            return texture;
        }

    }
    private static final ThreadLocal<Context> CONTEXT = ThreadLocal.withInitial(Context::new);
    // The particle batch the client thread is drawing, with the thread state read once for all its particles.
    private static Context particles;
    private static DynamicObjectLight.Sample particleLight;
    private static final Object UNLIT = new Object();
    private static int textureUnits = -1;
    public static boolean supported() {
        if (RgbShaderRuntime.present())
            return true;
        if (textureUnits < 0) {
            textureUnits = GL11.glGetInteger(org.lwjgl.opengl.GL13.GL_MAX_TEXTURE_UNITS);
            if (textureUnits < 4)
                com.sumirelabs.pulsar.Pulsar.LOGGER.warn(
                    "RGB object rendering needs four fixed-function texture units; using scalar client lighting on this GPU.");
        }
        return textureUnits >= 4;
    }
    private RgbDrawContext() {}
    public static RgbDrawState state() {
        return CONTEXT.get().state;
    }
    public static boolean available() {
        return (RgbClient.active() || RgbClient.skyActive()) && Minecraft.getMinecraft().world != null;
    }
    public static void openSession() {
        CONTEXT.get().texture().open();
    }
    public static void closeSession() {
        CONTEXT.get().texture().close();
    }
    public static int enter(Object owner, double x, double y, double z) {
        return enter(owner, x, y, z, true);
    }
    public static int enterVertices(Object owner, double x, double y, double z) {
        return enter(owner, x, y, z, false);
    }
    private static int enter(Object owner, double x, double y, double z, boolean uniform) {
        if (RgbShaderRuntime.active())
            return 0;
        if (!available())
            return 0;
        return enterTint(owner, RgbClient.tintAbgr(0xFFFFFFFF, x, y, z), uniform, null);
    }
    /**
     * Scope for a block-sized object at x, y, z that its renderer draws from (originX, originY, originZ) in
     * the current modelview. In colored light it samples a planar tint field through the block's corners,
     * so neighboring blocks meet without the step that one constant per block leaves at every edge.
     */
    public static int enterBlock(Object owner, int x, int y, int z, double originX, double originY,
        double originZ) {
        if (RgbShaderRuntime.active())
            return 0;
        if (!available())
            return 0;
        int tint = RgbClient.tintAbgr(0xFFFFFFFF, x + .5, y + .5, z + .5);
        Context context = CONTEXT.get();
        // Neutral light keeps the single sample. Only an outermost scope owns the planes, because a nested
        // scope could not restore the modelview the outer planes were written in.
        boolean field = (tint & 0xFFFFFF) != 0xFFFFFF && !context.state.active() && !RgbLegacyTexture.emulated()
            && context.field.sample(x, y, z, tint, originX, originY, originZ);
        return enterTint(owner, tint, true, field ? context.field.planes : null);
    }
    /**
     * Starts a particle batch. The manager draws thousands of particles a frame, each in its own scope, and every
     * scope looked the thread's context, mesh view and object light up again. A batch reads them once.
     *
     * @return whether this call started the batch, for {@link #endParticles}
     */
    public static boolean beginParticles() {
        if (particles != null || com.sumirelabs.pulsar.dynamic.DynamicLightClient.meshView() != null)
            return false;
        particles = CONTEXT.get();
        particleLight = DynamicObjectLight.currentOutsideMesh();
        return true;
    }
    public static void endParticles(boolean began) {
        if (began) {
            particles = null;
            particleLight = null;
        }
    }
    /** {@link #enter} or {@link #enterVertices} for a particle, through the batch when one is in progress. */
    public static int enterParticle(Object owner, double x, double y, double z, boolean uniform) {
        Context context = particles;
        if (context == null)
            return enter(owner, x, y, z, uniform);
        // The manager checked availability for the batch; the world stays for its whole draw.
        if (RgbShaderRuntime.active())
            return 0;
        return enterTint(context, owner, RgbClient.tintAbgr(0xFFFFFFFF, x, y, z, null, null, particleLight),
            uniform, null);
    }
    /** {@link #state()} for the particle being drawn. */
    public static RgbDrawState particleState() {
        Context context = particles;
        return context != null ? context.state : state();
    }
    /** {@link #close} for a scope from {@link #enterParticle}. */
    public static void closeParticle(int token) {
        Context context = particles;
        if (context == null)
            close(token);
        else if (token != 0)
            close(context, token);
    }
    public static int enterUnlit() {
        return state().active() ? enterTint(UNLIT, 0xFFFFFFFF, true, null) : 0;
    }
    private static int enterTint(Object owner, int tint, boolean uniform, float[] field) {
        return enterTint(CONTEXT.get(), owner, tint, uniform, field);
    }
    private static int enterTint(Context context, Object owner, int tint, boolean uniform, float[] field) {
        var texture = context.texture();
        boolean owns = !texture.inSession();
        if (owns)
            texture.open();
        int token = context.state.push(owner, tint, uniform, owns);
        if (token == 0) {
            if (owns)
                texture.close();
            return 0;
        }
        try {
            if (field != null && texture.field(field))
                context.state.markField();
            texture.update(context.state);
        } catch (Throwable failure) {
            close(token);
            throw failure;
        }
        return token;
    }
    public static void close(int token) {
        if (token == 0)
            return;
        close(CONTEXT.get(), token);
    }
    private static void close(Context context, int token) {
        var state = context.state;
        boolean oldLightmap = state.lightmap;
        float oldU = state.lightU, oldV = state.lightV;
        state.pop(token);
        boolean owns = state.poppedSession;
        if (oldLightmap != state.lightmap) {
            if (state.lightmap)
                Minecraft.getMinecraft().entityRenderer.enableLightmap();
            else
                Minecraft.getMinecraft().entityRenderer.disableLightmap();
        }
        if (oldU != state.lightU || oldV != state.lightV)
            try (var ignored = DynamicObjectLight.suspend()) {
                OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, state.lightU, state.lightV);
            }
        context.texture().update(state);
        if (owns)
            context.texture().close();
    }
    public static void lightmap(boolean enabled) {
        Context context = CONTEXT.get();
        var state = context.state;
        if (state.lightmap == enabled)
            return;
        state.lightmap = enabled;
        if (context.texture != null && context.texture.inSession())
            context.texture.update(state);
    }
    public static void coordinates(int unit, float u, float v) {
        if (unit != OpenGlHelper.lightmapTexUnit)
            return;
        Context context = CONTEXT.get();
        var state = context.state;
        if (state.active() && RgbLegacyTexture.recording())
            return;
        boolean old = state.fullBright;
        state.lightCoordinates(u, v);
        if (old != state.fullBright && context.texture != null && context.texture.inSession())
            context.texture.update(state);
    }
    public static int suppressVertices() {
        return state().suppressVertices();
    }
    public static void restoreVertices(int token) {
        state().restoreVertices(token);
    }
    public static int suppressDraw() {
        Context c = CONTEXT.get();
        int token = c.state.suppressDraw();
        if (c.texture != null && c.texture.inSession())
            c.texture.update(c.state);
        return token;
    }
    public static void restoreDraw(int token) {
        Context c = CONTEXT.get();
        c.state.restoreDraw(token);
        if (c.texture != null && c.texture.inSession())
            c.texture.update(c.state);
    }

}
