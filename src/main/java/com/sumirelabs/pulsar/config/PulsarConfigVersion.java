/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

/** Updates the schema marker before Forge fills in missing settings from current defaults. */
public final class PulsarConfigVersion {

    /** The version where dynamic lights left the experimental stage and became on by default. */
    static final int DYNAMIC_LIGHTS_ON = 4;

    private PulsarConfigVersion() {}

    public static boolean prepare(final File file, final int expectedVersion) throws IOException {
        if (!Files.exists(file.toPath()))
            return false;
        if (!Files.isRegularFile(file.toPath())) {
            throw new IOException("Pulsar config is not a regular file: " + file);
        }
        final var path = file.toPath().toAbsolutePath();
        final byte[] original = Files.readAllBytes(path);
        final var staged = Files.createTempFile(path.getParent(), "pulsar-migration-", ".cfg");
        try {
            Files.write(staged, original);
            Configuration config = new Configuration(staged.toFile());
            // Forge replaces malformed input while loading. Discard any partial
            // values too, then let ConfigManager populate the current defaults.
            if (!Arrays.equals(original, Files.readAllBytes(staged))) {
                Files.write(staged, new byte[0]);
                config = new Configuration(staged.toFile());
                org.apache.logging.log4j.LogManager.getLogger("Pulsar Config").warn(
                    "Malformed Pulsar config {}; regenerating with current defaults", file);
            }
            final boolean currentVersion = matches(config, expectedVersion);
            final boolean enabledDynamicLights = !currentVersion && expectedVersion >= DYNAMIC_LIGHTS_ON
                && version(config) < DYNAMIC_LIGHTS_ON && enableDynamicLights(config);
            final boolean droppedKeys = dropReplacedKeys(config);
            final boolean droppedBlendMode = dropLegacyBlendMode(config);
            final boolean migrated = migrateDynamicLights(config) || enabledDynamicLights || droppedKeys
                || droppedBlendMode;
            if (currentVersion && !migrated)
                return false;
            if (!currentVersion)
                config.getCategory(Configuration.CATEGORY_GENERAL).put("configVersion",
                    new Property("configVersion", Integer.toString(expectedVersion), Property.Type.INTEGER));
            config.save();
            if (!matches(new Configuration(staged.toFile()), expectedVersion))
                throw new IOException("Cannot write Pulsar config version: " + file);
            Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (RuntimeException failure) {
            throw new IOException("Cannot migrate Pulsar config: " + file, failure);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static boolean migrateDynamicLights(final Configuration config) {
        final String key = Configuration.CATEGORY_GENERAL + ".dynamiclights";
        if (!config.hasKey(key, "mode") || config.hasKey(key, "enabled"))
            return false;
        final var category = config.getCategory(key);
        final Property mode = category.get("mode");
        if (mode.isList() || mode.getType() != Property.Type.STRING)
            return false;
        final boolean off = "OFF".equals(mode.getString());
        if (!off && !"GAMEPLAY".equals(mode.getString()) && !"VISUAL".equals(mode.getString()))
            return false;
        category.put("enabled", new Property("enabled", Boolean.toString(!off), Property.Type.BOOLEAN));
        if (off)
            mode.set("GAMEPLAY");
        return true;
    }

    /**
     * Dynamic lights were experimental and off by default before {@link #DYNAMIC_LIGHTS_ON}; turn an older
     * {@code enabled=false} on once. A legacy file without the key gets it from {@link #migrateDynamicLights}.
     */
    private static boolean enableDynamicLights(final Configuration config) {
        final String key = Configuration.CATEGORY_GENERAL + ".dynamiclights";
        if (!config.hasKey(key, "enabled"))
            return false;
        final Property enabled = config.getCategory(key).get("enabled");
        if (enabled.isList() || enabled.getType() != Property.Type.BOOLEAN || enabled.getBoolean())
            return false;
        enabled.set(true);
        return true;
    }

    /**
     * The TNT and creeper flash intervals became {@code tntLightingQuality} and {@code creeperLightingQuality}. An
     * interval has no quality equivalent, so the old keys are dropped and the new ones start at their defaults.
     */
    private static boolean dropReplacedKeys(final Configuration config) {
        final String key = Configuration.CATEGORY_GENERAL + ".dynamiclights";
        if (!config.hasCategory(key))
            return false;
        final var category = config.getCategory(key);
        boolean dropped = false;
        for (String old : new String[]{"tntFlashIntervalTicks", "creeperFlashIntervalTicks"})
            dropped |= category.remove(old) != null;
        return dropped;
    }

    /**
     * The LEGACY blend mode was removed. Forge does not start with an unknown enum value in a config, so a saved one
     * is dropped and the setting starts at its default.
     */
    private static boolean dropLegacyBlendMode(final Configuration config) {
        if (!config.hasKey(Configuration.CATEGORY_GENERAL, "rgbBlendMode"))
            return false;
        final var general = config.getCategory(Configuration.CATEGORY_GENERAL);
        return "LEGACY".equals(general.get("rgbBlendMode").getString()) && general.remove("rgbBlendMode") != null;
    }

    private static int version(Configuration config) {
        if (!config.hasKey(Configuration.CATEGORY_GENERAL, "configVersion"))
            return 0;
        final Property version = config.getCategory(Configuration.CATEGORY_GENERAL).get("configVersion");
        return !version.isList() && version.getType() == Property.Type.INTEGER && version.isIntValue()
            ? version.getInt()
            : 0;
    }

    private static boolean matches(Configuration config, int expectedVersion) {
        if (config.hasKey(Configuration.CATEGORY_GENERAL, "configVersion")) {
            final Property version = config.getCategory(Configuration.CATEGORY_GENERAL).get("configVersion");
            if (!version.isList() && version.getType() == Property.Type.INTEGER
                && version.isIntValue() && version.getInt() == expectedVersion) {
                return true;
            }
        }
        return false;
    }

}
