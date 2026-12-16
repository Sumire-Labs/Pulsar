/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.loadtest;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

import com.mojang.authlib.GameProfile;

import io.netty.channel.embedded.EmbeddedChannel;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerInteractionManager;
import net.minecraft.util.math.BlockPos;
import net.minecraft.item.Item;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.GameType;
import net.minecraft.world.EnumSkyBlock;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.registry.GameRegistry;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Headless dedicated-server load driver. Connects fake players through in-memory
 * channels, drives a fixed scenario and records server tick durations.
 * Does not reference Pulsar classes so the same driver measures a server without it.
 */
@Mod(modid = "pulsar_load_test", name = "Pulsar load test", version = "1", acceptableRemoteVersions = "*")
public final class LoadDriver {

    private static final String P = "pulsar.loadTest.";

    private final String scenario = System.getProperty(P + "scenario", "fly");
    private final int playerCount = Integer.getInteger(P + "players", 1);
    private final int warmupTicks = Integer.getInteger(P + "warmupTicks", 400);
    private final int measureTicks = Integer.getInteger(P + "measureTicks", 2400);
    private final double speed = Double.parseDouble(System.getProperty(P + "speed", "1.0"));
    private final int churnPerTick = Integer.getInteger(P + "churnPerTick", 256);
    private final String label = System.getProperty(P + "label", "run");
    private final Path out = Paths.get(System.getProperty(P + "out", "pulsar-load-result.json"));
    private final int machines = Integer.getInteger(P + "machines", 0);
    private final String machineDims = System.getProperty(P + "machineDims", "0");
    private final int forcedRadius = Integer.getInteger(P + "forcedRadius", 4);
    private final int crossDimLoads = Integer.getInteger(P + "crossDimLoads", 0);
    private final int crossDim = Integer.getInteger(P + "crossDim", -1);
    private final int togglePeriod = Integer.getInteger(P + "togglePeriod", 10);
    private EntityPlayerMP viewer;
    private int viewerTick;
    private boolean floorOn;
    private final int silentToggles = Integer.getInteger(P + "silentToggles", 0);
    private static final LoadMachine MACHINE = new LoadMachine();
    private record Placed(WorldServer world, BlockPos pos) {
    }
    private record Toggle(WorldServer world, BlockPos pos, int startTick) {
    }
    private final List<Placed> placed = new ArrayList<>();
    private final List<Toggle> toggles = new ArrayList<>();
    private final List<Integer> toggleLatencies = new ArrayList<>();
    private final Random toggleRandom = new Random(99L);
    private int crossCursor;
    private final int dynamicItems = Integer.getInteger(P + "dynamicItems", 200);
    private final int dynamicExplosives = Integer.getInteger(P + "dynamicExplosives", 40);
    private final List<net.minecraft.entity.Entity> dynamicEntities = new ArrayList<>();
    private static java.lang.reflect.Field timeSinceIgnited;

    private MinecraftServer server;
    private WorldServer world;
    private final List<EntityPlayerMP> players = new ArrayList<>();
    private final List<EmbeddedChannel> channels = new ArrayList<>();
    private final Random random = new Random(20261201L);
    private long[] durations;
    private int tick;
    private long tickStart;
    private long calibrationNanos, calibrationSink;
    private long chunkPackets;
    private long measuredChunkPackets;
    private long cpuServerStart;
    private long cpuPulsarStart;
    private long gcCountStart;
    private long gcTimeStart;
    private long wallStart;
    // Optional check after the run: incremental light must equal a full relight of the same blocks.
    private final boolean verifyLight = Boolean.getBoolean(P + "verifyLight");
    // Optional: how long after each tick ends the lighting queues take to run dry.
    private final boolean drainTimes = Boolean.getBoolean(P + "drainTimes");
    private long[] drainNanos;
    private int drainOverTick;
    private volatile long drainFrom;
    private volatile int drainIndex;
    private static final int VERIFY_SETTLE_TICKS = 100;
    private String pendingJson;
    private int verifyTick = -1, verifyX, verifyZ;
    private byte[] verifySky, verifyBlock;
    private long serverThreadId;
    private boolean done;

    public LoadDriver() {
        if (Boolean.getBoolean("pulsar.loadTest"))
            MinecraftForge.EVENT_BUS.register(new Object() {
                @SubscribeEvent
                public void blocks(RegistryEvent.Register<net.minecraft.block.Block> event) {
                    event.getRegistry().register(MACHINE);
                    GameRegistry.registerTileEntity(LoadMachine.Tile.class, new ResourceLocation("pulsar_load_test", "machine"));
                }
            });
    }

