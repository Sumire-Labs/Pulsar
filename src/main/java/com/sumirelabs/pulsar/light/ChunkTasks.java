/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.BitSet;

import com.google.common.util.concurrent.SettableFuture;

import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;

/**
 * Per-chunk batched light work. Accumulates block changes, section changes,
 * initial lighting requests, and edge checks until processed by
 * {@link WorldLightManager}.
 */
public final class ChunkTasks {

    public final long chunkCoordinate;
    public final SettableFuture<Void> onComplete;
    public final long enqueueTimeNs;
    public IntSet changedPositions;
    int nextPositionPromotionCheck = AdaptiveChangedPositions.DENSE_THRESHOLD;
    /**
     * Per-section emptiness changes. Tri-state:
     * {@code null} = no change, {@code TRUE} = empty, {@code FALSE} = non-empty.
     */
    public Boolean[] changedSectionSet;
    /**
     * Non-null if this chunk needs initial lighting.
     */
    public Chunk initialLightChunk;
    /**
     * Full-relight generation coordinated by {@link WorldLightManager}.
     * Zero means this batch did not originate from a coordinated full relight.
     */
    public long initialLightGeneration;
    /**
     * Non-null if this chunk was loaded with valid persisted light and only
     * needs the cheap nibble/emptiness-map init (no BFS). Superseded by
     * {@link #initialLightChunk} when both are queued.
     */
    public Chunk loadInitChunk;
    public Boolean[] loadInitEmptySections;
    /** Sections whose block light came with packets, by index in the light arrays. */
    public BitSet packetSections;
    /** Old and incoming block-light levels packed into one byte per changed packet face cell. */
    public Int2IntOpenHashMap packetBlockLight;
    /** Heights above the world's bottom of the cell layers where sections from packets and others meet. */
    public BitSet packetSkyLayers;
    public IntOpenHashSet queuedEdgeChecksSky;
    public IntOpenHashSet queuedEdgeChecksBlock;
    /**
     * Generation whose final edge-reconciliation pass is carried by this
     * batch. Zero means the edge checks are ordinary maintenance work.
     */
    public long initialLightEdgeGeneration;
    public int edgeCheckAttempts;
    public int relightAttempts;
    boolean maintenanceIndexed;
    /** The queue's edit batch this task's first position arrived in. */
    long editBatch;
    Throwable failure;
    // An ordinary batch may run after this lane's edge, while its partner still owns the generation.
    ChunkLightCompletion editDuringPublication;

    public ChunkTasks(final long chunkCoordinate) {
        this.chunkCoordinate = chunkCoordinate;
        this.onComplete = SettableFuture.create();
        this.enqueueTimeNs = LightStats.enabled ? System.nanoTime() : 0L;
    }

    /** Combine older, already claimed edits with this batch. The last section transition wins. */
    void prependChanges(final ChunkTasks older) {
        if (older.changedPositions != null) {
            if (this.changedPositions != null)
                older.changedPositions.addAll(this.changedPositions);
            this.changedPositions = older.changedPositions;
        }
        if (older.changedSectionSet != null) {
            if (this.changedSectionSet != null) {
                for (int i = 0; i < this.changedSectionSet.length; ++i)
                    if (this.changedSectionSet[i] != null)
                        older.changedSectionSet[i] = this.changedSectionSet[i];
            }
            this.changedSectionSet = older.changedSectionSet;
        }
    }

}
