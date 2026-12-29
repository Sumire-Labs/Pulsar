package com.sumirelabs.pulsar.dynamic;

import java.util.*;
import java.util.concurrent.*;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.rgb.RgbSettings;
import com.sumirelabs.pulsar.util.LoadedChunks;

import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/** Server-owned transient lighting. Published fields never enter chunk arrays or saved light. */
public final class DynamicLights {

    public enum Mode {
        OFF, VISUAL, GAMEPLAY
    }
    private static Mode mode = Mode.OFF;
    private static final Map<World, State> WORLDS = new ConcurrentHashMap<>();
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(64), r -> {
            Thread t = new Thread(r, "Pulsar dynamic light");
            t.setDaemon(true);
            return t;
        });
    static final class Source {

        BlockPos pos;
        int emission;
        long sampled = -100;
        long revision;
        boolean dirty = true;
        /** Tick the source last became dirty; how long a moved light has waited for its new field. */
        long dirtySince;
        boolean player;
        /** Within {@link #NEAR_PLAYER} blocks of a player this tick. */
        boolean near;
        CompletableFuture<DynamicLightField> pending;
        DynamicLightField field;
        /** {@link DynamicLightGeometry.Sampler#sample} of the surroundings behind {@link #pending} and {@link #field}. */
        long pendingSample, fieldSample;
        /** {@link DynamicLightGeometry.Sampler#glance} at the surroundings behind {@link #field}, or 0. */
        long fieldGlance;

    }
    /**
     * Capture order. Moved sources go first: players, then sources near a player, then the rest, each longest-waiting
     * first. Stationary refreshes share what remains, oldest first. A plain oldest-first rotation made every source
     * wait behind the stationary refreshes of all the others, so a held torch blinked when flying.
     */
    static final Comparator<Source> SCHEDULE = Comparator.<Source>comparingInt(source -> source.dirty ? 0 : 1)
        .thenComparingInt(source -> source.player ? 0 : 1).thenComparingInt(source -> source.near ? 0 : 1)
        .thenComparingLong(source -> source.dirty ? source.dirtySince : source.sampled);
    /**
     * Captures per tick, within {@link #CAPTURE_BUDGET_NANOS}. Two in total let a few hundred moving lights wait
     * seconds for their new field; moved sources may now use the whole budget, while stationary refreshes stay at
     * {@link #MAX_REFRESHES} so a world full of still lights does not spend it every tick.
     */
    static final int MAX_CAPTURES = 16, MAX_REFRESHES = 2;
    static final long CAPTURE_BUDGET_NANOS = 2_000_000L;
    static final double NEAR_PLAYER = 96;
    static final long MAX_FAR_WAIT_TICKS = 20;
    /**
     * An experience orb is captured again once it is this many blocks away from its last capture, or after this many
     * ticks. Orbs come in dozens and fly to the player, and capturing each of them in every block it crossed took the
     * whole budget. Clients draw the light at the orb itself, so only its shadows and server-side light queries lag.
     */
    static final double ORB_CAPTURE_REACH = 2.5;
    static final int ORB_CAPTURE_TICKS = 10;
    private static final class State {

        final Map<Integer, Source> sources = new LinkedHashMap<>();
        volatile List<DynamicLightField> visible = List.of();
        final Map<BlockKey, Integer> blockIds = new HashMap<>();
        final DynamicLightGeometry.Sampler sampler = new DynamicLightGeometry.Sampler();
        int nextBlockId = -1;
        long tick, revision;

    }
    private DynamicLights() {}
    public static void initialize() {
        var settings = PulsarConfig.dynamicLights;
        mode = PulsarConfig.enabled && settings.enabled ? settings.mode : Mode.OFF;
        DynamicLightNetwork.initialize();
        MinecraftForge.EVENT_BUS.register(new DynamicLights());
    }
    public static Mode mode() {
        return mode;
    }
    /** Cheap gate for per-block light queries: false whenever {@link #gameplay} must return 0 for every world. */
    public static boolean hasGameplayLight() {
        return mode == Mode.GAMEPLAY;
    }
    public static int gameplay(World world, int x, int y, int z) {
        if (world.isRemote || mode != Mode.GAMEPLAY)
            return 0;
        State state = WORLDS.get(world);
        if (state == null)
            return 0;
        int value = 0;
        for (var field : state.visible)
            value = DynamicLightField.merge(value, field.get(x, y, z));
        return DynamicLightField.brightness(value, RgbSettings.projectsGameplayLight());
    }
    @SubscribeEvent
    public void unload(WorldEvent.Unload event) {
        if (event.getWorld().isRemote)
            return;
        State state = WORLDS.remove(event.getWorld());
        if (state != null)
            for (var source : state.sources.values())
                if (source.pending != null)
                    source.pending.cancel(false);
        DynamicLightNetwork.unload(event.getWorld());
    }
    @SubscribeEvent
    public void tick(TickEvent.WorldTickEvent event) {
        World world = event.world;
        if (world.isRemote || mode == Mode.OFF || event.phase != TickEvent.Phase.END)
            return;
        State state = WORLDS.computeIfAbsent(world, w -> new State());
        ++state.tick;
        Set<Integer> present = new HashSet<>();
        boolean changed = false;
        // Drain completed work BEFORE observing movement. Otherwise crossing a cell boundary
        // can discard even a completed result, starving continuously moving sources.
        for (Source source : state.sources.values()) {
            if (source.pending == null || !source.pending.isDone())
                continue;
            try {
                DynamicLightField next = source.pending.join();
                source.fieldSample = source.pendingSample;
                source.fieldGlance = 0;
                if (!next.sameLight(source.field)) {
                    source.field = next;
                    source.revision = ++state.revision;
                    changed = true;
                }
            } catch (CompletionException | CancellationException exception) {
                Pulsar.LOGGER.warn("Dynamic light propagation failed", exception);
            }
            source.pending = null;
        }
        if (PulsarConfig.dynamicLights.playerLightSources)
            for (EntityPlayer player : world.playerEntities) {
                if (!player.isEntityAlive() || player.isSpectator() || player.world != world)
                    continue;
                BlockPos pos = new BlockPos(player.posX, player.posY + player.getEyeHeight(), player.posZ);
                int emission;
                try {
                    emission = DynamicLightField.merge(
                        DynamicLightGeometry.itemEmission(world, pos, player.getHeldItemMainhand(),
                            RgbMixinSelection.rgbEnabled()),
                        DynamicLightGeometry.itemEmission(world, pos, player.getHeldItemOffhand(),
                            RgbMixinSelection.rgbEnabled()));
                } catch (RuntimeException exception) {
                    continue;
                } // Unsupported item states are not light sources.
                  // One source per player: neither burning nor held light may overwrite the other.
                if (player.isBurning())
                    emission = DynamicLightField.merge(emission,
                        DynamicLightGeometry.fireEmission(world, pos, RgbMixinSelection.rgbEnabled()));
                if (emission == 0)
                    continue;
                changed |= track(state, present, player.getEntityId(), pos, emission);
                state.sources.get(player.getEntityId()).player = true;
            }
        // Entities and block entities share the same bounded propagation budget.
        // Use their physical center, not client-only item bobbing or flame animation.
        var options = PulsarConfig.dynamicLights;
        boolean rgb = RgbMixinSelection.rgbEnabled();
        // Walk the world lists by index. Asking a mod block, item or block entity for its light can
        // load another block entity or entity, which appends to the list being walked; an iterator
        // would then throw ConcurrentModificationException and take the server down.
        if (options.entityLightSources) {
            var entities = world.loadedEntityList;
            for (int i = 0; i < entities.size(); i++)
                changed |= trackEntity(state, present, world, entities.get(i), options, rgb);
            // Lightning lives only in the weather list.
            var weather = world.weatherEffects;
            for (int i = 0; i < weather.size(); i++)
                changed |= trackEntity(state, present, world, weather.get(i), options, rgb);
        }
        if (options.blockEntityLightSources) {
            var tiles = world.loadedTileEntityList;
            for (int i = 0; i < tiles.size(); i++) {
                var tile = tiles.get(i);
                if (!DynamicLightEmitters.mayEmit(tile) || tile.isInvalid())
                    continue;
                // Without players a world keeps the block entities of unloaded chunks in its list.
                Chunk chunk = LoadedChunks.peek(world, tile.getPos().getX() >> 4, tile.getPos().getZ() >> 4);
                if (chunk == null)
                    continue;
                boolean unloading = chunk.unloadQueued;
                if (tile instanceof net.minecraft.tileentity.TileEntityPiston piston) {
                    BlockPos pos = tile.getPos();
                    int emission;
                    try {
                        emission = DynamicLightGeometry.stateEmission(world, pos, piston.getPistonState(), rgb);
                    } catch (RuntimeException unsupported) {
                        emission = 0; // A contextual mod block may require its own block entity at this position.
                    }
                    if (emission != 0)
                        changed |= track(state, present, blockId(state, pos, 0), pos, emission);
                } else if (tile instanceof net.minecraft.tileentity.TileEntityBeacon beacon) {
                    for (var light : DynamicLightEmitters.beam(world, beacon, rgb))
                        changed |= track(state, present, blockId(state, light.pos(), 1), light.pos(), light.emission());
                } else {
                    BlockPos pos = DynamicLightEmitters.blockEntityPos(world, tile);
                    int emission = DynamicLightEmitters.blockEntity(world, tile, pos, rgb);
                    if (emission != 0)
                        changed |= track(state, present, blockId(state, pos, 2), pos, emission);
                }
                LoadedChunks.restoreUnload(chunk, unloading);
            }
        }
        state.blockIds.values().removeIf(id -> !present.contains(id));
        for (var it = state.sources.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            if (present.contains(entry.getKey()))
                continue;
            if (entry.getValue().pending != null)
                entry.getValue().pending.cancel(false);
            it.remove();
            changed = true;
        }
        var scheduled = new ArrayList<>(state.sources.values());
        for (Source source : scheduled)
            // Far lights still matter for gameplay light; promote one that has waited too long so a busy area
            // near players cannot starve it forever.
            source.near = nearPlayer(world, source.pos)
                || source.dirty && state.tick - source.dirtySince > MAX_FAR_WAIT_TICKS;
        scheduled.sort(SCHEDULE);
        int captures = 0, refreshes = 0;
        long deadline = System.nanoTime() + CAPTURE_BUDGET_NANOS;
        for (Source source : scheduled) {
            // Refresh stationary lights too: doors, fluids, filters and palette changes are sampled afresh.
            if (captures >= MAX_CAPTURES || System.nanoTime() >= deadline)
                break;
            if (!source.dirty && refreshes >= MAX_REFRESHES)
                break; // Sorted: only stationary refreshes remain.
            int interval = Math.max(1, options.updateIntervalTicks);
            if (source.pending != null || source.field != null
                && state.tick - source.sampled < (source.dirty ? interval : Math.max(10, interval)))
                continue;
            // Only the server thread submits jobs. Backpressure must defer an update, not
            // turn a still-valid light off through the generic sampling-failure path.
            if (WORKER.getQueue().remainingCapacity() == 0)
                break;
            try {
                if (source.dirty || !unchanged(state.sampler, world, source, rgb)) {
                    var snapshot = state.sampler.capture(world, source.pos, source.emission, rgb);
                    source.pendingSample = snapshot.sample();
                    source.pending = CompletableFuture.supplyAsync(
                        DynamicLightNetwork.hasReceiver(world, source.pos.getX(), source.pos.getZ())
                            ? snapshot::propagateForClients
                            : snapshot::propagate,
                        WORKER);
                }
            } catch (RuntimeException exception) {
                if (source.field != null) {
                    source.field = null;
                    source.revision = ++state.revision;
                    changed = true;
                }
                Pulsar.LOGGER.debug("Unable to sample a dynamic light source", exception);
            }
            if (source.dirty)
                CaptureWaits.record(state.tick - source.dirtySince);
            else
                refreshes++;
            source.sampled = state.tick;
            source.dirty = false;
            captures++;
        }
        if (changed)
            state.visible = state.sources.values().stream().map(source -> source.field).filter(Objects::nonNull)
                .toList();
        Map<Integer, DynamicLightNetwork.Publication> publications = new HashMap<>();
        state.sources.forEach((id, source) -> {
            if (source.field != null)
                publications.put(id, new DynamicLightNetwork.Publication(source.revision, source.field));
        });
        DynamicLightNetwork.publish(world, publications);
    }
    private static boolean trackEntity(State state, Set<Integer> present, World world,
        net.minecraft.entity.Entity entity,
        PulsarConfig.DynamicLights options, boolean rgb) {
        if (entity.isDead || entity.world != world || entity instanceof EntityPlayer
            || !DynamicLightEmitters.mayEmit(entity))
            return false;
        BlockPos pos = new BlockPos(entity.posX, entity.posY + entity.height * .5, entity.posZ);
        Chunk chunk = LoadedChunks.peek(world, pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null)
            return false; // EmptyChunk is a client-only placeholder, never a server chunk.
        boolean unloading = chunk.unloadQueued;
        int emission = DynamicLightEmitters.entity(world, entity, pos, rgb);
        int explosive = entity instanceof net.minecraft.entity.item.EntityTNTPrimed tnt
            ? DynamicLightEmitters.tntLevel(options.tntLightingQuality, tnt.getFuse())
            : entity instanceof CreeperFuse creeper
                ? DynamicLightEmitters.creeperLevel(options.creeperLightingQuality, creeper.pulsar$flashIntensity())
                : 0;
        if (explosive > 0)
            emission = DynamicLightField.merge(emission,
                DynamicLightEmitters.dimmed(DynamicLightGeometry.fireEmission(world, pos, rgb), explosive));
        LoadedChunks.restoreUnload(chunk, unloading);
        if (entity instanceof EntityXPOrb orb)
            pos = capturePos(state, orb, pos);
        return emission != 0 && track(state, present, entity.getEntityId(), pos, emission);
    }
    /** Where to capture the light of an orb in block pos: its last place, if the orb is still near it next tick. */
    private static BlockPos capturePos(State state, EntityXPOrb orb, BlockPos pos) {
        Source source = state.sources.get(orb.getEntityId());
        if (source == null || source.dirty || state.tick - source.sampled >= ORB_CAPTURE_TICKS)
            return pos;
        double x = orb.posX + orb.motionX, y = orb.posY + orb.height * .5 + orb.motionY, z = orb.posZ + orb.motionZ;
        return source.pos.distanceSqToCenter(x, y, z) < ORB_CAPTURE_REACH * ORB_CAPTURE_REACH ? source.pos : pos;
    }
    /** Whether the worker would only repeat the field of a light that stands still, as it nearly always would. */
    private static boolean unchanged(DynamicLightGeometry.Sampler sampler, World world, Source source, boolean rgb) {
        if (source.field == null)
            return false;
        long glance = sampler.glance(world, source.pos, source.emission, rgb);
        if (glance != 0 && glance == source.fieldGlance)
            return true;
        if (sampler.sample(world, source.pos, source.emission, rgb) != source.fieldSample)
            return false;
        source.fieldGlance = sampler.positional() ? 0 : glance;
        return true;
    }
    /** Block sources have no entity ID; give each position and kind a stable negative one. */
    private static int blockId(State state, BlockPos pos, int kind) {
        return state.blockIds.computeIfAbsent(new BlockKey(pos, kind), key -> state.nextBlockId--);
    }
    private record BlockKey(BlockPos pos, int kind) {
    }
    private static boolean nearPlayer(World world, BlockPos pos) {
        if (pos == null)
            return false;
        for (EntityPlayer player : world.playerEntities)
            if (player.getDistanceSq(pos) <= NEAR_PLAYER * NEAR_PLAYER)
                return true;
        return false;
    }
    private static boolean track(State state, Set<Integer> present, int id, BlockPos pos, int emission) {
        present.add(id);
        Source source = state.sources.computeIfAbsent(id, k -> {
            var created = new Source();
            created.dirtySince = state.tick;
            return created;
        });
        if (pos.equals(source.pos) && source.emission == emission)
            return false;
        if (!source.dirty)
            source.dirtySince = state.tick;
        boolean emissionChanged = source.emission != emission;
        // Only a teleport drops the field. A fast source merely outruns its field; turning that field off until
        // the replacement arrives made moving lights blink, and clients already clamp how far they drag it.
        boolean remove = source.pos != null && source.pos.distanceSq(pos) > 64;
        source.pos = pos;
        source.emission = emission;
        source.dirty = true;
        // Coalesce ordinary movement into the next job; preserve the visible field until
        // its replacement is ready. An emitting-to-emitting change replaces the publication
        // atomically; absent/extinguished sources are still removed immediately by tick().
        if (remove || emissionChanged) {
            if (source.pending != null)
                source.pending.cancel(false);
            source.pending = null;
        }
        if (source.field == null || !remove)
            return false;
        source.field = null;
        source.revision = ++state.revision;
        return true;
    }

}