    @Mod.EventHandler
    public void preInit(net.minecraftforge.fml.common.event.FMLPreInitializationEvent event) {
        if (Boolean.getBoolean("pulsar.loadTest") && event.getSide().isClient() && "toggle".equals(this.scenario))
            MinecraftForge.EVENT_BUS.register(new ClientProbe());
        if (Boolean.getBoolean("pulsar.loadTest") && event.getSide().isClient() && "dig".equals(this.scenario))
            MinecraftForge.EVENT_BUS.register(new DigProbe());
    }

    @SubscribeEvent
    public void login(net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent event) {
        if ("toggle".equals(this.scenario) && event.player instanceof EntityPlayerMP player && !this.players.contains(player)) {
            ToggleFloor.place(player);
            this.viewer = player;
            this.viewerTick = this.tick;
        }
    }

    @Mod.EventHandler
    public void started(FMLServerStartedEvent event) {
        if (!Boolean.getBoolean("pulsar.loadTest"))
            return;
        this.server = FMLCommonHandler.instance().getMinecraftServerInstance();
        this.world = this.server.getWorld(0);
        this.durations = new long[this.measureTicks];
        BlockPos spawn = this.world.getSpawnPoint();
        // Churn places unsupported torches; their item drops would pile up and swamp the tick with entity physics.
        this.world.getGameRules().setOrCreateGameRule("doTileDrops", Boolean.toString(!"churn".equals(this.scenario)));
        this.setupWorlds(spawn);
        if ("toggle".equals(this.scenario))
            ToggleFloor.prepare(this.world);
        for (int i = 0; i < this.playerCount; i++)
            this.connect(i, spawn);
        MinecraftForge.EVENT_BUS.register(this);
        log("connected %d fake players, scenario=%s warmup=%d measure=%d speed=%.2f", this.playerCount, this.scenario,
            this.warmupTicks, this.measureTicks, this.speed);
    }

    private void setupWorlds(BlockPos spawn) {
        ForgeChunkManager.setForcedChunkLoadingCallback(this, (tickets, world) -> {});
        for (String token : this.machineDims.split(",")) {
            if (token.isBlank() || this.machines <= 0)
                continue;
            int dim = Integer.parseInt(token.trim());
            WorldServer target = this.server.getWorld(dim);
            int centreX = dim == 0 ? spawn.getX() >> 4 : 0, centreZ = dim == 0 ? spawn.getZ() >> 4 : 0;
            if (dim != 0)
                this.force(target, centreX, centreZ, this.forcedRadius);
            int radius = dim == 0 ? 7 : this.forcedRadius;
            Random placement = new Random(dim * 31L + 7);
            for (int i = 0; i < this.machines; i++) {
                int x = ((centreX - radius) << 4) + placement.nextInt((2 * radius + 1) << 4);
                int z = ((centreZ - radius) << 4) + placement.nextInt((2 * radius + 1) << 4);
                int y = 40 + placement.nextInt(60);
                BlockPos pos = new BlockPos(x, y, z);
                target.setBlockState(pos, MACHINE.getDefaultState(), 3);
                this.placed.add(new Placed(target, pos));
            }
            log("placed %d machines in dimension %d", this.machines, dim);
        }
        if (this.crossDimLoads > 0)
            this.force(this.server.getWorld(this.crossDim), 0, 0, 1);
    }

    private void force(WorldServer world, int centreX, int centreZ, int radius) {
        ForgeChunkManager.Ticket ticket = null;
        int used = 0;
        for (int x = centreX - radius; x <= centreX + radius; x++)
            for (int z = centreZ - radius; z <= centreZ + radius; z++) {
                if (ticket == null || used == ticket.getChunkListDepth()) {
                    ticket = ForgeChunkManager.requestTicket(this, world, ForgeChunkManager.Type.NORMAL);
                    used = 0;
                }
                ForgeChunkManager.forceChunk(ticket, new ChunkPos(x, z));
                used++;
            }
    }

