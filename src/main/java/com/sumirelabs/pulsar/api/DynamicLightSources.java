/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.api;

import java.util.function.ToIntFunction;

import com.sumirelabs.pulsar.dynamic.DynamicLightEmitters;

import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;

/**
 * Register entities and block entities that carry dynamic light.
 *
 * <p>A handler returns {@link #light(int, int)} or {@link #light(int)}, or 0 for no light. It is called on the server
 * thread once per tick for each loaded instance of the registered class and its subclasses, so keep it cheap. When
 * several handlers or a built-in source apply, the brightest value per channel wins; the user's
 * {@code entityLightLevels} and {@code blockEntityLightLevels} settings replace all of them. A handler that throws
 * counts as no light.
 *
 * <p>Entity light starts at the entity's vertical center. Block entity light starts at the block, or at the block
 * above when the block is opaque. Block entity handlers run only while the server enables
 * {@code dynamicLights.blockEntityLightSources}. Register during mod initialization.
 */
public final class DynamicLightSources {

    private DynamicLightSources() {}

    public static <T extends Entity> void registerEntity(Class<T> type, ToIntFunction<? super T> light) {
        DynamicLightEmitters.registerEntity(type, light);
    }
    public static <T extends TileEntity> void registerBlockEntity(Class<T> type, ToIntFunction<? super T> light) {
        DynamicLightEmitters.registerBlockEntity(type, light);
    }

    /**
     * A light of {@code level} (0..15) with a full-brightness {@link PackedLightColor} hue. RGB mode dims the hue to
     * the level; SCALAR mode ignores the hue.
     */
    public static int light(int level, int hue) {
        return DynamicLightEmitters.light(level, hue);
    }
    /** An uncolored light of {@code level} (0..15). */
    public static int light(int level) {
        return light(level, PackedLightColor.WHITE);
    }

}
