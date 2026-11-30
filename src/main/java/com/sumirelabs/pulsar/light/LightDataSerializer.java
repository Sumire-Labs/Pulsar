/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.compat.ThaumcraftCrystalLighting;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.util.WorldUtil;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.event.world.ChunkDataEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * Persists Pulsar's SWMR light data in the chunk NBT so that chunks loaded
 * from disk do not need a full relight. Port of Starlight's
 * {@code SaveUtil.saveLightHook}/{@code loadLightHook} to the 1.12.2 Forge
 * {@link ChunkDataEvent} pair.
 *
 * <p>Save: only chunks whose initial propagation and edge reconciliation have
 * completed ({@code pulsar$isLightReady}) get the tag. A chunk saved
 * mid-relight simply carries no tag and is relit on next load — same fail-safe
 * Starlight uses.
 *
 * <p>Load: fires during chunk deserialisation, before {@code Chunk.onLoad}.
 * On a valid restore {@code pulsar$setSavedLightValid(true)} is set and
 * {@code MixinChunk.pulsar$onLoad} skips the initial-light queue entirely,
 * scheduling nibble/emptiness-map init and reconciliation with loaded neighbors
 * ({@link WorldLightManager#queueChunkLoadInit}).
 */
public final class LightDataSerializer {

    /**
     * Bump when the on-disk layout or BFS semantics change incompatibly.
     */
    // v14: distinguish vanilla gameplay light from the RGB maximum projection.
    // Older readers must not restore RGB_MAX data as ordinary scalar light.
    // v13: reject light saved after external bulk section/nibble writes (CQR),
    // which bypassed Pulsar's change notifications and could persist stale light.
    // v12: discard skylight persisted after dense per-chunk rebuilds, which
    // could leave incorrect light across chunk boundaries.
    // v11: rebuilds caches that may contain direct-sky columns left stale
    // after Java-null nibble slots prevented later section initialization.
    // v10: tracks the configured Thaumcraft crystal emission. Older Pulsar
    // builds must also reject these caches when rolling back the enhancement.
    // v9: invalidates v8 caches computed without Forge's contextual block
    // opacity/emission values.
    // v8: invalidates v7 caches that may have been written with vanilla-only
    // bounds when the published Depths Update a12 bridge failed to resolve.
    // v7: persists full per-world height ranges and invalidates caches that
    // omitted Depths Update's negative/upper sections.
    // v6: invalidated light computed before the 2026-07-26 correctness batch
    // (UNINIT-as-15 sync, missing extrude, decrease re-seed/continuation
    // fixes) — old data relights once on load.
    // v15: rebuild light that crossed sealed opposite-half slab boundaries.
    // v16: rebuild directional block and sky light computed with all outgoing faces closed.
    public static final int LIGHT_VERSION = 16;

    private static final String TAG_ROOT = "PulsarLight";
    private static final String TAG_VERSION = "version";
    private static final String TAG_RGB_MAX = "rgbMaxGameplayLight";
    private static final String TAG_CRYSTAL_LIGHT = "thaumcraftCrystalLight";
    private static final String TAG_ZERO_SECTION_STORAGE_INDEX = "zeroSectionStorageIndex";
    private static final String TAG_SECTIONS = "sections";
    private static final String TAG_Y = "y";
    private static final String TAG_BLOCK_STATE = "bs";
    private static final String TAG_BLOCK_DATA = "bd";
    private static final String TAG_SKY_STATE = "ss";
    private static final String TAG_SKY_DATA = "sd";

    /** SCALAR and RGB/VANILLA may share canonical light; RGB_MAX may not. */
    static boolean hasCompatibleGameplayLight(final NBTTagCompound root, final boolean projected) {
        return root.getInteger(TAG_VERSION) == LIGHT_VERSION
            && root.hasKey(TAG_RGB_MAX, Constants.NBT.TAG_BYTE)
            && root.getBoolean(TAG_RGB_MAX) == projected;
    }

    static boolean hasCompatibleHeight(NBTTagCompound root, WorldHeightContext height) {
        // Caches produced before CaveBiomes integration assumed that section zero was in slot zero.
        if (root.getInteger(TAG_ZERO_SECTION_STORAGE_INDEX) != Math.max(0, height.getStorageIndex(0))) {
            return false;
        }
        if (!root.hasKey("minBlockY") && !root.hasKey("maxBlockY")) {
            // Older caches may contain only the first 16 sections of a taller world.
            return height.getMinBlockY() == 0 && height.getMaxBlockY() == 255;
        }
        return root.hasKey("minBlockY", Constants.NBT.TAG_INT) && root.hasKey("maxBlockY", Constants.NBT.TAG_INT)
            && root.getInteger("minBlockY") == height.getMinBlockY()
            && root.getInteger("maxBlockY") == height.getMaxBlockY();
    }

    private static SWMRNibbleArray restoreNibble(final NBTTagCompound section, final String stateTag,
        final String dataTag) {
        final int state = section.getByte(stateTag);
        final byte[] raw = section.hasKey(dataTag, Constants.NBT.TAG_BYTE_ARRAY) ? section.getByteArray(dataTag) : null;
        if (raw != null && raw.length != SWMRNibbleArray.ARRAY_SIZE) {
            throw new IllegalStateException("Light nibble of wrong length: " + raw.length);
        }
        // clone: the NBT object owns the parsed array
        return SWMRNibbleArray.fromOwned(raw == null ? null : raw.clone(), state);
    }

    @SubscribeEvent
    public void onChunkSave(final ChunkDataEvent.Save event) {
        try {
            this.saveLight(event);
        } catch (final Throwable t) {
            // Failing to attach the tag is not fatal: the chunk will simply be
            // relit on next load.
            Pulsar.LOGGER.warn("Failed to save Pulsar light data for chunk ({}, {})",
                event.getChunk().x, event.getChunk().z, t);
        }
    }

    @SubscribeEvent
    public void onChunkLoad(final ChunkDataEvent.Load event) {
        try {
            this.loadLight(event);
        } catch (final Throwable t) {
            // Invalid or corrupt data: leave savedLightValid unset so the
            // chunk goes through the normal full-relight path.
            Pulsar.LOGGER.warn("Failed to load Pulsar light data for chunk ({}, {}) - chunk will be relit",
                event.getChunk().x, event.getChunk().z, t);
        }
    }

    private void saveLight(final ChunkDataEvent.Save event) {
        final Chunk chunk = event.getChunk();
        // Serialize a single visible-light generation. Server publication uses
        // this monitor through updateVisible; onUnload uses it while detaching.
        synchronized (chunk) {
            final int paletteGeneration = com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.current().generation;
            event.getData().removeTag(TAG_ROOT);
            final PulsarChunk pc = (PulsarChunk) chunk;
            if (!pc.pulsar$isLightReady()) {
                return;
            }

            final SWMRNibbleArray[] blockNibbles = pc.pulsar$getBlockNibbles();
            final SWMRNibbleArray[] skyNibbles = pc.pulsar$getSkyNibbles();
            if (blockNibbles == null || skyNibbles == null) {
                return;
            }

            // Any queued work in the 3x3 light cache can still update this
            // chunk's seam nibbles. Do not persist a mixed generation.
            final WorldLightManager mgr = ((PulsarWorld) chunk.getWorld()).pulsar$getLightManager();
            if (mgr != null
                && (mgr.hasPendingLightWorkNear(chunk.x, chunk.z) || mgr.hasFailedLightSamplesNear(chunk.x, chunk.z))) {
                return;
            }
            final boolean hasSky = chunk.getWorld().provider.hasSkyLight();
            final WorldHeightContext heightContext = WorldUtil.getHeightContext(chunk.getWorld());
            final int minLightSection = heightContext.getMinLightSection();

            final NBTTagList sections = new NBTTagList();
            for (int i = 0, len = blockNibbles.length; i < len; ++i) {
                // Java-null elements can remain in legacy or empty section
                // slots; serialize them like an absent null nibble.
                final SWMRNibbleArray blockNib = blockNibbles[i];
                final SWMRNibbleArray skyNib = hasSky ? skyNibbles[i] : null;
                final SWMRNibbleArray.SaveState blockState = blockNib == null ? null : blockNib.getSaveState();
                final SWMRNibbleArray.SaveState skyState = skyNib == null ? null : skyNib.getSaveState();
                if (blockState == null && skyState == null) {
                    continue;
                }
                final NBTTagCompound section = new NBTTagCompound();
                section.setInteger(TAG_Y, i + minLightSection);
                if (blockState != null) {
                    section.setByte(TAG_BLOCK_STATE, (byte) blockState.state);
                    if (blockState.data != null) {
                        section.setByteArray(TAG_BLOCK_DATA, blockState.data);
                    }
                }
                if (skyState != null) {
                    section.setByte(TAG_SKY_STATE, (byte) skyState.state);
                    if (skyState.data != null) {
                        section.setByteArray(TAG_SKY_DATA, skyState.data);
                    }
                }
                sections.appendTag(section);
            }

            final NBTTagCompound root = new NBTTagCompound();
            root.setInteger(TAG_VERSION, LIGHT_VERSION);
            root.setInteger("minBlockY", heightContext.getMinBlockY());
            root.setInteger("maxBlockY", heightContext.getMaxBlockY());
            final int zeroSectionStorageIndex = heightContext.getStorageIndex(0);
            if (zeroSectionStorageIndex > 0) {
                root.setInteger(TAG_ZERO_SECTION_STORAGE_INDEX, zeroSectionStorageIndex);
            }
            root.setBoolean(TAG_RGB_MAX, com.sumirelabs.pulsar.rgb.RgbSettings.projectsGameplayLight());
            root.setInteger(TAG_CRYSTAL_LIGHT, ThaumcraftCrystalLighting.cacheProfile());
            root.setTag(TAG_SECTIONS, sections);
            if (com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()) {
                var snapshot = ((com.sumirelabs.pulsar.rgb.RgbChunk) chunk).pulsar$getRgbSnapshot();
                if (snapshot == null)
                    return;
                com.sumirelabs.pulsar.rgb.RgbPersistence.save(root, snapshot);
                if (chunk.getWorld().provider.hasSkyLight()) {
                    var skySnapshot = ((com.sumirelabs.pulsar.rgb.RgbChunk) chunk).pulsar$getRgbSkySnapshot();
                    if (skySnapshot == null)
                        return;
                    com.sumirelabs.pulsar.rgb.RgbPersistence.save(root, skySnapshot, true);
                }
            }
            // Async save integrations must not label old planes with a new palette.
            if (paletteGeneration != com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.current().generation)
                return;
            event.getData().setTag(TAG_ROOT, root);
            // Clear only after a valid snapshot was serialized, while publication
            // is excluded. Later worker writes survive vanilla's modified=false.
            pc.pulsar$clearLightDirty();
        }
    }

    private void loadLight(final ChunkDataEvent.Load event) {
        final int paletteGeneration = com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.current().generation;
        final NBTTagCompound data = event.getData();
        if (!data.hasKey(TAG_ROOT, Constants.NBT.TAG_COMPOUND)) {
            return;
        }
        final NBTTagCompound root = data.getCompoundTag(TAG_ROOT);
        if (!hasCompatibleGameplayLight(root, com.sumirelabs.pulsar.rgb.RgbSettings.projectsGameplayLight())) {
            return;
        }
        if (root.getInteger(TAG_CRYSTAL_LIGHT) != ThaumcraftCrystalLighting.cacheProfile()) {
            return;
        }

        final WorldHeightContext heightContext = WorldUtil.getHeightContext(event.getChunk().getWorld());
        if (!hasCompatibleHeight(root, heightContext))
            return;
        final int minLightSection = heightContext.getMinLightSection();
        final int totalLightSections = heightContext.getTotalLightSections();

        final SWMRNibbleArray[] blockNibbles = new SWMRNibbleArray[totalLightSections];
        final SWMRNibbleArray[] skyNibbles = new SWMRNibbleArray[totalLightSections];
        for (int i = 0; i < totalLightSections; ++i) {
            blockNibbles[i] = new SWMRNibbleArray(null, true);
            skyNibbles[i] = new SWMRNibbleArray(null, true);
        }

        final NBTTagList sections = root.getTagList(TAG_SECTIONS, Constants.NBT.TAG_COMPOUND);
        for (int i = 0, len = sections.tagCount(); i < len; ++i) {
            final NBTTagCompound section = sections.getCompoundTagAt(i);
            final int sectionY = section.getInteger(TAG_Y);
            final int index = sectionY - minLightSection;
            if (index < 0 || index >= totalLightSections) {
                throw new IllegalStateException("Light section index out of range: " + sectionY);
            }
            if (section.hasKey(TAG_BLOCK_STATE, Constants.NBT.TAG_BYTE)) {
                blockNibbles[index] = restoreNibble(section, TAG_BLOCK_STATE, TAG_BLOCK_DATA);
            }
            if (section.hasKey(TAG_SKY_STATE, Constants.NBT.TAG_BYTE)) {
                skyNibbles[index] = restoreNibble(section, TAG_SKY_STATE, TAG_SKY_DATA);
            }
        }

        if (com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()) {
            var storage = com.sumirelabs.pulsar.rgb.RgbPersistence.load(root, heightContext);
            var skyStorage = event.getChunk().getWorld().provider.hasSkyLight()
                ? com.sumirelabs.pulsar.rgb.RgbPersistence.load(root, heightContext, true)
                : null;
            if (storage == null || (event.getChunk().getWorld().provider.hasSkyLight() && skyStorage == null))
                return;
            var rgb = (com.sumirelabs.pulsar.rgb.RgbChunk) event.getChunk();
            rgb.pulsar$setRgbStorage(storage);
            rgb.pulsar$setRgbSnapshot(storage.snapshot(1, blockNibbles));
            if (skyStorage != null) {
                rgb.pulsar$setRgbSkyStorage(skyStorage);
                rgb.pulsar$setRgbSkySnapshot(skyStorage.skySnapshot(heightContext, 1, skyNibbles, null));
            }
        }
        final PulsarChunk pc = (PulsarChunk) event.getChunk();
        pc.pulsar$setBlockNibbles(blockNibbles);
        pc.pulsar$setSkyNibbles(skyNibbles);
        if (paletteGeneration != com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.current().generation)
            return;
        if (event.getChunk() instanceof com.sumirelabs.pulsar.rgb.RgbChunk rgb)
            rgb.pulsar$setSavedPaletteGeneration(paletteGeneration);
        pc.pulsar$setSavedLightValid(true);
    }

}
