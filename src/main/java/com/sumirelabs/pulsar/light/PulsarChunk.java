/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import com.sumirelabs.pulsar.api.ExtendedChunk;

/**
 * Internal extension of {@link ExtendedChunk} exposing nibble storage to the
 * Pulsar engine. Mixed into {@code net.minecraft.world.chunk.Chunk} by
 * {@code com.sumirelabs.pulsar.mixin.MixinChunk}.
 *
 * <p>Pulsar's scalar release stores one block-light nibble group and one
 * sky-light nibble group per chunk. Future RGB modes can extend this
 * interface with G/B groups in their own subpackage without breaking the
 * scalar contract.
 */
public interface PulsarChunk extends ExtendedChunk {

    /** Server light publication and serialization hold the chunk monitor. */
    void pulsar$markLightDirty();
    void pulsar$clearLightDirty();

    /**
     * Sync Pulsar SWMR visible data → vanilla {@code blockLight}/{@code skyLight}
     * nibble arrays for chunk packets and compatibility code that reads
     * existing vanilla section storage directly. Empty sections have no
     * vanilla storage; {@link net.minecraft.world.chunk.Chunk#getLightFor}
     * reads Pulsar's visible arrays through the chunk mixin instead.
     */
    void pulsar$syncLightToVanilla();

    /** Packet selection uses physical storage indices, including height extensions. */
    default void pulsar$syncLightToVanilla(final int sectionMask) {
        this.pulsar$syncLightToVanilla();
    }

    void pulsar$setLightReady(boolean ready);

    /**
     * Internal engine gate. This becomes true after initial propagation so
     * neighbouring chunks can reconcile against this chunk while the public
     * light-ready flag remains false until every edge pass completes.
     */
    boolean pulsar$isLightUsable();

    void pulsar$setLightUsable(boolean usable);

    /**
     * Set by {@link LightDataSerializer} when valid persisted light data was
     * restored from NBT during chunk deserialisation. When true,
     * {@code MixinChunk.pulsar$onLoad} skips the full initial relight.
     */
    void pulsar$setSavedLightValid(boolean valid);

    boolean pulsar$hasSavedLightValid();

    /** How many sections the last packet brought. With a height mod these can be more than the packet's mask names. */
    int pulsar$getSectionsRead();

    // Block light
    SWMRNibbleArray[] pulsar$getBlockNibbles();

    void pulsar$setBlockNibbles(SWMRNibbleArray[] nibbles);

    boolean[] pulsar$getBlockEmptinessMap();

    void pulsar$setBlockEmptinessMap(boolean[] emptinessMap);

    // Sky light
    SWMRNibbleArray[] pulsar$getSkyNibbles();

    void pulsar$setSkyNibbles(SWMRNibbleArray[] nibbles);

    boolean[] pulsar$getSkyEmptinessMap();

    void pulsar$setSkyEmptinessMap(boolean[] emptinessMap);

}