    private void connect(int index, BlockPos spawn) {
        GameProfile profile = new GameProfile(UUID.nameUUIDFromBytes(("pulsar-load-" + index).getBytes(StandardCharsets.UTF_8)),
            "PulsarLoad" + index);
        EntityPlayerMP player = new EntityPlayerMP(this.server, this.world, profile, new PlayerInteractionManager(this.world));
        NetworkManager manager = new NetworkManager(EnumPacketDirection.CLIENTBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(manager);
        manager.setConnectionState(EnumConnectionState.PLAY);
        player.connection = new NetHandlerPlayServer(this.server, manager, player);
        player.setLocationAndAngles(spawn.getX() + 0.5 + index * 64, 120, spawn.getZ() + 0.5, 0, 0);
        this.server.getPlayerList().playerLoggedIn(player);
        player.setGameType(GameType.SPECTATOR);
        this.players.add(player);
        this.channels.add(channel);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void tickStart(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || this.done)
            return;
        if (this.tick == this.warmupTicks)
            this.beginMeasure();
        // Time the scenario's own work too: vanilla relights synchronously inside setBlockState,
        // so starting the clock after drive() hid most of the churn cost without Pulsar.
        this.tickStart = System.nanoTime();
        this.drive();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && this.verifyTick >= 0)
            this.verify();
        if (event.phase != TickEvent.Phase.END || this.done)
            return;
        long elapsed = System.nanoTime() - this.tickStart;
        this.drain();
        int index = this.tick - this.warmupTicks;
        // A fixed amount of work per tick, timed outside the tick: how fast this machine ran
        // a known load during this run, so CPU times of different runs can be compared.
        long calibrationStart = System.nanoTime();
        long x = 88172645463325252L;
        for (int i = 0; i < 200_000; i++) {
            x ^= x << 13;
            x ^= x >>> 7;
            x ^= x << 17;
        }
        this.calibrationSink += x;
        if (index >= 0 && index < this.measureTicks)
            this.calibrationNanos += System.nanoTime() - calibrationStart;
        if (index >= 0 && index < this.measureTicks)
            this.trackToggles(index);
        if (index >= 0 && index < this.measureTicks)
            this.durations[index] = elapsed;
        this.tick++;
        if (this.tick % 200 == 0)
            log("tick %d last=%.2fms chunks=%d", this.tick, elapsed / 1e6, this.chunkPackets);
        if (index == this.measureTicks - 1)
            this.finish();
    }

    private void drive() {
        if (this.crossDimLoads > 0 && this.tick >= this.warmupTicks / 2) {
            // Mods touching chunks in a dimension without players: vanilla unloads them next tick.
            WorldServer other = this.server.getWorld(this.crossDim);
            for (int i = 0; i < this.crossDimLoads; i++) {
                int slot = this.crossCursor++ % 256;
                other.getChunkProvider().provideChunk(40 + (slot & 15), 40 + (slot >> 4));
            }
        }
        switch (this.scenario) {
            case "fly" -> {
                if (this.tick < this.warmupTicks)
                    return;
                for (int i = 0; i < this.players.size(); i++) {
                    EntityPlayerMP player = this.players.get(i);
                    // Each player flies along its own straight line into fresh terrain.
                    double angle = i * (Math.PI * 2 / Math.max(1, this.players.size()));
                    this.move(player, player.posX + Math.cos(angle) * this.speed, player.posZ + Math.sin(angle) * this.speed);
                }
            }
            case "churn" -> {
                if (this.tick < this.warmupTicks / 2)
                    return;
                EntityPlayerMP player = this.players.get(0);
                int baseX = (int) player.posX, baseZ = (int) player.posZ;
                for (int i = 0; i < this.churnPerTick; i++) {
                    int x = baseX + this.random.nextInt(96) - 48;
                    int z = baseZ + this.random.nextInt(96) - 48;
                    int y = 60 + this.random.nextInt(40);
                    int pick = this.random.nextInt(4);
                    IBlockState state = pick == 0 ? Blocks.GLOWSTONE.getDefaultState()
                        : pick == 1 ? Blocks.STONE.getDefaultState()
                        : pick == 2 ? Blocks.TORCH.getDefaultState() : Blocks.AIR.getDefaultState();
                    this.world.setBlockState(new BlockPos(x, y, z), state, 3);
                }
            }
            case "toggle" -> {
                // Start once the watching client has received the area.
                if (this.viewer != null && this.tick - this.viewerTick > 100 && (this.tick - this.viewerTick) % this.togglePeriod == 0) {
                    this.floorOn = !this.floorOn;
                    ToggleFloor.set(this.world, this.floorOn);
                }
            }
            case "dynamic" -> this.driveDynamic();
            default -> {
                // idle: players stay at spawn.
            }
        }
    }

