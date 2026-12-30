/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.io.File;
import java.util.HashMap;
import java.util.List;

import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;

import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.relauncher.Side;

/** Minimal Cleanroom launch for testing transformed lighting without starting the game. */
public final class CornerLightTweaker implements ITweaker {

    public CornerLightTweaker() {
        try {
            // Cleanroom wants the side before its launch handler exists; Forge has no such class.
            Class.forName("com.cleanroommc.common.CleanroomEnvironment").getMethod("setSide", Side.class)
                .invoke(null, Side.CLIENT);
        } catch (ClassNotFoundException forge) {
            // Forge reads the side from its launch handler. Its Mixin comes from MixinBooter, whose service
            // the launch class loader would otherwise define a second time, apart from the bootstrap's copy.
            for (String part : new String[]{"launch", "lib", "logging", "mixin", "obfuscation", "service",
                "transformers", "util"})
                Launch.classLoader.addClassLoaderExclusion("org.spongepowered.asm." + part + ".");
            Launch.classLoader.addClassLoaderExclusion("zone.rong.mixinbooter.");
            Launch.classLoader.addClassLoaderExclusion("com.llamalad7.");
            // As Forge's own tweaker does, so the injected home set below is the one the game classes read.
            Launch.classLoader.addClassLoaderExclusion("net.minecraftforge.fml.relauncher.");
            Launch.classLoader.addClassLoaderExclusion("net.minecraftforge.classloading.");
            Launch.classLoader.addClassLoaderExclusion("org.objectweb.asm.");
            forgetOwnPackageExclusion();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
        Launch.blackboard.put("forgeLaunchArgs", new HashMap<String, String>());
        // Forge resolves config paths against the injected home as soon as a Mixin plugin reads a config.
        acceptOptions(null, Launch.minecraftHome, null, null);
    }

    /**
     * LaunchWrapper keeps a tweaker's whole package out of the launch class loader. The probes share this
     * package, and one loaded outside would reach game classes no transformer has seen.
     */
    private static void forgetOwnPackageExclusion() {
        try {
            var exclusions = LaunchClassLoader.class.getDeclaredField("classLoaderExceptions");
            exclusions.setAccessible(true);
            ((java.util.Set<?>) exclusions.get(Launch.classLoader))
                .remove(CornerLightTweaker.class.getPackage().getName());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public void acceptOptions(List<String> args, File game, File assets, String version) {
        // The minimal launcher omits Forge's normal injection-data setup.
        // Config validation now also runs before Mixin selection.
        try {
            var home = net.minecraftforge.fml.relauncher.FMLInjectionData.class.getDeclaredField("minecraftHome");
            home.setAccessible(true);
            home.set(null, game == null ? Launch.minecraftHome : game);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public void injectIntoClassLoader(LaunchClassLoader loader) {
        if (Boolean.getBoolean("issue24.packet") && !Boolean.getBoolean("issue24.sponge")
            && !Boolean.getBoolean("pulsar.overwrittenChunkUpdate")) {
            loader.registerTransformer("net.minecraftforge.fml.common.asm.transformers.EventSubscriptionTransformer");
        }
        if (Boolean.getBoolean("pulsar.fbpProbe")) {
            loader.registerTransformer("com.sumirelabs.pulsar.rgb.FbpBufferAccess");
        }
        if (Boolean.getBoolean("issue26.replacedRenderer")) {
            loader.registerTransformer("com.sumirelabs.pulsar.light.nativeprobe.OptifineRendererShape");
        }
        if (Boolean.getBoolean("issue20.celeritas")) {
            loader.registerTransformer("com.sumirelabs.pulsar.light.nativeprobe.CeleritasQuadMappings");
        }
        MixinBootstrap.init();
        MixinExtrasBootstrap.init();
        MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.CLIENT);
        if (Boolean.getBoolean("pulsar.dynamicProbe")) {
            Mixins.addConfiguration("pulsar-dynamic-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.fbpProbe")) {
            Mixins.addConfiguration("pulsar-fbp-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("issue20.worldSlice")) {
            Mixins.addConfiguration("pulsar-stair-wall-core.mixins.json");
            Mixins.addConfiguration("pulsar-celeritas-worldslice-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.cclRenderProbe")) {
            Mixins.addConfiguration("pulsar-ccl-render-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.multipartProbe")) {
            Mixins.addConfiguration("pulsar-multipart-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.paletteProbe") || Boolean.getBoolean("pulsar.coloredSkyProbe")) {
            Mixins.addConfiguration("pulsar-palette-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.fluidProbe")) {
            Mixins.addConfiguration("pulsar-fluid-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("issue26.probe")) {
            Mixins.addConfiguration("pulsar-optifine-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.skyBatch"))
            Mixins.addConfiguration("pulsar-region-test.mixins.json");
        if (Boolean.getBoolean("pulsar.region")) {
            Mixins.addConfiguration("pulsar-region-test.mixins.json");
            if (Boolean.getBoolean("pulsar.region.audit"))
                Mixins.addConfiguration("pulsar-region-audit.mixins.json");
            return;
        }
        if (Boolean.getBoolean("pulsar.spongeSpawner")) {
            boolean first = Boolean.getBoolean("pulsar.spongeSpawner.first");
            if (first)
                Mixins.addConfiguration("pulsar-sponge-spawner-test.mixins.json");
            Mixins.addConfiguration("pulsar-spawner-test.mixins.json");
            if (!first)
                Mixins.addConfiguration("pulsar-sponge-spawner-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("issue24.packet")) {
            boolean sponge = Boolean.getBoolean("issue24.sponge");
            boolean first = Boolean.getBoolean("issue24.spongeFirst");
            if (sponge && first)
                Mixins.addConfiguration("pulsar-sponge-packet-test.mixins.json");
            if (Boolean.getBoolean("pulsar.overwrittenChunkUpdate"))
                Mixins.addConfiguration("pulsar-overwritten-chunk-update-test.mixins.json");
            Mixins.addConfiguration("pulsar-packet-test.mixins.json");
            if (Boolean.getBoolean("pulsar.sectionsInData"))
                Mixins.addConfiguration("pulsar-sections-in-data-test.mixins.json");
            if (sponge && !first)
                Mixins.addConfiguration("pulsar-sponge-packet-test.mixins.json");
            return;
        }
        if (Boolean.getBoolean("issue20.wall"))
            Mixins.addConfiguration("pulsar-stair-wall-core.mixins.json");
        if (Boolean.getBoolean("issue20.wallLegacy"))
            Mixins.addConfiguration("pulsar-stair-wall-legacy.mixins.json");
        if (Boolean.getBoolean("issue20.celeritas")) {
            Mixins.addConfiguration("pulsar-surface-celeritas-quads.mixins.json");
        }
        if (Boolean.getBoolean("issue20.previous")) {
            Mixins.addConfiguration("pulsar-previous-corners-test.mixins.json");
            Mixins.addConfiguration("pulsar-previous-forge-test.mixins.json");
        } else if (!Boolean.getBoolean("issue20.baseline")) {
            Mixins.addConfiguration("pulsar-smoothlight-test.mixins.json");
        }
    }

    public String getLaunchTarget() {
        if (Boolean.getBoolean("pulsar.dynamicProbe"))
            return "com.sumirelabs.pulsar.dynamic.DynamicLightProbe";
        if (Boolean.getBoolean("pulsar.fbpProbe"))
            return "com.sumirelabs.pulsar.rgb.FbpRgbProbe";
        if (Boolean.getBoolean("issue20.worldSlice"))
            return "com.sumirelabs.pulsar.light.nativeprobe.CeleritasWorldSliceProbe";
        if (Boolean.getBoolean("pulsar.cclRenderProbe"))
            return "com.sumirelabs.pulsar.rgb.CclRenderTintProbe";
        if (Boolean.getBoolean("pulsar.multipartProbe"))
            return "com.sumirelabs.pulsar.light.MultipartLightProbe";
        if (Boolean.getBoolean("pulsar.paletteProbe"))
            return "com.sumirelabs.pulsar.rgb.RgbPaletteCacheProbe";
        if (Boolean.getBoolean("pulsar.coloredSkyProbe"))
            return "com.sumirelabs.pulsar.light.nativeprobe.ColoredSkyProbe";
        if (Boolean.getBoolean("pulsar.fluidProbe"))
            return "com.sumirelabs.pulsar.light.ExtendedFluidLightProbe";
        if (Boolean.getBoolean("issue26.probe"))
            return "com.sumirelabs.pulsar.light.nativeprobe.OptifineRendererProbe";
        if (Boolean.getBoolean("pulsar.skyBatch"))
            return "com.sumirelabs.pulsar.light.SkyBatchProbe";
        if (Boolean.getBoolean("pulsar.region"))
            return "com.sumirelabs.pulsar.light.RegionExclusionProbe";
        if (Boolean.getBoolean("pulsar.spongeSpawner"))
            return "com.sumirelabs.pulsar.light.SpongeSpawnerProbe";
        if (Boolean.getBoolean("issue24.packet"))
            return "com.sumirelabs.pulsar.light.nativeprobe.PacketLightProbe";
        return "com.sumirelabs.pulsar.light.nativeprobe.CornerLightProbe";
    }

    public String[] getLaunchArguments() {
        return new String[0];
    }

}
