/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.core;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import net.minecraft.launchwrapper.Launch;

/** Reads the restart-only switch before mixin application. SCALAR omits RGB storage and tint; shared dynamic-light vertex hooks still apply. */
public final class RgbMixinSelection implements IMixinConfigPlugin {

    private boolean rgb;
    private boolean optifine;
    private boolean celeritasTerrain;
    private boolean heightModLightReads;
    private static boolean enabled;
    public static boolean rgbEnabled() {
        return enabled;
    }
    public void onLoad(String mixinPackage) {
        // Resource lookup only: defining an OptiFine/renderer class here can
        // load Minecraft targets before Mixins have been applied.
        ClassLoader loader = Launch.classLoader != null ? Launch.classLoader : getClass().getClassLoader();
        optifine = loader.getResource("net/optifine/reflect/ReflectorForge.class") != null;
        celeritasTerrain = loader.getResource("org/taumc/celeritas/mixin/core/terrain/RenderGlobalMixin.class") != null;
        heightModLightReads = loader.getResource("sayys/cavesapi/api/CavesAPI.class") != null
            || loader.getResource("sayys/depthsupdate/api/DepthsUpdateAPI.class") != null;
        try {
            var home = Launch.minecraftHome == null ? new java.io.File(".") : Launch.minecraftHome;
            var path = home.toPath().resolve("config/pulsar.cfg");
            // Repair before selecting Mixins: a malformed file mentioning RGB
            // must not select RGB hooks while Forge subsequently defaults to SCALAR.
            // The version constant is inlined; do not initialize PulsarConfig here.
            com.sumirelabs.pulsar.config.PulsarConfigVersion.prepare(path.toFile(),
                com.sumirelabs.pulsar.config.PulsarConfig.CURRENT_CONFIG_VERSION);
            rgb = Files.isRegularFile(path) && selectsRgb(Files.readString(path));
            enabled = rgb;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read Pulsar RGB mode", e);
        }
    }
    public static boolean selectsRgb(String config) {
        // Migration preserves explicit mode choices, including versionless files.
        // Do not initialize PulsarConfig/Forge here: Minecraft targets are not ready yet.
        return Pattern.compile("(?m)^\\s*S:lightingMode=RGB\\s*$").matcher(config).find();
    }
    public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        if ((celeritasTerrain || optifine) && name.equals("MixinTerrainBuilderPool"))
            return false;
        // Celeritas owns setupTerrain and already schedules moving lights through its own dispatcher.
        if (celeritasTerrain && name.equals("MixinDynamicTerrainScheduling"))
            return false;
        // OptiFine G5 replaces the vanilla renderQuadsSmooth descriptor with
        // a RenderEnv overload. Leave its partial-face path to OptiFine; keep
        // strict injection requirements and all other corrections unchanged.
        if (optifine && name.equals("MixinPartialBlockModelLight"))
            return false;
        // Depths Update before 0.2.0, with or without its bundled Caves & Cliffs API,
        // reads light from vanilla storage ahead of MixinChunk.
        if (name.equals("MixinChunkHeightModLight"))
            return heightModLightReads;
        return !name.startsWith("MixinRgb") || name.equals("MixinRgbCeleritasRenderer")
            || name.equals("MixinRgbQuadLightmap") || name.equals("MixinRgbFbpUploader")
            || name.equals("MixinRgbFbpLegacyRenderer") || rgb;
    }
    public String getRefMapperConfig() {
        return null;
    }
    public void acceptTargets(Set<String> mine, Set<String> others) {}
    public List<String> getMixins() {
        return null;
    }
    public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}

}