    /**
     * Moving light sources around the first player: dropped glowstone and torches that keep bouncing, primed TNT
     * whose fuse cycles without exploding, and creepers that keep swelling without exploding.
     */
    private void driveDynamic() {
        if (this.tick < this.warmupTicks / 2)
            return;
        EntityPlayerMP player = this.players.get(0);
        if (this.dynamicEntities.isEmpty()) {
            for (int i = 0; i < this.dynamicItems; i++) {
                BlockPos pos = this.surface(player, 32);
                var item = new net.minecraft.entity.item.EntityItem(this.world, pos.getX() + .5, pos.getY() + 1, pos.getZ() + .5,
                    new net.minecraft.item.ItemStack(i % 2 == 0 ? Blocks.GLOWSTONE : Blocks.TORCH));
                item.setInfinitePickupDelay();
                item.setNoDespawn();
                this.world.spawnEntity(item);
                this.dynamicEntities.add(item);
            }
            for (int i = 0; i < this.dynamicExplosives; i++) {
                BlockPos pos = this.surface(player, 32);
                net.minecraft.entity.Entity entity = i % 2 == 0
                    ? new net.minecraft.entity.item.EntityTNTPrimed(this.world, pos.getX() + .5, pos.getY() + 1, pos.getZ() + .5, null)
                    : new net.minecraft.entity.monster.EntityCreeper(this.world);
                entity.setPosition(pos.getX() + .5, pos.getY() + 1, pos.getZ() + .5);
                if (entity instanceof net.minecraft.entity.EntityLiving living)
                    living.enablePersistence();
                this.world.spawnEntity(entity);
                this.dynamicEntities.add(entity);
            }
            log("spawned %d dynamic light items and %d explosives", this.dynamicItems, this.dynamicExplosives);
        }
        for (net.minecraft.entity.Entity entity : this.dynamicEntities) {
            if (entity instanceof net.minecraft.entity.item.EntityTNTPrimed tnt) {
                tnt.setFuse(2 + this.tick % 78);
            } else if (entity instanceof net.minecraft.entity.monster.EntityCreeper creeper) {
                creeper.setCreeperState(1);
                setTimeSinceIgnited(creeper, this.tick % 28);
            } else if (entity instanceof net.minecraft.entity.item.EntityItem item) {
                item.setAgeToCreativeDespawnTime();
                if ((this.tick + item.getEntityId()) % 20 == 0) {
                    item.motionX = (this.random.nextDouble() - .5) * .6;
                    item.motionY = .4;
                    item.motionZ = (this.random.nextDouble() - .5) * .6;
                }
            }
        }
    }

    private BlockPos surface(EntityPlayerMP player, int radius) {
        int x = (int) player.posX + this.random.nextInt(2 * radius + 1) - radius;
        int z = (int) player.posZ + this.random.nextInt(2 * radius + 1) - radius;
        return this.world.getHeight(new BlockPos(x, 0, z));
    }

