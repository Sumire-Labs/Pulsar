/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.Arrays;
import java.util.BitSet;

import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * Helpers to import vanilla {@link ExtendedBlockStorage} nibble arrays into
 * Pulsar's {@link SWMRNibbleArray} containers and to publish SWMR visible
 * data back into the vanilla nibbles for rendering.
 *
 * <p>Pulsar (scalar release) keeps one block-light and one sky-light nibble
 * group per chunk. RGB-related arguments and behaviour from the original
 * SuperNova source have been removed.
 */
public final class ChunkLightHelper {

    private ChunkLightHelper() {}

    /**
     * Wrap each loaded section's vanilla sky-light {@link NibbleArray} in a
     * fresh {@link SWMRNibbleArray}. If {@code onlyWhereNull} is true, only
     * untouched ({@code NULL} state) entries are imported.
     */
    public static void importVanillaSky(final WorldHeightContext heightContext, final SWMRNibbleArray[] sky,
        final ExtendedBlockStorage[] storageArrays, final boolean onlyWhereNull) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < sky.length; ++i) {
            final int sectionY = i + minLight;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;
            final NibbleArray vanillaSky = storageArrays[storageIndex].getSkyLight();
            if (vanillaSky == null)
                continue;
            if (onlyWhereNull && !sky[i].isNullNibbleVisible())
                continue;
            sky[i] = SWMRNibbleArray.fromVanilla(vanillaSky);
        }
    }

    /**
     * Wrap each loaded section's vanilla block-light {@link NibbleArray} in a
     * fresh {@link SWMRNibbleArray}, replacing any existing entry.
     */
    public static void importVanillaBlock(final WorldHeightContext heightContext, final SWMRNibbleArray[] block,
        final ExtendedBlockStorage[] storageArrays) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < block.length; ++i) {
            final int sectionY = i + minLight;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;
            final NibbleArray vanillaBlock = storageArrays[storageIndex].getBlockLight();
            if (vanillaBlock == null)
                continue;
            block[i] = SWMRNibbleArray.fromVanilla(vanillaBlock);
        }
    }

    /**
     * Wrap each loaded section's vanilla nibble arrays WITHOUT copying: the
     * SWMR array shares the vanilla {@code byte[]} storage, so
     * {@code updateVisible()} publishes straight into what the renderer
     * reads. Thin-client use only — sharing the storage is safe only when
     * all light writes happen on the main thread.
     */
    public static void wrapVanillaBlock(final WorldHeightContext heightContext, final SWMRNibbleArray[] block,
        final ExtendedBlockStorage[] storageArrays) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < block.length; ++i) {
            final int sectionY = i + minLight;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;
            final NibbleArray vanillaBlock = storageArrays[storageIndex].getBlockLight();
            if (vanillaBlock == null)
                continue;
            block[i] = new SWMRNibbleArray(vanillaBlock.getData());
        }
    }

    /**
     * Sky-light variant of {@link #wrapVanillaBlock}.
     */
    public static void wrapVanillaSky(final WorldHeightContext heightContext, final SWMRNibbleArray[] sky,
        final ExtendedBlockStorage[] storageArrays) {
        wrapVanillaSky(heightContext, sky, storageArrays, -1);
    }

    /**
     * Wraps only the sections of a packet, or all with a mask of -1. The others keep their nibbles: one that is
     * unset shows the light of the section above, while its vanilla bytes still hold what it had long ago.
     */
    public static void wrapVanillaSky(final WorldHeightContext heightContext, final SWMRNibbleArray[] sky,
        final ExtendedBlockStorage[] storageArrays, final int packetMask) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < sky.length; ++i) {
            final int sectionY = i + minLight;
            if (packetMask != -1 && !heightContext.packetIncludes(packetMask, sectionY))
                continue;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;
            final NibbleArray vanillaSky = storageArrays[storageIndex].getSkyLight();
            if (vanillaSky == null)
                continue;
            sky[i] = new SWMRNibbleArray(vanillaSky.getData());
        }
    }

    /**
     * Readies a client chunk's sky light for a packet that replaces some of its sections. An unset section shows the
     * light of the one above it. Where that one is replaced, the section gets this light as its own, so that it
     * keeps what the rest of the chunk was lit with.
     *
     * @return heights above the world's bottom of the cell layers where replaced and other sections meet
     */
    public static BitSet beforeSkyPacket(final WorldHeightContext heightContext, final SWMRNibbleArray[] sky,
        final ExtendedBlockStorage[] storageArrays, final int packetMask) {
        final BitSet layers = new BitSet();
        for (int y = heightContext.getMinSection(); y < heightContext.getMaxSection(); ++y) {
            final boolean replaced = heightContext.packetIncludes(packetMask, y);
            if (replaced == heightContext.packetIncludes(packetMask, y + 1))
                continue;
            final int top = (y - heightContext.getMinSection()) << 4 | 15;
            layers.set(top, top + 2);
            if (replaced)
                continue;
            final int index = heightContext.getLightSectionIndex(y);
            if (sky[index] != null && !sky[index].isNullNibbleVisible())
                continue;
            final int storageIndex = heightContext.getStorageIndex(y);
            final ExtendedBlockStorage storage = storageIndex < storageArrays.length
                ? storageArrays[storageIndex]
                : null;
            final byte[] light = storage == null || storage.getSkyLight() == null
                ? new byte[SWMRNibbleArray.ARRAY_SIZE]
                : storage.getSkyLight().getData();
            copyVisibleSky(heightContext, sky, y, light);
            sky[index] = new SWMRNibbleArray(light);
        }
        return layers;
    }

    /**
     * Publish SWMR sky visible data back into the vanilla nibble arrays.
     */
    public static void syncSkyToVanilla(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] skyNibbles,
        final ExtendedBlockStorage[] storageArrays) {
        syncSkyToVanilla(heightContext, skyNibbles, storageArrays, -1);
    }

    public static void syncSkyToVanilla(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] skyNibbles,
        final ExtendedBlockStorage[] storageArrays, final int sectionMask) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < skyNibbles.length; ++i) {
            if (skyNibbles[i] == null)
                continue;

            final int sectionY = i + minLight;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (!selectedStorage(sectionMask, storageIndex))
                continue;
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;

            final NibbleArray vanilla = storageArrays[storageIndex].getSkyLight();
            if (vanilla == null)
                continue;

            copyVisibleSky(heightContext, skyNibbles, sectionY, vanilla.getData());
        }
    }

    /**
     * Publish SWMR block visible data back into the vanilla nibble arrays.
     */
    public static void syncBlockToVanilla(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] blockNibbles,
        final ExtendedBlockStorage[] storageArrays) {
        syncBlockToVanilla(heightContext, blockNibbles, storageArrays, -1);
    }

    public static void syncBlockToVanilla(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] blockNibbles,
        final ExtendedBlockStorage[] storageArrays, final int sectionMask) {
        final int minLight = heightContext.getMinLightSection();
        for (int i = 0; i < blockNibbles.length; ++i) {
            final SWMRNibbleArray nib = blockNibbles[i];
            if (nib == null)
                continue;

            final int sectionY = i + minLight;
            final int storageIndex = heightContext.getStorageIndex(sectionY);
            if (!selectedStorage(sectionMask, storageIndex))
                continue;
            if (storageIndex < 0 || storageIndex >= storageArrays.length || storageArrays[storageIndex] == null)
                continue;

            final NibbleArray vanilla = storageArrays[storageIndex].getBlockLight();
            if (vanilla == null)
                continue;

            final byte[] vanillaData = vanilla.getData();
            synchronized (nib) {
                final byte[] data = nib.getVisibleData();
                if (data != null) {
                    System.arraycopy(data, 0, vanillaData, 0, SWMRNibbleArray.ARRAY_SIZE);
                } else {
                    Arrays.fill(vanillaData, (byte) 0);
                }
            }
        }
    }

    /**
     * Fill a freshly created {@link ExtendedBlockStorage}'s nibble arrays from
     * the SWMR visible state. A section created AFTER a chunk is light-ready
     * gets all-zero vanilla nibbles and nothing re-publishes the engine's
     * (already-visible, therefore not-dirty) data into them: the naive column
     * fill is gated on {@code !lightReady} and {@code onNibbleVisible} only
     * fires on dirty nibbles — so without this the section ships to clients
     * black. Root cause of the 2026-07 black-chunk regression.
     */
    public static void fillVanillaFromEngine(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] skyNibbles,
        final SWMRNibbleArray[] blockNibbles,
        final ExtendedBlockStorage section,
        final int sectionY, final boolean hasSky) {
        final NibbleArray blockArr = section.getBlockLight();
        final NibbleArray skyArr = hasSky ? section.getSkyLight() : null;
        final int index = heightContext.getLightSectionIndex(sectionY);
        if (blockArr != null) {
            copyVisibleSection(blockNibbles == null || index < 0 ? null : blockNibbles[index],
                blockArr.getData(), false);
        }
        if (skyArr != null)
            copyVisibleSky(heightContext, skyNibbles, sectionY, skyArr.getData());
    }

    private static void copyVisibleSky(final WorldHeightContext heightContext, final SWMRNibbleArray[] skyNibbles,
        final int sectionY, final byte[] destination) {
        if (sectionY < heightContext.getMinLightSection()) {
            Arrays.fill(destination, (byte) 0);
            return;
        }
        if (skyNibbles == null || sectionY > heightContext.getMaxLightSection()) {
            Arrays.fill(destination, (byte) 0xFF);
            return;
        }
        // A missing sky section inherits the bottom layer of the first
        // materialized section above, rather than unconditionally full daylight.
        final int index = heightContext.getLightSectionIndex(sectionY);
        for (int i = index; i < skyNibbles.length; i++) {
            final SWMRNibbleArray nibble = skyNibbles[i];
            if (nibble == null)
                continue;
            synchronized (nibble) {
                if (nibble.isNullNibbleVisible())
                    continue;
                if (nibble.isUninitialisedVisible()) {
                    Arrays.fill(destination, (byte) 0);
                    return;
                }
                copyVisibleSection(nibble, destination, i != index);
                return;
            }
        }
        Arrays.fill(destination, (byte) 0xFF);
    }

    private static boolean selectedStorage(final int sectionMask, final int storageIndex) {
        // Full sync remains valid for worlds taller than an int packet mask.
        return storageIndex >= 0 && (sectionMask == -1
            || (storageIndex < Integer.SIZE && (sectionMask & (1 << storageIndex)) != 0));
    }

    private static void copyVisibleSection(final SWMRNibbleArray nibble,
        final byte[] destination, final boolean extrudeBottom) {
        if (nibble == null) {
            Arrays.fill(destination, (byte) 0);
            return;
        }
        synchronized (nibble) {
            final byte[] source = nibble.getVisibleData();
            if (source == null) {
                Arrays.fill(destination, (byte) 0);
            } else if (extrudeBottom) {
                final int layerBytes = SWMRNibbleArray.ARRAY_SIZE / 16;
                for (int y = 0; y < 16; y++) {
                    System.arraycopy(source, 0, destination, y * layerBytes, layerBytes);
                }
            } else if (source != destination) {
                System.arraycopy(source, 0, destination, 0, SWMRNibbleArray.ARRAY_SIZE);
            }
        }
    }

    /**
     * Read the visible block-light value at world coordinates {@code (x, y, z)}.
     * Returns {@code 0} if the section is out of bounds or the nibble is null.
     */
    public static int getBlockLight(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] block,
        final int x, final int y, final int z) {
        final int sectionY = y >> 4;
        final int idx = heightContext.getLightSectionIndex(sectionY);
        if (idx < 0) {
            return 0;
        }
        if (block == null) {
            return 0;
        }

        final SWMRNibbleArray nib = block[idx];
        if (nib == null)
            return 0;
        return nib.getVisible((x & 15) | ((z & 15) << 4) | ((y & 15) << 8));
    }

    /**
     * Read the visible sky-light value at world coordinates {@code (x, y, z)}.
     * Returns {@code 15} above the world top, {@code 0} below the world
     * bottom, and {@code 15} when the section nibble is unmaterialised
     * (matches vanilla expectations).
     */
    public static int getSkyLight(final WorldHeightContext heightContext,
        final SWMRNibbleArray[] sky,
        final int x, final int y, final int z) {
        final int sectionY = y >> 4;
        final int minLightSection = heightContext.getMinLightSection();
        final int maxLightSection = heightContext.getMaxLightSection();

        if (sectionY > maxLightSection) {
            return 15;
        }
        if (sectionY < minLightSection) {
            return 0;
        }
        if (sky == null) {
            return 15;
        }

        final int idx = heightContext.getLightSectionIndex(sectionY);
        final SWMRNibbleArray nib = sky[idx];
        if (nib == null || nib.isNullNibbleVisible()) {
            // Upstream semantics: extrude from the first non-null nibble
            // above (its bottom layer carries the column's shadow); 15 only
            // when nothing above exists.
            for (int i = idx + 1; i < sky.length; ++i) {
                final SWMRNibbleArray above = sky[i];
                if (above == null || above.isNullNibbleVisible()) {
                    continue;
                }
                if (above.isUninitialisedVisible()) {
                    return 0;
                }
                return above.getVisible((x & 15) | ((z & 15) << 4));
            }
            return 15;
        }
        if (nib.isUninitialisedVisible()) {
            // UNINIT = exists, all zero — NOT unknown/15.
            return 0;
        }
        return nib.getVisible(x, y, z);
    }

}
