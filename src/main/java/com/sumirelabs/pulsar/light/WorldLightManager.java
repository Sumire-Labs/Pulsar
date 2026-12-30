/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.engine.PulsarEngine;
import com.sumirelabs.pulsar.light.engine.ScalarBlockEngine;
import com.sumirelabs.pulsar.light.engine.ScalarSkyEngine;
import com.sumirelabs.pulsar.rgb.CanonicalLightSnapshot;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.SnapshotChunkMap;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.block.BlockEventData;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.play.server.SPacketBlockAction;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * Per-{@link World} light manager. Owns the worker threads, engine pools and
 * task queues that drive Pulsar's BFS lighting. Ported from SuperNova
 * {@code WorldLightManager} (1.7.10), with the RGB engine factories removed
 * and the API surface simplified for scalar mode only.
 */
public final class WorldLightManager {

    // Manual range relights are uncommon and may reserve a large region. Keep
    // them off the tick thread and serialize them against normal jobs per world.
    private static final ExecutorService RANGE_RELIGHTS = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Pulsar-RangeRelight");
        thread.setDaemon(true);
        return thread;
    });
    // Nonfair on purpose: a fair ReentrantReadWriteLock anywhere in the JVM makes the shared lock code slower for
    // every other one, including vanilla's EntityDataManager read on each entity update. A queued writer still
    // stops new readers, so range relights are not starved.
    private final ReentrantReadWriteLock lightingGate = new ReentrantReadWriteLock();

    private boolean blockFirstClientTick;
    private long clientBudgetLeft; // What the last client tick left of its light budget.
    private final ClientRenderUpdates<Chunk> clientRenderUpdates = new ClientRenderUpdates<>();

    private final World world;
    private final WorldHeightContext heightContext;
    private final ContextualLightManager contextualLight;
    private final DeferredLightChecks<Chunk> deferredLightChecks = new DeferredLightChecks<>();
    private volatile com.sumirelabs.pulsar.rgb.RgbContextualLightManager rgbContextualLight;
    // A client of a server that sends no colors computes them itself; brightness stays the server's.
    private final boolean clientColors;
    /** Without it a client cannot tell wrong light from light whose source it was not sent. */
    private final boolean allLightIsSent;

    private final SnapshotChunkMap loadedChunkMap = new SnapshotChunkMap();
    // Only accessed by server-thread packet/update callbacks, never by workers.
    private record DeferredPacket(Chunk chunk, long since, boolean needsLight) {
    }
    private final DeferredChunkUpdates<DeferredPacket> deferredChunkUpdates = new DeferredChunkUpdates<>();
    private boolean releasingChunkPackets;
    // Only of chunks in deferredChunkUpdates: a release that removes a chunk there sends its events.
    private final HeldBlockEvents<BlockEventData> heldBlockEvents = new HeldBlockEvents<>();
    private long blockEventTick = -1L;
    // Owner-thread recovery of chunks whose lighting failed. See recoverFailedLight().
    private static final int MAX_AUTOMATIC_RELIGHTS = 3;
    private static final long FAILED_RELIGHT_DELAY_TICKS = 20L;
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap automaticRelights = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap failedRelightAt = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private InitialChunkSendRetries<PlayerChunkMapEntry, Chunk> deferredInitialChunkSends;
    private final DeferredChunkUpdates<Chunk> deferredRelightRefreshes = new DeferredChunkUpdates<>();
    private static final class SentNeighbour {

        final PlayerChunkMapEntry entry;
        final Chunk chunk;
        CanonicalLightSnapshot light;
        int sections = -1;
        long afterSamples = -1L;
        List<Future<Void>> work;
        boolean newNeighbour = true;

        SentNeighbour(PlayerChunkMapEntry entry, Chunk chunk, CanonicalLightSnapshot light) {
            this.entry = entry;
            this.chunk = chunk;
            this.light = light;
        }

    }
    private long publishedSampleRounds;
    private final DeferredChunkUpdates<SentNeighbour> deferredSeamRefreshes = new DeferredChunkUpdates<>();
    private final DeferredChunkWatches<PlayerChunkMapEntry, Chunk, EntityPlayerMP> deferredChunkWatches = new DeferredChunkWatches<>();

    // Queues for sky and block light. On the server each is drained by its
    // own worker thread; on the client (thin mode) both are drained on the
    // main thread once per tick, so the engines can share storage with the
    // vanilla nibbles and mark render updates directly.
    private final LightQueue skyQueue;
    private final LightQueue blockQueue;
    private final InitialLightCoordinator initialLighting;
    private final LightEngineWorker skyWorker;
    private final LightEngineWorker blockWorker;

    private final LightStats stats;
    private final UnloadWaitBudget unloadWaitBudget = new UnloadWaitBudget(
        Math.max(0, Math.min(50, PulsarConfig.performance.unloadLightWaitBudgetMs)) * 1_000_000L,
        System::nanoTime);

    public WorldLightManager(final World world, final boolean hasSkyLight, final boolean hasBlockLight) {
        this.world = world;
        this.heightContext = WorldUtil.getHeightContext(world);
        this.contextualLight = new ContextualLightManager(world, this.heightContext);
        this.clientColors = world.isRemote && com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()
            && Pulsar.proxy.clientComputesColors();
        this.allLightIsSent = !world.isRemote || Pulsar.proxy.serverSendsAllLight();
        this.rgbContextualLight = !world.isRemote && com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()
            && com.sumirelabs.pulsar.api.RgbStateProperties.hasDynamicStates()
                ? new com.sumirelabs.pulsar.rgb.RgbContextualLightManager(world, this.heightContext)
                : null;
        this.skyQueue = hasSkyLight ? new LightQueue(this.heightContext) : null;
        // Block propagation consumes every position. Bulk sky work only peeks
        // at the set before rebuilding, so retain its cheaper hash-only enqueue path.
        this.blockQueue = hasBlockLight ? new LightQueue(this.heightContext, true) : null;
        this.stats = new LightStats(world.isRemote, world.provider.getDimension());
        if (this.skyQueue != null)
            this.skyQueue.setStats(this.stats);
        if (this.blockQueue != null)
            this.blockQueue.setStats(this.stats);
        // A tick changes many blocks of one chunk a few at a time. Workers are fast enough to take each
        // few as a task of their own, and the per-task setup then costs more than the light itself.
        if (!world.isRemote) {
            if (this.skyQueue != null)
                this.skyQueue.holdEditsUntilReleased();
            if (this.blockQueue != null)
                this.blockQueue.holdEditsUntilReleased();
        }
        this.initialLighting = new InitialLightCoordinator(
            this.loadedChunkMap, this.skyQueue, this.blockQueue);
        if (!world.isRemote)
            this.unloadWaitBudget.beginTick();
        this.skyWorker = hasSkyLight
            ? new LightEngineWorker(
                this.skyQueue,
                () -> this.rgbEngines()
                    ? new com.sumirelabs.pulsar.light.engine.RgbSkyEngine(world, this.heightContext)
                    : new ScalarSkyEngine(world, this.heightContext),
                (task, engine) -> this.processWithGate(task, engine, true),
                "propagateSkyChanges",
                !world.isRemote, world, this.stats.parallelJobsMax)
            : null;
        this.blockWorker = hasBlockLight
            ? new LightEngineWorker(
                this.blockQueue,
                () -> this.rgbEngines()
                    ? new com.sumirelabs.pulsar.light.engine.RgbBlockEngine(world, this.heightContext)
                    : new ScalarBlockEngine(world, this.heightContext),
                (task, engine) -> this.processWithGate(task, engine, false),
                "propagateBlockChanges",
                !world.isRemote, world, this.stats.parallelJobsMax)
            : null;
        if (this.skyWorker != null)
            this.skyWorker.pairWith(this.blockWorker);
    }

    public void registerChunk(final Chunk chunk) {
        if (!this.world.isRemote) {
            if (this.getLoadedChunk(chunk.x, chunk.z) != chunk)
                this.captureSentNeighbours(chunk.x, chunk.z);
            this.captureChunkLight(chunk);
        }
        this.loadedChunkMap.put(CoordinateUtils.getChunkKey(chunk.x, chunk.z), chunk);
    }

    private void captureSentNeighbours(int cx, int cz) {
        if (!(this.world instanceof WorldServer server) || server.getPlayerChunkMap() == null)
            return;
        // Both initial propagation and restored edge checks can reach diagonally.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if ((dx | dz) == 0)
                    continue;
                long key = CoordinateUtils.getChunkKey(cx + dx, cz + dz);
                PlayerChunkMapEntry entry = server.getPlayerChunkMap().getEntry(cx + dx, cz + dz);
                if (entry == null || !entry.isSentToPlayers())
                    continue;
                Chunk chunk = entry.getChunk();
                if (chunk == null || this.loadedChunkMap.get(key) != chunk)
                    continue;
                SentNeighbour pending = this.deferredSeamRefreshes.get(key);
                if (pending == null || pending.entry != entry || pending.chunk != chunk)
                    this.deferredSeamRefreshes.defer(key, new SentNeighbour(entry, chunk,
                        new CanonicalLightSnapshot((PulsarChunk) chunk, this.skyQueue != null)));
                else {
                    pending.sections = -1;
                    pending.newNeighbour = true;
                }
            }
        }
    }

    public void unregisterChunk(final int cx, final int cz) {
        this.automaticRelights.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.failedRelightAt.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.deferredLightChecks.removeChunk(cx, cz);
        this.clientRenderUpdates.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.deferredChunkUpdates.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.heldBlockEvents.remove(CoordinateUtils.getChunkKey(cx, cz));
        if (this.deferredInitialChunkSends != null)
            this.deferredInitialChunkSends.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.deferredRelightRefreshes.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.deferredSeamRefreshes.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.loadedChunkMap.remove(CoordinateUtils.getChunkKey(cx, cz));
        this.contextualLight.unload(cx, cz);
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.unload(cx, cz);
    }

    public ContextualLightManager contextualLight() {
        return this.contextualLight;
    }
    public com.sumirelabs.pulsar.rgb.RgbContextualLightManager rgbContextualLight() {
        return this.rgbContextualLight;
    }

    /** Forge WorldTick END includes tile ticks, unlike WorldServer.tick TAIL. */
    public void publishContextualLight() {
        if (!this.world.isRemote) {
            final boolean measure = PulsarConfig.debug.enableDebugStats;
            final long start = measure ? System.nanoTime() : 0L;
            ContextualLightManager.LightChanges collect = (x, y, z, lanes) -> this.deferredLightChecks
                .add(this.getLoadedChunk(x >> 4, z >> 4), x, y, z, lanes);
            this.contextualLight.flushSamples(collect);
            if (this.rgbContextualLight != null)
                this.rgbContextualLight.flushSamples(collect);
            this.deferredLightChecks.drain(
                (pos, chunk) -> this.getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) == chunk,
                this::queueSampledBlockChange);
            this.publishedSampleRounds++;
            if (measure)
                this.stats.recordSampleFlush(System.nanoTime() - start);
        }
    }

    private void captureChunkLight(final Chunk chunk) {
        final boolean measure = PulsarConfig.debug.enableDebugStats;
        final long start = measure ? System.nanoTime() : 0L;
        this.contextualLight.load(chunk);
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.load(chunk, this);
        if (measure)
            this.stats.recordSampleLoad(System.nanoTime() - start);
    }

    public Chunk getLoadedChunk(final int chunkX, final int chunkZ) {
        return this.loadedChunkMap.get(CoordinateUtils.getChunkKey(chunkX, chunkZ));
    }

    /**
     * Wait for loaded neighbours to finish their edges. A neighbour beyond the
     * view distance may never load; its arrival reconciles already-sent chunks.
     */
    public boolean areNeighboursLightReady(final int cx, final int cz) {
        for (int i = 0; i < 4; ++i) {
            final int nx = cx + ((i == 0) ? 1 : (i == 1) ? -1 : 0);
            final int nz = cz + ((i == 2) ? 1 : (i == 3) ? -1 : 0);
            final Chunk neighbour = this.loadedChunkMap.get(CoordinateUtils.getChunkKey(nx, nz));
            if (neighbour != null && !((PulsarChunk) neighbour).pulsar$isLightReady()) {
                return false;
            }
        }
        return true;
    }

    /** Queue a recheck for the requested light type, if this world has that lane. */
    public void queueLightCheck(final EnumSkyBlock lightType, final int x, final int y, final int z) {
        if (!this.world.isRemote)
            this.contextualLight.request(x, y, z);
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.request(x, y, z);
        if (com.sumirelabs.pulsar.compat.MultipartLightBridge.PRESENT
            && !this.world.isRemote && this.contextualLight.isOwnerThread()) {
            final Chunk chunk = this.getLoadedChunk(x >> 4, z >> 4);
            if (chunk != null && this.heightContext.containsBlockY(y)
                && chunk.getBlockState(x & 15, y, z & 15)
                    .getBlock() instanceof com.sumirelabs.pulsar.compat.MultipartLightBlock) {
                this.deferredLightChecks.add(chunk, x, y, z, lightType == EnumSkyBlock.SKY
                    ? ContextualLightSnapshot.SKY_CHANGED
                    : ContextualLightSnapshot.BLOCK_CHANGED);
                return;
            }
        }
        final LightQueue queue = lightType == EnumSkyBlock.SKY ? this.skyQueue : this.blockQueue;
        if (queue != null)
            queue.queueBlockChange(x, y, z);
    }

    /** Queue a block change whose effects may involve both light types. */
    public void queueBlockChange(final int x, final int y, final int z) {
        if (!this.world.isRemote)
            this.contextualLight.request(x, y, z);
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.request(x, y, z);
        this.queueSampledBlockChange(x, y, z);
    }

    /** Enqueue both lanes after the caller has requested or published contextual samples. */
    public void queueSampledBlockChange(final int x, final int y, final int z) {
        this.queueSampledBlockChange(x, y, z, ContextualLightSnapshot.BOTH_CHANGED);
    }
    public void queueSampledRgbChange(final int x, final int y, final int z, final int changes) {
        this.queueSampledBlockChange(x, y, z, changes);
    }

    void queueSampledBlockChange(final int x, final int y, final int z, final int changes) {
        if (this.skyQueue != null && (changes & ContextualLightSnapshot.SKY_CHANGED) != 0)
            this.skyQueue.queueBlockChange(x, y, z);
        if (this.blockQueue != null && (changes & ContextualLightSnapshot.BLOCK_CHANGED) != 0)
            this.blockQueue.queueBlockChange(x, y, z);
    }

    /**
     * A section's emptiness changed (e.g. a block placed into a new EBS).
     */
    public void queueSectionChange(final int cx, final int sectionY, final int cz, final boolean empty) {
        if (this.skyQueue != null)
            this.skyQueue.queueSectionChange(cx, sectionY, cz, empty);
        if (this.blockQueue != null)
            this.blockQueue.queueSectionChange(cx, sectionY, cz, empty);
    }

    public void queueChunkLight(final int cx, final int cz, final Chunk chunk) {
        this.initialLighting.queue(cx, cz, chunk);
    }

    /** Initialize restored storage and reconcile server seams against current neighbors. */
    public void queueChunkLoadInit(final int cx, final int cz, final Chunk chunk, final Boolean[] emptySections) {
        this.queueChunkLoadInit(this.skyQueue, cx, cz, chunk, emptySections, true);
        this.queueChunkLoadInit(this.blockQueue, cx, cz, chunk, emptySections, false);
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.recheckLoadedChunk(cx, cz, this);
    }

    private void queueChunkLoadInit(final LightQueue queue, final int cx, final int cz, final Chunk chunk,
        final Boolean[] emptySections, final boolean sky) {
        if (queue == null)
            return;
        // Packet sky light can be newer than the light that neighbours derived across the seam:
        // the blocks that changed it arrive inside the packet, never as client block changes.
        // Check the seams as for a restored server chunk. Block light reconciles packets itself.
        if (this.world.isRemote && !sky)
            queue.queueChunkLoadInit(cx, cz, chunk, emptySections);
        else
            queue.queueRestoredChunk(cx, cz, chunk, emptySections, sky);
    }

    /** Servers color through RGB engines; a client only when its server sends no colors. */
    private boolean rgbEngines() {
        return this.world.isRemote ? this.clientColors : com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled();
    }

    /** Whether this client world computes its colors itself because its server sends none. */
    public boolean computesClientColors() {
        return this.clientColors;
    }

    public boolean usesAuthoritativeClientLight(final boolean sky) {
        return this.world.isRemote && (Pulsar.proxy.authoritativeClientLight(this.world)
            || !this.clientColors && com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()
                && (sky
                    ? com.sumirelabs.pulsar.rgb.RgbClient.skyActive()
                    : com.sumirelabs.pulsar.rgb.RgbClient.active()));
    }

    public void queueClientSectionPacket(final Chunk chunk, final Boolean[] emptySections,
        final BitSet blockSections, final Int2IntOpenHashMap blockLightChanges, final BitSet skyLayers) {
        final boolean[] knownEmpty = ((PulsarChunk) chunk).pulsar$getSkyEmptinessMap();
        if (skyLayers != null && knownEmpty != null) {
            // A neighbour can have its turn first. It must not take new sections for empty and drop their light.
            for (int i = 0; i < knownEmpty.length; ++i)
                knownEmpty[i] &= emptySections[i];
        }
        if (this.skyQueue != null)
            this.skyQueue.queuePacketSkyLight(chunk.x, chunk.z, chunk, emptySections, skyLayers);
        if (this.blockQueue != null)
            this.blockQueue.queuePacketBlockLight(chunk.x, chunk.z, chunk, emptySections,
                blockSections == null || this.allLightIsSent ? blockSections : new BitSet(), blockLightChanges);
    }

    /** Light from a packet that waits for its own task can go on beyond the chunks of a client's present task. */
    public void continueBlockLight(final int x, final int y, final int z) {
        if (this.allLightIsSent && this.getLoadedChunk(x >> 4, z >> 4) != null)
            this.blockQueue.queueBlockChange(x, y, z);
    }

    public void removeChunkFromQueues(final int cx, final int cz) {
        this.initialLighting.removeChunk(cx, cz);
    }

    public boolean hasUpdates() {
        if (this.deferredLightChecks.hasPending())
            return true;
        if (this.skyQueue == null)
            return this.blockQueue != null && this.blockQueue.hasWork();
        if (this.blockQueue == null)
            return this.skyQueue.hasWork();
        // Initial completion in one lane can enqueue edge work in the other.
        // Keep one snapshot: separate reads can miss that handoff entirely.
        synchronized (this.skyQueue) {
            synchronized (this.blockQueue) {
                return this.skyQueue.hasWork() || this.blockQueue.hasWork();
            }
        }
    }

    public boolean hasChunkPendingLight(final int cx, final int cz) {
        return this.contextualLight.hasPending(cx, cz)
            || this.rgbContextualLight != null && this.rgbContextualLight.hasPending(cx, cz)
            || (this.skyQueue != null && this.skyQueue.hasPendingWork(cx, cz))
            || (this.blockQueue != null && this.blockQueue.hasPendingWork(cx, cz));
    }

    /**
     * Thin-client tick: process both queues within a shared main-thread budget. The
     * engines write into SWMR arrays that share storage with the vanilla
     * nibbles and mark render updates directly, so there is no separate
     * publish/drain step.
     */
    public void processClientRenderUpdates() {
        this.recoverFailedLight();
        final long started = System.nanoTime();
        final long budget = Math.max(1, Math.min(10, PulsarConfig.features.clientLightBudgetMs)) * 1_000_000L;
        this.processClientLight(started + budget);
        if (PulsarConfig.debug.enableDebugStats) {
            this.stats.recordClientDrain(System.nanoTime() - started, budget);
        }
        final int skySize = this.skyQueue != null ? this.skyQueue.size() : 0;
        final int blockSize = this.blockQueue != null ? this.blockQueue.size() : 0;
        this.stats.tick(skySize, blockSize);
    }

    /**
     * Lights the blocks that packets changed since the last client tick, before a frame draws them. Not every frame
     * has a tick. This spends what that tick left of its budget.
     */
    public void processClientEdits() {
        if (this.clientBudgetLeft > 0L && (this.skyQueue != null && this.skyQueue.hasBlockChanges()
            || this.blockQueue != null && this.blockQueue.hasBlockChanges()))
            this.processClientLight(System.nanoTime() + this.clientBudgetLeft);
    }

    private void processClientLight(final long deadline) {
        // Give carried notifications a turn before propagation can consume the
        // whole budget again. Newly published ranges share the same deadline.
        int renderMarks = this.drainClientRenderUpdates(deadline);
        // Alternate the first lane so an expensive atomic task cannot always
        // consume the other lane's entire shared budget.
        final LightEngineWorker first = this.blockFirstClientTick ? this.blockWorker : this.skyWorker;
        final LightEngineWorker second = this.blockFirstClientTick ? this.skyWorker : this.blockWorker;
        this.blockFirstClientTick = !this.blockFirstClientTick;
        boolean processed;
        do {
            processed = first != null && first.processOnePendingUntil(deadline);
            // Both lanes get a turn; do not short-circuit after the first succeeds.
            processed |= second != null && second.processOnePendingUntil(deadline);
        } while (processed && System.nanoTime() - deadline < 0L);
        renderMarks += this.drainClientRenderUpdates(deadline);
        if (LightStats.enabled)
            LightStats.engineRenderMarks += renderMarks;
        this.clientBudgetLeft = deadline - System.nanoTime();
    }

    private int drainClientRenderUpdates(final long deadline) {
        return this.clientRenderUpdates.drainWhile(this.loadedChunkMap::get,
            this::markClientRenderUpdate, () -> System.nanoTime() - deadline < 0L);
    }

    /** Hands the block changes held since the last call to the workers. Server thread only. */
    public void releaseHeldEdits() {
        if (this.skyQueue != null)
            this.skyQueue.releaseEdits();
        if (this.blockQueue != null)
            this.blockQueue.releaseEdits();
    }

    /** Called exactly once at WorldTick END, never by a lighting worker. */
    public void tickServerStats() {
        final int skySize = this.skyQueue != null ? this.skyQueue.size() : 0;
        final int blockSize = this.blockQueue != null ? this.blockQueue.size() : 0;
        this.stats.tick(skySize, blockSize);
    }

    public void queueClientRenderUpdate(final Chunk chunk, final int sectionY, final long bounds) {
        if (!this.world.isRemote)
            throw new IllegalStateException("Client render notification on a server world");
        if (LightStats.enabled)
            LightStats.engineRenderRequests++;
        if (!PulsarConfig.features.coalesceClientRenderUpdates) {
            this.markClientRenderUpdate(CoordinateUtils.getChunkKey(chunk.x, chunk.z), sectionY, bounds);
            if (LightStats.enabled)
                LightStats.engineRenderMarks++;
            return;
        }
        this.clientRenderUpdates.add(CoordinateUtils.getChunkKey(chunk.x, chunk.z), chunk, sectionY, bounds);
    }

    private void markClientRenderUpdate(final long key, final int sectionY, final long bounds) {
        final int x = CoordinateUtils.getChunkX(key) << 4;
        final int y = sectionY << 4;
        final int z = CoordinateUtils.getChunkZ(key) << 4;
        this.world.markBlockRangeForRenderUpdate(x + RenderBounds.minX(bounds), y + RenderBounds.minY(bounds),
            z + RenderBounds.minZ(bounds), x + RenderBounds.maxX(bounds), y + RenderBounds.maxY(bounds),
            z + RenderBounds.maxZ(bounds));
    }

    /** Queues wake their worker on insertion; statistics advance only at tick end. */
    @Deprecated
    public void scheduleUpdate() {
        // Retained for callers compiled against earlier Pulsar versions.
    }

    /** Starts the shared unload-wait allowance for this world's next tick. */
    public void beginTickUnloadWaitBudget() {
        if (!this.world.isRemote) {
            this.unloadWaitBudget.beginTick();
        }
    }

    /** A block update packet has no scalar light; a section packet does, and must wait. */
    public boolean canSendUpdatedChunkLight(final int cx, final int cz) {
        final Chunk chunk = this.getLoadedChunk(cx, cz);
        if (chunk == null || !((PulsarChunk) chunk).pulsar$isLightReady())
            return false;
        // Propagation from a neighboring task can also write this chunk's nibbles.
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++)
                if (this.hasPendingOrFailedLightWork(cx + dx, cz + dz))
                    return false;
        return true;
    }

    /** Initial and restored seam jobs own the baseline. Later ordinary edits have independent publications. */
    public boolean canSendPublishedChunkLight(int cx, int cz) {
        if (this.getLoadedChunk(cx, cz) == null)
            return false;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long key = CoordinateUtils.getChunkKey(cx + dx, cz + dz);
                Chunk neighbour = this.loadedChunkMap.get(key);
                if (this.initialLighting.hasFailed(key)
                    || neighbour != null && !((PulsarChunk) neighbour).pulsar$isLightReady()
                    || this.skyQueue != null && this.skyQueue.hasRestoredChunkWork(key)
                    || this.blockQueue != null && this.blockQueue.hasRestoredChunkWork(key))
                    return false;
            }
        }
        return true;
    }

    public void deferInitialChunkSend(PlayerChunkMapEntry entry, Chunk chunk) {
        if (this.deferredInitialChunkSends == null)
            this.deferredInitialChunkSends = new InitialChunkSendRetries<>();
        this.deferredInitialChunkSends.defer(CoordinateUtils.getChunkKey(chunk.x, chunk.z), entry, chunk);
    }

    public void retryInitialChunkSends() {
        if (this.deferredInitialChunkSends == null || this.deferredInitialChunkSends.size() == 0
            || !(this.world instanceof WorldServer server))
            return;
        this.deferredInitialChunkSends.drain((entry, chunk) -> !entry.isSentToPlayers()
            && server.getPlayerChunkMap().getEntry(chunk.x, chunk.z) == entry
            && entry.getChunk() == chunk && this.getLoadedChunk(chunk.x, chunk.z) == chunk,
            (entry, chunk) -> chunk.isPopulated() && this.canSendUpdatedChunkLight(chunk.x, chunk.z)
                && this.areNeighboursLightReady(chunk.x, chunk.z),
            PlayerChunkMapEntry::sendToPlayers);
    }

    public void deferChunkWatch(PlayerChunkMapEntry entry, Chunk chunk, EntityPlayerMP player) {
        this.deferredChunkWatches.defer(entry, chunk, player);
    }

    public void cancelDeferredChunkWatch(PlayerChunkMapEntry entry, EntityPlayerMP player) {
        this.deferredChunkWatches.cancel(entry, player);
    }

    public boolean isPendingChunkWatch(PlayerChunkMapEntry entry, EntityPlayerMP player) {
        return this.deferredChunkWatches.contains(entry, player);
    }

    public boolean isPendingChunkWatch(int cx, int cz, EntityPlayerMP player) {
        if (this.deferredChunkWatches.isEmpty() || !(this.world instanceof WorldServer server))
            return false;
        return this.isPendingChunkWatch(server.getPlayerChunkMap().getEntry(cx, cz), player);
    }

    public void deferChunkPacketUpdate(final Chunk chunk) {
        this.deferChunkPacketUpdate(chunk, true);
    }

    /**
     * Defers a chunk update packet. Section packets carry light and wait for it; block
     * change packets do not, but wait with touching chunks so a multi-chunk edit
     * reaches clients together. See {@link #shouldGroupChunkPacket}.
     */
    public void deferChunkPacketUpdate(final Chunk chunk, final boolean needsLight) {
        final long key = CoordinateUtils.getChunkKey(chunk.x, chunk.z);
        final DeferredPacket old = this.deferredChunkUpdates.get(key);
        if (old != null && old.chunk == chunk) {
            if (needsLight && !old.needsLight)
                this.deferredChunkUpdates.defer(key, new DeferredPacket(chunk, old.since, true));
            return;
        }
        this.deferredChunkUpdates.defer(key, new DeferredPacket(chunk, this.world.getTotalWorldTime(), needsLight));
    }

    /**
     * A sendable chunk update waits while a touching chunk cannot send its light yet:
     * that chunk may hold the rest of the same edit. Its packet is then released by
     * {@link #processDeferredChunkUpdates} together with the touching chunks.
     */
    public boolean shouldGroupChunkPacket(final int cx, final int cz) {
        if (this.releasingChunkPackets || PulsarConfig.performance.chunkPacketGroupWaitTicks <= 0)
            return false;
        // Same answer as canSendUpdatedChunkLight on each loaded touching chunk, but the 3x3 windows overlap
        // inside one 5x5 area, so each of its chunks is checked for pending or failed work at most once.
        int checked = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                final Chunk chunk = this.getLoadedChunk(cx + dx, cz + dz);
                if (chunk == null)
                    continue;
                if (!((PulsarChunk) chunk).pulsar$isLightReady())
                    return true;
                for (int ez = dz - 1; ez <= dz + 1; ez++) {
                    for (int ex = dx - 1; ex <= dx + 1; ex++) {
                        final int bit = 1 << ((ez + 2) * 5 + ex + 2);
                        if ((checked & bit) != 0)
                            continue;
                        checked |= bit;
                        if (this.hasPendingOrFailedLightWork(cx + ex, cz + ez))
                            return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean hasPendingOrFailedLightWork(final int cx, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        return this.contextualLight.hasPending(cx, cz)
            || this.rgbContextualLight != null && this.rgbContextualLight.hasPending(cx, cz)
            || this.getPendingWorkFutureAt(key) != null
            || this.initialLighting.hasFailed(key);
    }

    /** PlayerChunkMap clears its changed-entry set after update(), so it cannot own retries. */
    public void processDeferredChunkUpdates() {
        if (!(this.world instanceof WorldServer serverWorld))
            return;
        this.recoverFailedLight();
        if (this.deferredChunkWatches.isEmpty() && this.deferredChunkUpdates.size() == 0
            && this.deferredRelightRefreshes.size() == 0 && this.deferredSeamRefreshes.size() == 0)
            return;
        this.deferredChunkWatches.drain((entry, chunk) -> entry.getChunk() == chunk
            && this.getLoadedChunk(chunk.x, chunk.z) == chunk
            && serverWorld.getPlayerChunkMap().getEntry(chunk.x, chunk.z) == entry,
            (entry, chunk) -> this.canSendUpdatedChunkLight(chunk.x, chunk.z),
            player -> player.world == this.world && player.connection != null
                && player.connection.getNetworkManager().isChannelOpen(),
            (entry, player) -> {
                entry.sendToPlayer(player);
                if (entry.containsPlayer(player))
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                        new net.minecraftforge.event.world.ChunkWatchEvent.Watch(entry.getChunk(), player));
            });
        this.releaseChunkPacketUpdates(serverWorld);
        this.deferredRelightRefreshes.drain((key, chunk) -> {
            final PlayerChunkMapEntry entry = serverWorld.getPlayerChunkMap().getEntry(chunk.x, chunk.z);
            if (this.loadedChunkMap.get(key) != chunk || entry == null || entry.getChunk() != chunk)
                return DeferredChunkUpdates.Decision.DROP;
            return this.canSendUpdatedChunkLight(chunk.x, chunk.z)
                ? DeferredChunkUpdates.Decision.SEND
                : DeferredChunkUpdates.Decision.WAIT;
        }, (key, chunk) -> {
            this.deferredSeamRefreshes.remove(key);
            this.sendChunkLightRefresh(serverWorld.getPlayerChunkMap().getEntry(chunk.x, chunk.z),
                chunk, this.heightContext.getFullChunkSectionMask());
        });
        this.deferredSeamRefreshes.drain((key, sent) -> {
            Chunk chunk = sent.chunk;
            if (this.loadedChunkMap.get(key) != chunk
                || serverWorld.getPlayerChunkMap().getEntry(chunk.x, chunk.z) != sent.entry
                || !sent.entry.isSentToPlayers())
                return DeferredChunkUpdates.Decision.DROP;
            return this.seamWorkFinished(sent) && this.canSendPublishedChunkLight(chunk.x, chunk.z)
                ? DeferredChunkUpdates.Decision.SEND
                : DeferredChunkUpdates.Decision.WAIT;
        }, this::refreshSentNeighbour);
    }

    private void releaseChunkPacketUpdates(final WorldServer serverWorld) {
        if (this.deferredChunkUpdates.size() == 0)
            return;
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet held = ChunkPacketGroups.held(this.deferredChunkUpdates,
            (key, packet) -> packet.needsLight && !this.canSendUpdatedChunkLight(packet.chunk.x, packet.chunk.z),
            DeferredPacket::since, this.world.getTotalWorldTime(), PulsarConfig.performance.chunkPacketGroupWaitTicks);
        final boolean wasReleasing = this.releasingChunkPackets;
        this.releasingChunkPackets = true;
        try {
            this.deferredChunkUpdates.drain((key, packet) -> {
                final Chunk chunk = packet.chunk;
                final PlayerChunkMapEntry entry = serverWorld.getPlayerChunkMap().getEntry(chunk.x, chunk.z);
                if (this.loadedChunkMap.get(key) != chunk || entry == null || entry.getChunk() != chunk)
                    return DeferredChunkUpdates.Decision.DROP;
                if (held.contains(key) || packet.needsLight && !this.canSendUpdatedChunkLight(chunk.x, chunk.z))
                    return DeferredChunkUpdates.Decision.WAIT;
                return DeferredChunkUpdates.Decision.SEND;
            }, (key, packet) -> serverWorld.getPlayerChunkMap().getEntry(packet.chunk.x, packet.chunk.z).update());
        } finally {
            this.releasingChunkPackets = wasReleasing;
        }
        // Only now: an event may look at blocks of another chunk released in this round.
        this.heldBlockEvents.release(key -> this.deferredChunkUpdates.get(key) != null, this::sendHeldBlockEvent);
    }

    /**
     * Whether the chunk at a position still holds back block changes, which a block event there has to follow.
     * Changes that wait for no light leave now, so the event follows them within its tick, as it does in vanilla.
     */
    public boolean holdsBlockChanges(final BlockPos pos) {
        final long key = CoordinateUtils.getChunkKey(pos.getX() >> 4, pos.getZ() >> 4);
        if (this.deferredChunkUpdates.get(key) == null)
            return false;
        final long tick = this.world.getTotalWorldTime();
        if (this.blockEventTick != tick) {
            this.blockEventTick = tick; // Once for all events of a tick.
            this.releaseChunkPacketUpdates((WorldServer) this.world);
        }
        return this.deferredChunkUpdates.get(key) != null;
    }

    /** Sends a block event after the changes of its chunk. Call only while it {@link #holdsBlockChanges}. */
    public void holdBlockEvent(final BlockEventData event) {
        final BlockPos pos = event.getPosition();
        this.heldBlockEvents.hold(CoordinateUtils.getChunkKey(pos.getX() >> 4, pos.getZ() >> 4), event);
    }

    private void sendHeldBlockEvent(final BlockEventData event) {
        final BlockPos pos = event.getPosition();
        final Chunk chunk = this.getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4);
        // The client does not check the block, so an event must not reach the one that has replaced its own.
        if (chunk == null || chunk.getBlockState(pos).getBlock() != event.getBlock())
            return;
        this.world.getMinecraftServer().getPlayerList().sendToAllNearExcept(null, pos.getX(), pos.getY(), pos.getZ(),
            64.0D, this.world.provider.getDimension(),
            new SPacketBlockAction(pos, event.getBlock(), event.getEventID(), event.getEventParameter()));
    }

    /** Wait only for batches already present at the sampling boundary after this packet.
     * A steady stream of later edits must not extend this wait. */
    private boolean seamWorkFinished(SentNeighbour sent) {
        if (sent.afterSamples >= 0L) {
            if (sent.afterSamples == this.publishedSampleRounds)
                return false;
            sent.afterSamples = -1L;
            sent.work = new ArrayList<>();
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long key = CoordinateUtils.getChunkKey(sent.chunk.x + dx, sent.chunk.z + dz);
                    if (this.skyQueue != null)
                        this.skyQueue.collectCurrentWork(key, sent.work);
                    if (this.blockQueue != null)
                        this.blockQueue.collectCurrentWork(key, sent.work);
                }
            }
        }
        if (sent.work != null)
            for (Future<Void> task : sent.work)
                if (!task.isDone())
                    return false;
        return true;
    }

    private void refreshSentNeighbour(long key, SentNeighbour sent) {
        SPacketChunkData[] packets;
        synchronized (sent.chunk) {
            PulsarChunk chunk = (PulsarChunk) sent.chunk;
            int changed = sent.light.changedSectionMask(chunk, this.heightContext, sent.sections);
            // A section packet carries live blocks as well as published light. If edits were
            // already queued, correct those same sections after their publications reach us.
            if ((changed != 0 || sent.newNeighbour)
                && (this.hasPendingLightWorkNear(sent.chunk.x, sent.chunk.z)
                    || this.deferredLightChecks.hasPending())) {
                if (changed != 0) {
                    sent.light = new CanonicalLightSnapshot(chunk, this.skyQueue != null);
                    sent.sections = changed;
                }
                sent.newNeighbour = false;
                sent.afterSamples = this.publishedSampleRounds;
                sent.work = null;
                this.deferredSeamRefreshes.defer(key, sent);
            }
            if (changed == 0)
                return;
            // The snapshot compares storage slots; packets select sections by packet bit.
            int[] masks = ChunkUpdateMasks.split(this.heightContext.storageMaskToPacketMask(changed),
                this.heightContext.getFullChunkSectionMask());
            packets = new SPacketChunkData[masks.length];
            for (int i = 0; i < masks.length; i++)
                packets[i] = new SPacketChunkData(sent.chunk, masks[i]);
        }
        for (SPacketChunkData packet : packets)
            sent.entry.sendPacket(packet);
    }

    /**
     * Refresh an existing client chunk without unloading its tracked entities.
     * The mask holds packet bits, as {@code PlayerChunkMapEntry} collects them.
     */
    public void sendChunkLightRefresh(final PlayerChunkMapEntry entry, final Chunk chunk, final int mask) {
        for (int part : ChunkUpdateMasks.split(mask, this.heightContext.getFullChunkSectionMask()))
            entry.sendPacket(new SPacketChunkData(chunk, part));
    }

    private void processWithGate(final ChunkTasks task, final PulsarEngine engine, final boolean sky) {
        // Thin clients run scalar work (colors too when their server sends none),
        // or accept authoritative snapshots.
        // Do not stall the render thread behind a server palette transaction.
        boolean paletteGuard = !this.world.isRemote && com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled();
        if (paletteGuard)
            com.sumirelabs.pulsar.rgb.RgbReloadBarrier.enterLighting();
        // Range relights only run on server worlds; clients have one consumer.
        long workStarted = 0L;
        if (!this.world.isRemote)
            this.lightingGate.readLock().lock();
        try {
            if (!this.initialLighting.prepareTask(task, sky))
                return;
            if (!this.world.isRemote) {
                LightWork.record(task, sky);
                workStarted = LightWork.started();
            }
            if (this.usesAuthoritativeClientLight(sky)) {
                if (task.initialLightChunk != null)
                    this.initialLighting.completeInitial(task,
                        sky ? InitialLightCompletionState.SKY : InitialLightCompletionState.BLOCK);
                if (task.initialLightEdgeGeneration > 0L)
                    this.initialLighting.completeEdges(task,
                        sky ? InitialLightCompletionState.SKY : InitialLightCompletionState.BLOCK);
                return;
            }
            // Keep monochrome workers out of the larger RGB policy/dispatch path.
            if (!com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled()) {
                if (sky)
                    this.processSkyTask(task, engine);
                else
                    this.processBlockTask(task, engine);
                return;
            }
            if (sky) {
                boolean measureRgb = LightStats.enabled
                    && engine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine;
                long rgbStarted = measureRgb ? System.nanoTime() : 0L;
                if (engine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine rgb
                    && this.loadedChunkMap.get(task.chunkCoordinate) != null) {
                    try {
                        rgb.processColors(task);
                    } catch (com.sumirelabs.pulsar.light.engine.RgbSkyEngine.QueueOverflow overflow) {
                        this.requeueAfterOverflow(this.skyQueue, task,
                            CoordinateUtils.getChunkX(task.chunkCoordinate),
                            CoordinateUtils.getChunkZ(task.chunkCoordinate), "RGB sky");
                        return;
                    }
                }
                long scalarStarted = measureRgb ? System.nanoTime() : 0L;
                boolean scalar = !(engine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine rgb)
                    || rgb.requiresScalarLighting();
                boolean scalarSucceeded = true;
                if (!scalar) {
                    ((com.sumirelabs.pulsar.light.engine.RgbSkyEngine) engine).publishColors();
                    this.completeProjectedTask(task, engine, true);
                } else
                    scalarSucceeded = this.processSkyTask(task, engine);
                long scalarFinished = measureRgb ? System.nanoTime() : 0L;
                if (scalar && scalarSucceeded
                    && engine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine rgb) {
                    rgb.publishColors();
                    this.completeTaskLighting(task, true);
                }
                if (measureRgb) {
                    long total = System.nanoTime() - rgbStarted;
                    this.stats.skyWorkerTimeNs.addAndGet(total - (scalarFinished - scalarStarted));
                    this.stats.skyTaskMaxNs.accumulateAndGet(total, Math::max);
                }
            } else {
                boolean measureRgb = LightStats.enabled
                    && engine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine;
                long rgbStarted = measureRgb ? System.nanoTime() : 0L;
                if (engine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine rgb
                    && this.loadedChunkMap.get(task.chunkCoordinate) != null) {
                    try {
                        rgb.processColors(task);
                    } catch (com.sumirelabs.pulsar.light.engine.RgbBlockEngine.QueueOverflow overflow) {
                        this.requeueAfterOverflow(this.blockQueue, task,
                            CoordinateUtils.getChunkX(task.chunkCoordinate),
                            CoordinateUtils.getChunkZ(task.chunkCoordinate), "RGB");
                        return;
                    }
                }
                long scalarStarted = measureRgb ? System.nanoTime() : 0L;
                boolean scalar = !(engine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine rgb)
                    || rgb.requiresScalarLighting();
                boolean scalarSucceeded = true;
                if (!scalar) {
                    ((com.sumirelabs.pulsar.light.engine.RgbBlockEngine) engine).publishColors();
                    this.completeProjectedTask(task, engine, false);
                } else
                    scalarSucceeded = this.processBlockTask(task, engine);
                long scalarFinished = measureRgb ? System.nanoTime() : 0L;
                if (scalar && scalarSucceeded
                    && engine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine rgb) {
                    rgb.publishColors();
                    this.completeTaskLighting(task, false);
                }
                if (measureRgb) {
                    long total = System.nanoTime() - rgbStarted;
                    this.stats.blockWorkerTimeNs.addAndGet(total - (scalarFinished - scalarStarted));
                    this.stats.blockTaskMaxNs.accumulateAndGet(total, Math::max);
                }
            }
        } catch (final Throwable failure) {
            this.initialLighting.fail(task, failure);
            throw failure;
        } finally {
            if (workStarted != 0L)
                LightWork.finished(workStarted);
            if (!this.world.isRemote)
                this.lightingGate.readLock().unlock();
            if (paletteGuard)
                com.sumirelabs.pulsar.rgb.RgbReloadBarrier.exitLighting();
        }
    }

    /** RGB maximum and snapshot are installed before initial/edge readiness becomes observable. */
    private void completeProjectedTask(ChunkTasks task, PulsarEngine engine, boolean sky) {
        this.completeTaskLighting(task, sky);
        if (LightStats.enabled) {
            this.stats.chunksProcessed.incrementAndGet();
            this.stats.recordQueueLatency(task.enqueueTimeNs);
            if (sky) {
                this.stats.skyTasksProcessed.incrementAndGet();
                if (task.initialLightChunk != null)
                    this.stats.initialLightsRun.incrementAndGet();
            } else {
                this.stats.blockTasksProcessed.incrementAndGet();
                this.stats.blockPositionsProcessed
                    .addAndGet(((com.sumirelabs.pulsar.light.engine.RgbBlockEngine) engine).colorPositions());
            }
        }
    }

    private void completeTaskLighting(ChunkTasks task, boolean sky) {
        if (task.initialLightChunk != null)
            this.initialLighting.completeInitial(task,
                sky ? InitialLightCompletionState.SKY : InitialLightCompletionState.BLOCK);
        if (task.initialLightEdgeGeneration > 0L
            && (sky ? task.queuedEdgeChecksSky : task.queuedEdgeChecksBlock) != null)
            this.initialLighting.completeEdges(task,
                sky ? InitialLightCompletionState.SKY : InitialLightCompletionState.BLOCK);
    }

    private boolean processSkyTask(final ChunkTasks task, final PulsarEngine skyEngine) {
        final boolean statsOn = LightStats.enabled;
        final long t0 = statsOn ? System.nanoTime() : 0L;
        final int cx = CoordinateUtils.getChunkX(task.chunkCoordinate);
        final int cz = CoordinateUtils.getChunkZ(task.chunkCoordinate);
        boolean finishInitial = task.initialLightChunk != null;
        boolean finishEdges = task.initialLightEdgeGeneration > 0L
            && task.queuedEdgeChecksSky != null;

        if (this.loadedChunkMap.get(task.chunkCoordinate) == null) {
            this.initialLighting.fail(task,
                new java.util.concurrent.CancellationException("Chunk unloaded during lighting"));
            return false;
        }

        if (statsOn) {
            this.stats.chunksProcessed.incrementAndGet();
            this.stats.recordQueueLatency(task.enqueueTimeNs);
            skyEngine.setStats(this.stats);
        }

        // Full rebuilds can leave cross-chunk skylight inconsistent after dense
        // edits. Keep decrease and restoration together on the column-aware
        // incremental path regardless of batch size.
        boolean valueOverflowed = false;
        boolean edgeOverflowed = false;
        try {
            if (task.loadInitChunk != null && task.initialLightChunk == null) {
                if (task.packetSkyLayers != null && skyEngine instanceof ScalarSkyEngine scalar) {
                    scalar.reconcilePacketSkyLight(task.loadInitChunk, task.packetSkyLayers);
                } else {
                    // Persisted-light chunk: nibble/emptiness-map init only, no BFS.
                    skyEngine.loadInChunk(task.loadInitChunk, task.loadInitEmptySections);
                }
                valueOverflowed |= skyEngine.wasQueueOverflowed();
            }

            if (task.initialLightChunk != null) {
                if (statsOn)
                    this.stats.initialLightsRun.incrementAndGet();
                // A coordinated relight may absorb block/section changes
                // while it is still queued. Re-read emptiness at execution
                // time and let this single full pass cover that entire batch.
                skyEngine.light(task.initialLightChunk,
                    PulsarEngine.getEmptySectionsForChunk(task.initialLightChunk), false);
                valueOverflowed |= skyEngine.wasQueueOverflowed();
            } else if (task.changedSectionSet != null
                || (task.changedPositions != null && !task.changedPositions.isEmpty())) {
                skyEngine.blocksChangedInChunk(cx, cz, task.changedPositions, task.changedSectionSet);
                valueOverflowed |= skyEngine.wasQueueOverflowed();
            }

            if (task.queuedEdgeChecksSky != null) {
                skyEngine.checkChunkEdges(cx, cz, task.queuedEdgeChecksSky);
                edgeOverflowed |= skyEngine.wasQueueOverflowed();
            }

            if (valueOverflowed || edgeOverflowed) {
                finishInitial = false;
                finishEdges = false;
                if (!valueOverflowed && task.initialLightEdgeGeneration > 0L)
                    this.initialLighting.restartAfterEdgeOverflow(task, cx, cz, "Sky");
                else
                    this.requeueAfterOverflow(this.skyQueue, task, cx, cz, "Sky");
            }
        } catch (final Throwable t) {
            finishInitial = false;
            finishEdges = false;
            this.initialLighting.fail(task, t);
            if (this.loadedChunkMap.get(task.chunkCoordinate) != null) {
                Pulsar.LOGGER.error("Sky task for chunk ({}, {}) failed", cx, cz, t);
            } else {
                Pulsar.LOGGER.warn("Sky task for chunk ({}, {}) aborted - chunk unloaded during processing", cx, cz, t);
            }
        }

        if (finishInitial && !(skyEngine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine)) {
            this.initialLighting.completeInitial(task, InitialLightCompletionState.SKY);
        }
        if (finishEdges && !(skyEngine instanceof com.sumirelabs.pulsar.light.engine.RgbSkyEngine)) {
            this.initialLighting.completeEdges(task, InitialLightCompletionState.SKY);
        }

        skyEngine.setStats(null);
        if (statsOn) {
            final long elapsed = System.nanoTime() - t0;
            this.stats.skyWorkerTimeNs.addAndGet(elapsed);
            this.stats.skyTaskMaxNs.accumulateAndGet(elapsed, Math::max);
            this.stats.skyTasksProcessed.incrementAndGet();
        }
        return !valueOverflowed && !edgeOverflowed && task.failure == null;
    }

    private boolean processBlockTask(final ChunkTasks task, final PulsarEngine blockEngine) {
        final boolean statsOn = LightStats.enabled;
        // t0/t1/t2 stay unconditional: they also feed the slow-task warning.
        final long t0 = System.nanoTime();
        final int cx = CoordinateUtils.getChunkX(task.chunkCoordinate);
        final int cz = CoordinateUtils.getChunkZ(task.chunkCoordinate);
        boolean finishInitial = task.initialLightChunk != null;
        boolean finishEdges = task.initialLightEdgeGeneration > 0L
            && task.queuedEdgeChecksBlock != null;

        if (this.loadedChunkMap.get(task.chunkCoordinate) == null) {
            this.initialLighting.fail(task,
                new java.util.concurrent.CancellationException("Chunk unloaded during lighting"));
            return false;
        }

        if (statsOn) {
            this.stats.chunksProcessed.incrementAndGet();
            this.stats.recordQueueLatency(task.enqueueTimeNs);
            blockEngine.setStats(this.stats);
        }

        long changesNs = 0;
        int changesPos = 0, changesBfsInc = 0, changesBfsDec = 0;
        long edgesNs = 0;
        int edgeSec = 0, edgeBfsInc = 0, edgeBfsDec = 0;

        boolean valueOverflowed = false;
        boolean edgeOverflowed = false;
        try {
            if (task.loadInitChunk != null && task.initialLightChunk == null) {
                if (task.packetSections != null && blockEngine instanceof ScalarBlockEngine scalar) {
                    scalar.reconcilePacketBlockLight(task.loadInitChunk, task.loadInitEmptySections,
                        task.packetSections, task.packetBlockLight);
                } else {
                    // Persisted-light chunk: nibble/emptiness-map init only, no BFS.
                    blockEngine.loadInChunk(task.loadInitChunk, task.loadInitEmptySections);
                }
                valueOverflowed |= blockEngine.wasQueueOverflowed();
            }

            if (task.initialLightChunk != null) {
                blockEngine.light(task.initialLightChunk,
                    PulsarEngine.getEmptySectionsForChunk(task.initialLightChunk), false);
                valueOverflowed |= blockEngine.wasQueueOverflowed();
            } else if (task.changedSectionSet != null
                || (task.changedPositions != null && !task.changedPositions.isEmpty())) {
                final long t1 = System.nanoTime();
                blockEngine.blocksChangedInChunk(cx, cz, task.changedPositions, task.changedSectionSet);
                changesNs = System.nanoTime() - t1;
                changesPos = blockEngine.lastPositionsProcessed;
                changesBfsInc = blockEngine.lastBfsIncreaseTotal;
                changesBfsDec = blockEngine.lastBfsDecreaseTotal;
                if (statsOn)
                    this.stats.blockPositionsProcessed.addAndGet(changesPos);
                valueOverflowed |= blockEngine.wasQueueOverflowed();
            }

            if (task.queuedEdgeChecksBlock != null) {
                blockEngine.lastBfsIncreaseTotal = 0;
                blockEngine.lastBfsDecreaseTotal = 0;
                edgeSec = task.queuedEdgeChecksBlock.size();
                final long t2 = System.nanoTime();
                blockEngine.checkChunkEdges(cx, cz, task.queuedEdgeChecksBlock);
                edgesNs = System.nanoTime() - t2;
                edgeBfsInc = blockEngine.lastBfsIncreaseTotal;
                edgeBfsDec = blockEngine.lastBfsDecreaseTotal;
                edgeOverflowed |= blockEngine.wasQueueOverflowed();
            }

            if (valueOverflowed || edgeOverflowed) {
                finishInitial = false;
                finishEdges = false;
                if (!valueOverflowed && task.initialLightEdgeGeneration > 0L)
                    this.initialLighting.restartAfterEdgeOverflow(task, cx, cz, "Block");
                else
                    this.requeueAfterOverflow(this.blockQueue, task, cx, cz, "Block");
            }
        } catch (final Throwable t) {
            finishInitial = false;
            finishEdges = false;
            this.initialLighting.fail(task, t);
            if (this.loadedChunkMap.get(task.chunkCoordinate) != null) {
                Pulsar.LOGGER.error("Block task for chunk ({}, {}) failed", cx, cz, t);
            } else {
                Pulsar.LOGGER.warn("Block task for chunk ({}, {}) aborted - chunk unloaded during processing", cx, cz,
                    t);
            }
        }

        if (finishInitial && !(blockEngine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine)) {
            this.initialLighting.completeInitial(task, InitialLightCompletionState.BLOCK);
        }
        if (finishEdges && !(blockEngine instanceof com.sumirelabs.pulsar.light.engine.RgbBlockEngine)) {
            this.initialLighting.completeEdges(task, InitialLightCompletionState.BLOCK);
        }

        blockEngine.setStats(null);
        final long totalNs = System.nanoTime() - t0;
        if (statsOn) {
            this.stats.blockWorkerTimeNs.addAndGet(totalNs);
            this.stats.blockTaskMaxNs.accumulateAndGet(totalNs, Math::max);
            this.stats.blockTasksProcessed.incrementAndGet();
        }

        if (totalNs > 100_000_000L) {
            Pulsar.LOGGER.warn(
                "Slow block task: chunk ({},{}) total={}ms changes={}ms ({}pos, bfsInc={} bfsDec={}) edges={}ms ({}sec, bfsInc={} bfsDec={})",
                cx, cz, totalNs / 1_000_000L, changesNs / 1_000_000L, changesPos, changesBfsInc, changesBfsDec,
                edgesNs / 1_000_000L, edgeSec, edgeBfsInc, edgeBfsDec);
        }
        return !valueOverflowed && !edgeOverflowed && task.failure == null;
    }

    /**
     * Requeue a full relight after any operation in a task overflowed its BFS
     * queue. Coordinated relights retain their generation and defer completion
     * until the final attempt; ordinary update batches are promoted to a new
     * coordinated relight. A newer queued generation supersedes an older retry.
     */
    private boolean requeueAfterOverflow(final LightQueue queue, final ChunkTasks task,
        final int cx, final int cz, final String engineName) {
        if (task.initialLightChunk == null && task.initialLightEdgeGeneration > 0L)
            return this.initialLighting.restartAfterEdgeOverflow(task, cx, cz, engineName);
        if (task.relightAttempts < InitialLightCoordinator.MAX_RELIGHT_ATTEMPTS) {
            final Chunk chunk = this.loadedChunkMap.get(task.chunkCoordinate);
            if (chunk == null) {
                this.initialLighting.fail(task,
                    new java.util.concurrent.CancellationException("Chunk unloaded during retry"));
                return false;
            }
            if (task.initialLightGeneration <= 0L) {
                // An ordinary block/section/edge task has no completion state
                // to release. Promote its recovery to a coordinated relight
                // of every active lane so final sync and edge checks run.
                this.initialLighting.queueRecovery(cx, cz, chunk, 0);
                return true;
            }

            queue.requeueChunkLight(cx, cz, chunk,
                task.initialLightGeneration, task.relightAttempts);
            // A false return means a newer generation is already queued. It
            // still supersedes this attempt, so the old generation must not
            // report completion.
            return true;
        }

        Pulsar.LOGGER.error("{} engine: chunk ({}, {}) overflowed BFS queue {} times - giving up.",
            engineName, cx, cz, task.relightAttempts + 1);
        this.initialLighting.fail(task, new IllegalStateException(engineName + " lighting exhausted its retries"));
        return false;
    }

    /**
     * Failed lighting keeps a chunk and its neighbours unsent, so retry it with
     * growing delays (1, 2 and 4 seconds), then publish the best available light
     * rather than leave the area missing for players until it unloads.
     */
    private void recoverFailedLight() {
        // A successful relight ends the episode, so a later unrelated failure gets fresh retries.
        if (!this.automaticRelights.isEmpty()) {
            final var it = this.automaticRelights.keySet().iterator();
            while (it.hasNext()) {
                final long key = it.nextLong();
                final Chunk chunk = this.loadedChunkMap.get(key);
                if (chunk == null || ((PulsarChunk) chunk).pulsar$isLightReady() && !this.initialLighting.hasFailed(key)
                    && !this.initialLighting.isBestEffort(key))
                    it.remove();
            }
        }
        final long[] failed = this.initialLighting.failedKeys();
        if (failed.length == 0) {
            if (!this.failedRelightAt.isEmpty())
                this.failedRelightAt.clear();
            return;
        }
        if (this.failedRelightAt.size() > failed.length)
            this.failedRelightAt.keySet().retainAll(new it.unimi.dsi.fastutil.longs.LongOpenHashSet(failed));
        final long now = this.world.getTotalWorldTime();
        for (final long key : failed) {
            final Chunk chunk = this.loadedChunkMap.get(key);
            if (chunk == null)
                continue;
            final int attempts = this.automaticRelights.get(key);
            if (!this.failedRelightAt.containsKey(key)) {
                this.failedRelightAt.put(key, now + (FAILED_RELIGHT_DELAY_TICKS << attempts));
                continue;
            }
            if (now < this.failedRelightAt.get(key))
                continue;
            this.failedRelightAt.remove(key);
            final int cx = CoordinateUtils.getChunkX(key), cz = CoordinateUtils.getChunkZ(key);
            if (attempts < MAX_AUTOMATIC_RELIGHTS) {
                this.automaticRelights.put(key, attempts + 1);
                Pulsar.LOGGER.warn("Lighting failed for chunk ({}, {}); relighting it (attempt {} of {}).", cx, cz,
                    attempts + 1, MAX_AUTOMATIC_RELIGHTS);
                this.forceRelightChunk(cx, cz);
            } else if (this.initialLighting.publishFailedAnyway(key, chunk)) {
                Pulsar.LOGGER.error("Lighting for chunk ({}, {}) kept failing; sending its best available light.",
                    cx, cz);
                if (!this.world.isRemote)
                    this.deferredRelightRefreshes.defer(key, chunk);
            }
        }
    }

    public boolean forceRelightChunk(final int cx, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final Chunk chunk = this.loadedChunkMap.get(key);
        if (chunk == null)
            return false;
        if (!this.world.isRemote)
            this.captureChunkLight(chunk);
        final ChunkLightCompletion completion = this.initialLighting.queue(cx, cz, chunk);
        this.refreshAfterRelight(key, completion);
        return true;
    }

    /** Reload coordinator only: caller owns the world thread while RGB workers are stopped. */
    public int queuePaletteRelights() {
        if (this.world.isRemote || !this.contextualLight.isOwnerThread())
            throw new IllegalStateException("Palette relight requires server world thread");
        int count = 0;
        for (Chunk chunk : this.loadedChunkMap.valuesSnapshot()) {
            final long key = CoordinateUtils.getChunkKey(chunk.x, chunk.z);
            if (this.loadedChunkMap.get(key) != chunk)
                continue;
            var completion = this.initialLighting.queue(chunk.x, chunk.z, chunk);
            this.refreshAfterRelight(key, completion);
            ++count;
        }
        return count;
    }

    public void refreshPaletteSamples() {
        if (this.world.isRemote || !this.contextualLight.isOwnerThread())
            throw new IllegalStateException("Palette samples require server world thread");
        var replacement = com.sumirelabs.pulsar.api.RgbStateProperties.hasDynamicStates()
            ? new com.sumirelabs.pulsar.rgb.RgbContextualLightManager(this.world, this.heightContext)
            : null;
        // Scalar properties are unchanged by a color/filter overlay. Retain their
        // samples and keep the old RGB snapshot intact until every new sample succeeds.
        if (replacement != null)
            for (Chunk chunk : this.loadedChunkMap.valuesSnapshot())
                if (this.loadedChunkMap.get(CoordinateUtils.getChunkKey(chunk.x, chunk.z)) == chunk)
                    replacement.load(chunk, this);
        this.rgbContextualLight = replacement;
    }

    public void restorePaletteSamples(com.sumirelabs.pulsar.rgb.RgbContextualLightManager previous) {
        if (this.world.isRemote || !this.contextualLight.isOwnerThread())
            throw new IllegalStateException("Palette samples require server world thread");
        this.rgbContextualLight = previous;
    }

    /** Loaded chunks only; insertion order should grow outward from the requested center. */
    public int forceRelightChunks(final Collection<Long> coordinates) {
        if (this.world.isRemote)
            throw new IllegalStateException("Range relight requires a server world");
        if (!this.contextualLight.isOwnerThread())
            throw new IllegalStateException("Range relight requires the world thread");
        if (!PulsarConfig.features.experimentalRangeRelight) {
            int count = 0;
            for (final long key : new java.util.LinkedHashSet<>(coordinates))
                if (this.forceRelightChunk(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key)))
                    count++;
            return count;
        }
        final Map<Long, Chunk> targets = new LinkedHashMap<>();
        final Map<Long, Chunk> available = new LinkedHashMap<>();
        final Map<Long, ChunkTasks> tasks = new LinkedHashMap<>();
        for (final long key : coordinates) {
            final Chunk chunk = this.loadedChunkMap.get(key);
            if (chunk == null || targets.containsKey(key))
                continue;
            this.captureChunkLight(chunk);
            targets.put(key, chunk);
            final ChunkLightCompletion completion = this.initialLighting.queueDeferred(chunk);
            final ChunkTasks task = new ChunkTasks(key);
            task.initialLightChunk = chunk;
            task.initialLightGeneration = completion.generation;
            tasks.put(key, task);
            this.refreshAfterRelight(key, completion);
            for (int dz = -2; dz <= 2; dz++)
                for (int dx = -2; dx <= 2; dx++) {
                    final long nearKey = CoordinateUtils.getChunkKey(chunk.x + dx, chunk.z + dz);
                    final Chunk near = this.loadedChunkMap.get(nearKey);
                    if (near != null)
                        available.put(nearKey, near);
                }
        }
        if (!targets.isEmpty())
            RANGE_RELIGHTS.execute(() -> this.processRangeRelight(targets, available, tasks));
        return targets.size();
    }

    private void processRangeRelight(final Map<Long, Chunk> targets, final Map<Long, Chunk> available,
        final Map<Long, ChunkTasks> tasks) {
        boolean paletteGuard = com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled();
        if (paletteGuard)
            com.sumirelabs.pulsar.rgb.RgbReloadBarrier.enterLighting();
        this.lightingGate.writeLock().lock();
        try {
            java.util.function.LongPredicate current = key -> this.loadedChunkMap.get(key) == targets.get(key)
                && this.initialLighting.isCurrent(key, tasks.get(key).initialLightGeneration);
            if (this.skyQueue != null) {
                com.sumirelabs.pulsar.light.engine.RgbSkyEngine rgb = com.sumirelabs.pulsar.core.RgbMixinSelection
                    .rgbEnabled()
                        ? new com.sumirelabs.pulsar.light.engine.RgbSkyEngine(this.world, this.heightContext)
                        : null;
                if (rgb != null)
                    rgb.relightColors(targets, available, current);
                if (rgb == null || rgb.requiresScalarLighting())
                    new ScalarSkyEngine(this.world, this.heightContext).relightChunks(targets, available, current);
                if (rgb != null)
                    rgb.publishColors();
            }
            if (this.blockQueue != null) {
                com.sumirelabs.pulsar.light.engine.RgbBlockEngine rgb = com.sumirelabs.pulsar.core.RgbMixinSelection
                    .rgbEnabled()
                        ? new com.sumirelabs.pulsar.light.engine.RgbBlockEngine(this.world, this.heightContext)
                        : null;
                if (rgb != null)
                    rgb.relightColors(targets, available, current);
                if (rgb == null || rgb.requiresScalarLighting())
                    new ScalarBlockEngine(this.world, this.heightContext).relightChunks(targets, available, current);
                if (rgb != null)
                    rgb.publishColors();
            }
            for (final var entry : tasks.entrySet()) {
                if (!current.test(entry.getKey()))
                    continue;
                if (this.skyQueue != null)
                    this.initialLighting.completeInitial(entry.getValue(), InitialLightCompletionState.SKY);
                if (this.blockQueue != null)
                    this.initialLighting.completeInitial(entry.getValue(), InitialLightCompletionState.BLOCK);
            }
        } catch (final Throwable error) {
            Pulsar.LOGGER.error("Range relight failed; retrying current chunks through ordinary lighting", error);
            for (final var entry : tasks.entrySet()) {
                final ChunkTasks task = entry.getValue();
                if (this.loadedChunkMap.get(entry.getKey()) != task.initialLightChunk
                    || !this.initialLighting.isCurrent(entry.getKey(), task.initialLightGeneration))
                    continue;
                if (this.skyQueue != null)
                    this.skyQueue.queueChunkLight(task.initialLightChunk.x,
                        task.initialLightChunk.z, task.initialLightChunk, task.initialLightGeneration);
                if (this.blockQueue != null)
                    this.blockQueue.queueChunkLight(task.initialLightChunk.x,
                        task.initialLightChunk.z, task.initialLightChunk, task.initialLightGeneration);
            }
        } finally {
            this.lightingGate.writeLock().unlock();
            if (paletteGuard)
                com.sumirelabs.pulsar.rgb.RgbReloadBarrier.exitLighting();
        }
    }

    private void refreshAfterRelight(final long key, final ChunkLightCompletion completion) {
        final int cx = CoordinateUtils.getChunkX(key), cz = CoordinateUtils.getChunkZ(key);

        // 1.12.2 has no light-update packet, so a relight is invisible to
        // clients that already hold the chunk — resend it once propagation
        // and edge reconciliation complete. Packet construction must happen
        // on the server thread.
        if (!this.world.isRemote) {
            completion.future.addListener(() -> {
                if (!completion.published)
                    return;
                final MinecraftServer server = this.world.getMinecraftServer();
                if (server == null)
                    return;
                server.addScheduledTask(() -> {
                    if (!(this.world instanceof WorldServer))
                        return;
                    final PlayerChunkMapEntry entry = ((WorldServer) this.world).getPlayerChunkMap().getEntry(cx, cz);
                    final Chunk current = this.loadedChunkMap.get(key);
                    if (entry != null && current == completion.chunk
                        && ((PulsarChunk) current).pulsar$isLightReady()) {
                        // Neighbor jobs can still change this chunk after its own relight finishes.
                        this.deferredRelightRefreshes.defer(key, current);
                    }
                });
            }, Runnable::run);
        }
    }

    /** Any 3x3 light or contextual task can still publish data into this chunk. */
    public boolean hasPendingLightWorkNear(final int cx, final int cz) {
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final long key = CoordinateUtils.getChunkKey(cx + dx, cz + dz);
                if (this.contextualLight.hasPending(cx + dx, cz + dz)
                    || this.rgbContextualLight != null && this.rgbContextualLight.hasPending(cx + dx, cz + dz)
                    || this.getPendingWorkFutureAt(key) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Failed propagation can leave incomplete light anywhere in its 3x3 write region. */
    public boolean hasFailedLightWorkNear(int cx, int cz) {
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++)
                if (this.initialLighting.hasFailed(CoordinateUtils.getChunkKey(cx + dx, cz + dz)))
                    return true;
        return false;
    }

    /** Invalid disk caches include failed propagation and degraded contextual samples.
     * Sample retry backoff alone still does not block packet visibility. */
    public boolean hasFailedLightSamplesNear(int cx, int cz) {
        if (this.hasFailedLightWorkNear(cx, cz))
            return true;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++)
                if (this.initialLighting.isBestEffort(CoordinateUtils.getChunkKey(cx + dx, cz + dz))
                    || this.contextualLight.hasFailedSamples(cx + dx, cz + dz)
                    || this.rgbContextualLight != null && this.rgbContextualLight.hasFailedSamples(cx + dx, cz + dz))
                    return true;
        return false;
    }

    /**
     * Wait briefly for all queued or in-flight work touching a chunk. Returns
     * {@code false} on timeout/interruption so unload can invalidate the saved
     * light instead of serialising data while a worker may still mutate it.
     */
    public boolean awaitPendingWork(final int cx, final int cz) {
        if (this.world.isRemote) {
            return true;
        }
        // Nothing ends the tick while this thread waits.
        this.releaseHeldEdits();

        long waitedNs = 0L;
        while (true) {
            final Future<Void> pending = this.getPendingWorkFutureNear(cx, cz);
            if (pending == null) {
                return this.finishUnloadWait(waitedNs, !this.hasFailedLightWorkNear(cx, cz));
            }
            final long remaining = this.unloadWaitBudget.remainingNs();
            if (remaining <= 0L) {
                this.stats.recordUnloadWaitBudgetExhausted();
                return this.finishUnloadWait(waitedNs, false);
            }
            final long waitStartedAtNs = System.nanoTime();
            try {
                pending.get(remaining, TimeUnit.NANOSECONDS);
            } catch (final InterruptedException e) {
                waitedNs += this.recordUnloadWaitSince(waitStartedAtNs);
                Thread.currentThread().interrupt();
                Pulsar.LOGGER.warn("Interrupted while waiting for light work on chunk ({}, {})", cx, cz);
                return this.finishUnloadWait(waitedNs, false);
            } catch (final TimeoutException e) {
                waitedNs += this.recordUnloadWaitSince(waitStartedAtNs);
                this.stats.recordUnloadWaitTimeout();
                if (this.unloadWaitBudget.remainingNs() == 0L) {
                    this.stats.recordUnloadWaitBudgetExhausted();
                }
                return this.finishUnloadWait(waitedNs, false);
            } catch (final CancellationException | java.util.concurrent.ExecutionException e) {
                waitedNs += this.recordUnloadWaitSince(waitStartedAtNs);
                return this.finishUnloadWait(waitedNs, false);
            }
            waitedNs += this.recordUnloadWaitSince(waitStartedAtNs);
        }
    }

    private long recordUnloadWaitSince(final long startedAtNs) {
        return this.unloadWaitBudget.recordWaitSince(startedAtNs);
    }

    private boolean finishUnloadWait(final long waitedNs, final boolean settled) {
        this.stats.recordUnloadWait(waitedNs);
        return settled;
    }

    public void recordUnloadLightInvalidation() {
        this.stats.recordUnloadLightInvalidation();
    }

    private Future<Void> getPendingWorkFutureAt(final long key) {
        Future<Void> future = this.skyQueue == null ? null : this.skyQueue.getPendingWorkFuture(key);
        if (future != null) {
            return future;
        }
        future = this.blockQueue == null ? null : this.blockQueue.getPendingWorkFuture(key);
        if (future != null) {
            return future;
        }
        return this.initialLighting.getPendingFuture(key);
    }

    private Future<Void> getPendingWorkFutureNear(final int cx, final int cz) {
        return ChunkWorkNeighborhood.findPendingFuture(cx, cz, this::getPendingWorkFutureAt);
    }

    public void shutdown() {
        // Late jobs must fail the same registration checks as chunk unload.
        this.loadedChunkMap.clear();
        this.deferredLightChecks.clear();
        this.clientRenderUpdates.clear();
        this.deferredChunkUpdates.clear();
        this.heldBlockEvents.clear();
        this.automaticRelights.clear();
        this.failedRelightAt.clear();
        if (this.deferredInitialChunkSends != null)
            this.deferredInitialChunkSends.clear();
        this.deferredRelightRefreshes.clear();
        this.deferredSeamRefreshes.clear();
        this.deferredChunkWatches.clear();
        if (this.rgbContextualLight != null)
            this.rgbContextualLight.clear();
        if (this.skyWorker != null)
            this.skyWorker.requestStop();
        if (this.blockWorker != null)
            this.blockWorker.requestStop();
        if (this.skyWorker != null)
            this.skyWorker.awaitStop();
        if (this.blockWorker != null)
            this.blockWorker.awaitStop();
        this.stats.close();
    }

}