    private static void setTimeSinceIgnited(net.minecraft.entity.monster.EntityCreeper creeper, int value) {
        try {
            if (timeSinceIgnited == null) {
                // SRG name, so the reobfuscated driver also works in a modpack.
                timeSinceIgnited = net.minecraftforge.fml.common.ObfuscationReflectionHelper.findField(
                    net.minecraft.entity.monster.EntityCreeper.class, "field_70833_d");
            }
            timeSinceIgnited.setInt(creeper, value);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Silently turns machines on (no light notification) and records when their light appears. */
    private void trackToggles(int index) {
        for (int i = this.toggles.size() - 1; i >= 0; i--) {
            Toggle toggle = this.toggles.get(i);
            if (toggle.world.getLightFor(EnumSkyBlock.BLOCK, toggle.pos) >= 13) {
                this.toggleLatencies.add(this.tick - toggle.startTick);
                this.toggles.remove(i);
            }
        }
        if (this.silentToggles <= 0 || index % 100 != 50 || index > this.measureTicks - 400)
            return;
        int started = 0;
        for (int attempt = 0; attempt < this.silentToggles * 20 && started < this.silentToggles; attempt++) {
            Placed machine = this.placed.get(this.toggleRandom.nextInt(this.placed.size()));
            if (machine.world.getTileEntity(machine.pos) instanceof LoadMachine.Tile tile && !tile.active) {
                tile.active = true;
                this.toggles.add(new Toggle(machine.world, machine.pos, this.tick));
                started++;
            }
        }
    }

    private int countUnlit() {
        int unlit = 0;
        for (Placed machine : this.placed)
            if (machine.world.getTileEntity(machine.pos) instanceof LoadMachine.Tile tile && tile.active
                && machine.world.getLightFor(EnumSkyBlock.BLOCK, machine.pos) < 13)
                unlit++;
        return unlit;
    }

    private void move(EntityPlayerMP player, double x, double z) {
        player.setLocationAndAngles(x, 120, z, player.rotationYaw, 0);
        player.getServerWorld().getPlayerChunkMap().updateMovingPlayer(player);
    }

    private void drain() {
        for (EmbeddedChannel channel : this.channels) {
            Object message;
            while ((message = channel.readOutbound()) != null) {
                if (message instanceof SPacketChunkData) {
                    this.chunkPackets++;
                    if (this.tick >= this.warmupTicks)
                        this.measuredChunkPackets++;
                }
            }
        }
    }

    /** Pulsar's dynamic light capture waits, by reflection so the driver still runs without Pulsar. */
    private static long[] captureWaits(boolean reset) {
        try {
            Class<?> waits = Class.forName("com.sumirelabs.pulsar.dynamic.CaptureWaits");
            if (reset) {
                waits.getMethod("reset").invoke(null);
                return null;
            }
            return (long[]) waits.getMethod("summary").invoke(null);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }

    /** After Pulsar hands the tick's block changes to its workers at the overworld's tick end. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void worldTickEnd(TickEvent.WorldTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.world == this.world && !this.done)
            this.markDrainStart(this.tick - this.warmupTicks);
    }

    private void markDrainStart(int index) {
        if (!this.drainTimes || index < 0 || index >= this.measureTicks)
            return;
        if (this.drainNanos == null) {
            this.drainNanos = new long[this.measureTicks];
            this.startDrainSampler();
        }
        long now = System.nanoTime(), from = this.drainFrom;
        if (from != 0L) {
            // The previous tick's light was still running when this tick ended.
            this.drainNanos[this.drainIndex] = now - from;
            this.drainOverTick++;
        }
        this.drainIndex = index;
        this.drainFrom = now;
    }

    private void startDrainSampler() {
        List<Object> queues = new ArrayList<>();
        java.lang.reflect.Method hasWork;
        try {
            Object manager = this.world.getClass().getMethod("pulsar$getLightManager").invoke(this.world);
            for (String name : new String[] { "skyQueue", "blockQueue" }) {
                var field = manager.getClass().getDeclaredField(name);
                field.setAccessible(true);
                if (field.get(manager) != null)
                    queues.add(field.get(manager));
            }
            hasWork = Class.forName("com.sumirelabs.pulsar.light.LightQueue").getMethod("hasWork");
        } catch (ReflectiveOperationException | LinkageError absent) {
            return;
        }
        Thread sampler = new Thread(() -> {
            try {
                while (!this.done) {
                    long from = this.drainFrom;
                    boolean busy = from == 0L;
                    for (int i = 0; !busy && i < queues.size(); i++)
                        busy = (boolean) hasWork.invoke(queues.get(i));
                    if (!busy && this.drainFrom == from) {
                        this.drainNanos[this.drainIndex] = System.nanoTime() - from;
                        this.drainFrom = 0L;
                    }
                    // Poll about every 20 microseconds without holding the queue monitors for long.
                    for (long until = System.nanoTime() + 20_000L; System.nanoTime() < until;)
                        Thread.onSpinWait();
                }
            } catch (ReflectiveOperationException failure) {
                log("drain sampler stopped: %s", failure);
            }
        }, "PulsarLoad-DrainSampler");
        sampler.setDaemon(true);
        sampler.start();
    }

    /** Pulsar's accepted lighting work, by reflection for the same reason. */
    private static long[] lightWork(boolean reset) {
        try {
            Class<?> work = Class.forName("com.sumirelabs.pulsar.light.LightWork");
            if (reset) {
                work.getMethod("time", boolean.class).invoke(null, true);
                work.getMethod("reset").invoke(null);
                return null;
            }
            return (long[]) work.getMethod("summary").invoke(null);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }

    private void beginMeasure() {
        captureWaits(true);
        lightWork(true);
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        this.serverThreadId = Thread.currentThread().getId();
        this.cpuServerStart = threads.getThreadCpuTime(this.serverThreadId);
        this.cpuPulsarStart = pulsarCpu(threads);
        long[] gc = gc();
        this.gcCountStart = gc[0];
        this.gcTimeStart = gc[1];
        this.wallStart = System.nanoTime();
        log("measurement started at tick %d", this.tick);
    }

    private void finish() {
        this.done = true;
        long wall = System.nanoTime() - this.wallStart;
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long serverCpu = threads.getThreadCpuTime(this.serverThreadId) - this.cpuServerStart;
        long pulsarCpu = pulsarCpu(threads) - this.cpuPulsarStart;
        long[] gc = gc();
        long[] sorted = this.durations.clone();
        Arrays.sort(sorted);
        double mean = Arrays.stream(sorted).average().orElse(0) / 1e6;
        int[] latencies = this.toggleLatencies.stream().mapToInt(Integer::intValue).sorted().toArray();
        String toggleJson = String.format(Locale.ROOT,
            ",\"machines\":%d,\"unlitActiveMachines\":%d,\"toggles\":%d,\"togglesUndetected\":%d,\"toggleP50Ticks\":%d,\"toggleMaxTicks\":%d",
            this.placed.size(), this.countUnlit(), latencies.length + this.toggles.size(), this.toggles.size(),
            latencies.length == 0 ? -1 : latencies[latencies.length / 2], latencies.length == 0 ? -1 : latencies[latencies.length - 1]);
        String json = String.format(Locale.ROOT,
            "{\"label\":\"%s\",\"scenario\":\"%s\",\"players\":%d,\"ticks\":%d,\"meanMs\":%.3f,\"p50Ms\":%.3f,\"p95Ms\":%.3f,"
                + "\"p99Ms\":%.3f,\"maxMs\":%.3f,\"wallS\":%.3f,\"effectiveTps\":%.2f,\"serverCpuS\":%.3f,\"pulsarWorkerCpuS\":%.3f,"
                + "\"gcCount\":%d,\"gcMs\":%d,\"chunkPackets\":%d,\"loadedChunks\":%d}",
            this.label, this.scenario, this.playerCount, sorted.length, mean, pct(sorted, 0.50), pct(sorted, 0.95), pct(sorted, 0.99),
            sorted[sorted.length - 1] / 1e6, wall / 1e9, sorted.length / (wall / 1e9), serverCpu / 1e9, pulsarCpu / 1e9,
            gc[0] - this.gcCountStart, gc[1] - this.gcTimeStart, this.measuredChunkPackets,
            this.world.getChunkProvider().getLoadedChunkCount());
        long[] waits = captureWaits(false);
        String waitJson = waits == null ? "" : String.format(Locale.ROOT,
            ",\"dynamicCaptures\":%d,\"dynamicWaitP50Ticks\":%d,\"dynamicWaitP95Ticks\":%d,\"dynamicWaitP99Ticks\":%d,\"dynamicWaitMaxTicks\":%d",
            waits[0], waits[1], waits[2], waits[3], waits[4]);
        long[] work = lightWork(false);
        long tasks = work == null ? 0 : work[0] + work[1], positions = work == null ? 0 : work[2] + work[3];
        String workJson = work == null ? "" : String.format(Locale.ROOT,
            ",\"skyTasks\":%d,\"blockTasks\":%d,\"skyPositions\":%d,\"blockPositions\":%d,\"initialLights\":%d,"
                + "\"edgeSections\":%d,\"workerUsPerTask\":%.2f,\"workerUsPerPosition\":%.2f,\"workerBusyS\":%.3f,\"busyUsPerPosition\":%.2f",
            work[0], work[1], work[2], work[3], work[4], work[5],
            tasks == 0 ? 0 : pulsarCpu / 1e3 / tasks, positions == 0 ? 0 : pulsarCpu / 1e3 / positions,
            work[6] / 1e9, positions == 0 ? 0 : work[6] / 1e3 / positions);
        String drainJson = "";
        if (this.drainNanos != null) {
            long[] drains = this.drainNanos.clone();
            Arrays.sort(drains);
            drainJson = String.format(Locale.ROOT, ",\"drainP50Ms\":%.3f,\"drainP95Ms\":%.3f,\"drainP99Ms\":%.3f,\"drainMaxMs\":%.3f,\"drainOverTick\":%d",
                pct(drains, 0.50), pct(drains, 0.95), pct(drains, 0.99), drains[drains.length - 1] / 1e6, this.drainOverTick);
        }
        json = json.substring(0, json.length() - 1) + toggleJson + waitJson + workJson + drainJson
            + String.format(Locale.ROOT, ",\"calibrationMs\":%.2f}", this.calibrationNanos / 1e6);
        if (this.verifyLight && this.verifyTick < 0 && this.pendingJson == null) {
            // Stop driving, let the queues drain, then compare against a full relight.
            this.pendingJson = json;
            this.verifyTick = 0;
            this.verifyX = (int) this.players.get(0).posX;
            this.verifyZ = (int) this.players.get(0).posZ;
            return;
        }
        this.report(json);
    }

    private static final int VERIFY_HALF = 64, VERIFY_MIN_Y = 40, VERIFY_MAX_Y = 120;

    private byte[] captureLight(EnumSkyBlock type) {
        int side = VERIFY_HALF * 2, height = VERIFY_MAX_Y - VERIFY_MIN_Y;
        byte[] light = new byte[side * side * height];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int i = 0;
        for (int x = 0; x < side; x++)
            for (int z = 0; z < side; z++)
                for (int y = 0; y < height; y++)
                    light[i++] = (byte) this.world.getLightFor(type,
                        pos.setPos(this.verifyX - VERIFY_HALF + x, VERIFY_MIN_Y + y, this.verifyZ - VERIFY_HALF + z));
        return light;
    }

    private static int mismatches(byte[] a, byte[] b) {
        int count = 0;
        for (int i = 0; i < a.length; i++)
            if (a[i] != b[i])
                count++;
        return count;
    }

    /** Pulsar has no queued light work, by reflection so the driver still runs without Pulsar. */
    private boolean lightIdle() {
        try {
            Object manager = this.world.getClass().getMethod("pulsar$getLightManager").invoke(this.world);
            return manager == null || !(boolean) manager.getClass().getMethod("hasUpdates").invoke(manager);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return true;
        }
    }

    /**
     * Checks a captured volume against the blocks alone: cells brighter than any neighbour, the sky or their
     * own emission can explain (stale), and cells darker than a neighbour should have made them (missed).
     */
    private void audit(String name, byte[] light, boolean sky) {
        int side = VERIFY_HALF * 2, height = VERIFY_MAX_Y - VERIFY_MIN_Y, stale = 0, missed = 0;
        byte[] opacity = new byte[light.length], own = new byte[light.length];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < light.length; i++) {
            int x = this.verifyX - VERIFY_HALF + i / (side * height), y = VERIFY_MIN_Y + i % height,
                z = this.verifyZ - VERIFY_HALF + i / height % side;
            IBlockState state = this.world.getBlockState(pos.setPos(x, y, z));
            opacity[i] = (byte) Math.min(15, Math.max(1, state.getLightOpacity(this.world, pos)));
            own[i] = (byte) (sky ? (this.world.canSeeSky(pos) ? 15 : 0) : state.getLightValue(this.world, pos));
        }
        int[] steps = { 1, -1, height, -height, side * height, -side * height };
        StringBuilder examples = new StringBuilder();
        for (int i = 0; i < light.length; i++) {
            int y = i % height, z = i / height % side, x = i / (side * height);
            if (y == 0 || y == height - 1 || z == 0 || z == side - 1 || x == 0 || x == side - 1)
                continue;
            int best = 0;
            for (int step : steps)
                best = Math.max(best, light[i + step]);
            int expected = Math.max(own[i], best - opacity[i]);
            if (light[i] == expected)
                continue;
            if (light[i] > expected)
                stale++;
            else
                missed++;
            if (stale + missed <= 10)
                examples.append(String.format(" (%d,%d,%d %s light=%d expected=%d own=%d)", this.verifyX - VERIFY_HALF + x,
                    VERIFY_MIN_Y + y, this.verifyZ - VERIFY_HALF + z,
                    this.world.getBlockState(pos.setPos(this.verifyX - VERIFY_HALF + x, VERIFY_MIN_Y + y,
                        this.verifyZ - VERIFY_HALF + z)).getBlock().getRegistryName().getPath(), light[i], expected, own[i]));
        }
        log("light audit %s stale=%d missed=%d%s", name, stale, missed, examples);
    }

    private String chunkKind(int cx, int cz) {
        try {
            Object chunk = this.world.getChunk(cx, cz);
            return chunk.getClass().getMethod("pulsar$getRgbSkyStorage").invoke(chunk) != null ? "colored" : "white";
        } catch (ReflectiveOperationException | LinkageError absent) {
            return "?";
        }
    }

    private void relightCheckedArea() {
        int minC = (this.verifyX - VERIFY_HALF >> 4) - 1, maxC = (this.verifyX + VERIFY_HALF >> 4) + 1;
        int minZ = (this.verifyZ - VERIFY_HALF >> 4) - 1, maxZ = (this.verifyZ + VERIFY_HALF >> 4) + 1;
        for (int cx = minC; cx <= maxC; cx++)
            for (int cz = minZ; cz <= maxZ; cz++)
                this.server.getCommandManager().executeCommand(this.server, "pulsar relight " + cx + " " + cz);
    }

    /** {different, brighter before the relight, darker before the relight}; logs a few positions. */
    private int[] compare(String name, byte[] before, byte[] after) {
        int side = VERIFY_HALF * 2, height = VERIFY_MAX_Y - VERIFY_MIN_Y, brighter = 0, darker = 0;
        StringBuilder dump = new StringBuilder("lane,x,y,z,incremental,relit,block,opacity,height\n");
        java.util.TreeMap<String, Integer> byChunk = new java.util.TreeMap<>(), byDiff = new java.util.TreeMap<>(), byBlock = new java.util.TreeMap<>(), byY = new java.util.TreeMap<>();
        for (int i = 0; i < before.length; i++) {
            if (before[i] == after[i])
                continue;
            if (before[i] > after[i])
                brighter++;
            else
                darker++;
            {
                int bx = this.verifyX - VERIFY_HALF + i / (side * height), by = VERIFY_MIN_Y + i % height, bz = this.verifyZ - VERIFY_HALF + i / height % side;
                BlockPos p = new BlockPos(bx, by, bz);
                byChunk.merge(String.format("%3d,%3d %s", bx >> 4, bz >> 4, this.chunkKind(bx >> 4, bz >> 4)), 1, Integer::sum);
                byDiff.merge(String.format("%2d->%2d", before[i], after[i]), 1, Integer::sum);
                byBlock.merge(String.valueOf(this.world.getBlockState(p).getBlock().getRegistryName()), 1, Integer::sum);
                byY.merge(String.format("%3d", by >> 3 << 3), 1, Integer::sum);
                IBlockState st = this.world.getBlockState(p);
                dump.append(name).append(',').append(bx).append(',').append(by).append(',').append(bz).append(',')
                    .append(before[i]).append(',').append(after[i]).append(',').append(st.getBlock().getRegistryName())
                    .append(',').append(st.getLightOpacity(this.world, p)).append(',')
                    .append(this.world.getHeight(bx, bz)).append('\n');
            }
            if (brighter + darker <= 6) {
                BlockPos pos = new BlockPos(this.verifyX - VERIFY_HALF + i / (side * height),
                    VERIFY_MIN_Y + i % height, this.verifyZ - VERIFY_HALF + i / height % side);
                log("light check %s: %s incremental=%d relit=%d block=%s below=%s", name, pos, before[i], after[i],
                    this.world.getBlockState(pos).getBlock().getRegistryName(),
                    this.world.getBlockState(pos.down()).getBlock().getRegistryName());
            }
        }
        try {
            Files.writeString(this.out.resolveSibling("pulsar-light-mismatch-" + this.label + "-" + name + ".csv"), dump,
                StandardCharsets.UTF_8);
        } catch (IOException e) {
            log("mismatch dump failed: %s", e);
        }
        log("light check %s player=%d,%d", name, this.verifyX, this.verifyZ);
        log("light check %s byChunk=%s", name, byChunk);
        log("light check %s byDiff=%s", name, byDiff);
        log("light check %s byBlock=%s", name, byBlock);
        log("light check %s byY=%s", name, byY);
        return new int[] { brighter + darker, brighter, darker };
    }

    private int verifyPhase, verifyIdle;
    private byte[] verifySky2, verifyBlock2;

    private void verify() {
        int at = this.verifyTick++;
        this.verifyIdle = this.lightIdle() ? this.verifyIdle + 1 : 0;
        // Capture only once the queues have stayed empty; give up waiting after a long backlog.
        if (at < VERIFY_SETTLE_TICKS || this.verifyIdle < 60 && at < 4000)
            return;
        log("light check: phase %d settled after %d ticks (idle %d)", this.verifyPhase, at, this.verifyIdle);
        byte[] sky = this.captureLight(EnumSkyBlock.SKY), block = this.captureLight(EnumSkyBlock.BLOCK);
        this.verifyTick = 0;
        this.verifyIdle = 0;
        switch (this.verifyPhase++) {
            case 0 -> {
                this.verifySky = sky;
                this.verifyBlock = block;
                this.relightCheckedArea();
            }
            case 1 -> {
                // A second relight shows how much two full relights differ from each other.
                this.verifySky2 = sky;
                this.verifyBlock2 = block;
                this.relightCheckedArea();
            }
            default -> {
                this.audit("sky incremental", this.verifySky, true);
                this.audit("sky relit", this.verifySky2, true);
                this.audit("block incremental", this.verifyBlock, false);
                this.audit("block relit", this.verifyBlock2, false);
                int[] s = this.compare("sky", this.verifySky, this.verifySky2);
                int[] b = this.compare("block", this.verifyBlock, this.verifyBlock2);
                String json = this.pendingJson.substring(0, this.pendingJson.length() - 1) + String.format(Locale.ROOT,
                    ",\"lightCheckCells\":%d,\"skyMismatches\":%d,\"skyBrighter\":%d,\"skyDarker\":%d,"
                        + "\"blockMismatches\":%d,\"blockBrighter\":%d,\"blockDarker\":%d,"
                        + "\"skyRelightNoise\":%d,\"blockRelightNoise\":%d}",
                    sky.length, s[0], s[1], s[2], b[0], b[1], b[2],
                    mismatches(this.verifySky2, sky), mismatches(this.verifyBlock2, block));
                this.verifyTick = -1;
                this.report(json);
            }
        }
    }

    private void report(String json) {
        log("RESULT %s", json);
        try {
            Files.writeString(this.out, json + System.lineSeparator(), StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            log("could not write %s: %s", this.out, e);
        }
        if (!Boolean.getBoolean(P + "keepRunning"))
            this.server.initiateShutdown();
    }

    private static double pct(long[] sorted, double p) {
        return sorted[Math.min(sorted.length - 1, (int) Math.floor(p * sorted.length))] / 1e6;
    }

    private static long pulsarCpu(ThreadMXBean threads) {
        long total = 0;
        for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info != null && info.getThreadName().startsWith("Pulsar")) {
                long cpu = threads.getThreadCpuTime(info.getThreadId());
                if (cpu > 0)
                    total += cpu;
            }
        }
        return total;
    }

    private static long[] gc() {
        long count = 0, time = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            count += Math.max(0, bean.getCollectionCount());
            time += Math.max(0, bean.getCollectionTime());
        }
        return new long[] { count, time };
    }

    private static void log(String format, Object... args) {
        System.out.println("[PulsarLoad] " + String.format(Locale.ROOT, format, args));
    }

}
