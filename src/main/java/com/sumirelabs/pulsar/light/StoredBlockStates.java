/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

/**
 * The block states of a chunk section in their stored form, supplied by the vanilla section container mixin. On a
 * server, equal words with the same palette object are equal blocks: a palette only ever gains entries.
 */
public interface StoredBlockStates {

    /** Palette ids of all cells, a sixteenth of the array for each layer, or null if states may be kept elsewhere. */
    long[] pulsar$words();

    Object pulsar$palette();

}
