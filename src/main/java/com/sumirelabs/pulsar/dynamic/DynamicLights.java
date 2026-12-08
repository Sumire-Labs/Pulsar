package com.sumirelabs.pulsar.dynamic;

import java.util.*;
import java.util.concurrent.*;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.rgb.RgbSettings;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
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
        new ArrayBlockingQueue<>(32), r -> {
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
        boolean player;
        CompletableFuture<DynamicLightField> pending;
        DynamicLightField field;

    }
    /**
     * Capture order. Only two captures run per tick, so a plain oldest-first rotation made every source wait its turn
     * behind the stationary refreshes of all the others: with a few dozen dropped items loaded anywhere in the world, a
     * player's held torch was re-captured about once a second and blinked when flying. Moved sources go first, players
     * before other moved sources; stationary refreshes share what remains, oldest first.
     */
    static final Comparator<Source> SCHEDULE = Comparator.<Source>comparingInt(source -> source.dirty ? 0 : 1)
        .thenComparingInt(source -> source.player ? 0 : 1).thenComparingLong(source -> source.sampled);
    private static final class State {

        final Map<Integer, Source> sources = new LinkedHashMap<>();
        volatile List<DynamicLightField> visible = List.of();
        final Map<BlockKey, Integer> blockIds = new HashMap<>();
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
        if (options.entityLightSources) {
            for (var entity : world.loadedEntityList)
                changed |= trackEntity(state, present, world, entity, options, rgb);
            // Lightning lives only in the weather list.
            for (var entity : world.weatherEffects)
                changed |= trackEntity(state, present, world, entity, options, rgb);
        }
        if (options.blockEntityLightSources) {
            for (var tile : world.loadedTileEntityList) {
                if (tile.isInvalid())
                    continue;
                if (tile instanceof net.minecraft.tileentity.TileEntityPiston piston) {
                    BlockPos pos = tile.getPos();
                    int emission;
                    try {
                        emission = DynamicLightGeometry.stateEmission(world, pos, piston.getPistonState(), rgb);
                    } catch (RuntimeException unsupported) {
                        continue; // A contextual mod block may require its own block entity at this position.
                    }
                    if (emission != 0)
                        changed |= track(state, present, blockId(state, pos, 0), pos, emission);
                } else if (tile instanceof net.minecraft.tileentity.TileEntityBeacon beacon) {
                    for (var light : DynamicLightEmitters.beam(world, beacon, rgb))
                        changed |= track(state, present, blockId(state, light.pos(), 1), light.pos(), light.emission());
                } else if (DynamicLightEmitters.mayEmit(tile)) {
                    BlockPos pos = DynamicLightEmitters.blockEntityPos(world, tile);
                    int emission = DynamicLightEmitters.blockEntity(world, tile, pos, rgb);
                    if (emission != 0)
                        changed |= track(state, present, blockId(state, pos, 2), pos, emission);
                }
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
        scheduled.sort(SCHEDULE);
        int captures = 0;
        long deadline = System.nanoTime() + 2_000_000L;
        for (Source source : scheduled) {
            // Refresh stationary lights too: doors, fluids, filters and palette changes are sampled afresh.
            if (captures >= 2 || System.nanoTime() >= deadline)
                break;
            int interval = Math.max(1, options.updateIntervalTicks);
            if (source.pending != null || source.field != null
                && state.tick - source.sampled < (source.dirty ? interval : Math.max(10, interval)))
                continue;
            // Only the server thread submits jobs. Backpressure must defer an update, not
            // turn a still-valid light off through the generic sampling-failure path.
            if (WORKER.getQueue().remainingCapacity() == 0)
                break;
            try {
                var snapshot = DynamicLightGeometry.capture(world, source.pos, source.emission,
                    RgbMixinSelection.rgbEnabled());
                source.pending = CompletableFuture.supplyAsync(snapshot::propagate, WORKER);
            } catch (RuntimeException exception) {
                if (source.field != null) {
                    source.field = null;
                    source.revision = ++state.revision;
                    changed = true;
                }
                Pulsar.LOGGER.debug("Unable to sample a dynamic light source", exception);
            }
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
        if (entity.isDead || entity.world != world || entity instanceof EntityPlayer)
            return false;
        BlockPos pos = new BlockPos(entity.posX, entity.posY + entity.height * .5, entity.posZ);
        if (world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) == null)
            return false; // EmptyChunk is a client-only placeholder, never a server chunk.
        int emission = DynamicLightEmitters.entity(world, entity, pos, rgb);
        boolean flash = entity instanceof net.minecraft.entity.item.EntityTNTPrimed
            && flashes(entity.ticksExisted, options.tntFlashIntervalTicks)
            || entity instanceof net.minecraft.entity.monster.EntityCreeper creeper
                && (creeper.getCreeperState() > 0 || creeper.hasIgnited())
                && flashes(entity.ticksExisted, options.creeperFlashIntervalTicks);
        if (flash)
            emission = DynamicLightField.merge(emission, DynamicLightGeometry.fireEmission(world, pos, rgb));
        return emission != 0 && track(state, present, entity.getEntityId(), pos, emission);
    }
    /** Block sources have no entity ID; give each position and kind a stable negative one. */
    private static int blockId(State state, BlockPos pos, int kind) {
        return state.blockIds.computeIfAbsent(new BlockKey(pos, kind), key -> state.nextBlockId--);
    }
    private record BlockKey(BlockPos pos, int kind) {
    }
    private static boolean flashes(int age, int interval) {
        return interval > 0 && age % interval < (interval + 1) / 2;
    }
    private static boolean track(State state, Set<Integer> present, int id, BlockPos pos, int emission) {
        present.add(id);
        Source source = state.sources.computeIfAbsent(id, k -> new Source());
        if (pos.equals(source.pos) && source.emission == emission)
            return false;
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
