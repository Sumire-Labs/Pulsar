/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.core;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

import zone.rong.mixinbooter.IEarlyMixinLoader;

/**
 * FML coremod entry point. It registers no ASM transformer.
 *
 * <p>{@code pulsar.mixin.json} is found through the jar's {@code MixinConfigs} manifest attribute, or the
 * {@code --mixin} argument in development runs. This class adds the optional
 * {@code pulsar.compat.mixin.json}, whose hooks into other mods are logged and skipped when they no longer fit.
 */
public class PulsarLoadingPlugin implements IFMLLoadingPlugin, IEarlyMixinLoader {

    @Override
    public List<String> getMixinConfigs() {
        return Collections.singletonList("pulsar.compat.mixin.json");
    }

    @Override
    public @Nullable String[] getASMTransformerClass() {
        return new String[0];
    }

    @Override
    public @Nullable String getModContainerClass() {
        return null;
    }

    @Override
    public @Nullable String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> map) {
        // No-op.
    }

    @Override
    public @Nullable String getAccessTransformerClass() {
        return null;
    }

}
