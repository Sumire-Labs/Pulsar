package com.sumirelabs.pulsar.dynamic;

import java.util.*;

import com.sumirelabs.pulsar.api.*;
import com.sumirelabs.pulsar.light.engine.FaceOcclusion;

import net.minecraft.block.BlockSlab;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.chunk.ChunkCompileTaskGenerator;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.*;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

/** Real transformed Minecraft queries, held-item states and world-thread snapshots; no window. */
public final class DynamicLightProbe {

    private static final BlockPos POS = new BlockPos(8, 72, 8);
    public static class ProbeWorld extends WorldServer {

        Provider chunks;
        int renderUpdates;
        net.minecraft.client.renderer.chunk.RenderChunk markedChunk;
        @Override
        public net.minecraft.entity.Entity getEntityByID(int id) {
            return null;
        }
        ProbeWorld() {
            super(null, null, null, 0, null);
        }
        @Override
        public ChunkProviderServer getChunkProvider() {
            return chunks;
        }
        @Override
        public Chunk getChunk(int x, int z) {
            return chunks.getLoadedChunk(x, z);
        }
        @Override
        protected boolean isChunkLoaded(int x, int z, boolean allowEmpty) {
            return chunks.getLoadedChunk(x, z) != null;
        }
        @Override
        public void markBlockRangeForRenderUpdate(int x, int y, int z, int xx, int yy, int zz) {
            renderUpdates++;
            if (markedChunk != null)
                markedChunk.setNeedsUpdate(false);
        }

    }
    public static class Provider extends ChunkProviderServer {

        Map<Long, Chunk> loaded;
        Thread owner;
        Provider() {
            super(null, null, null);
        }
        @Override
        public Chunk getLoadedChunk(int x, int z) {
            check(Thread.currentThread() == owner, "Worker read live world");
            return loaded.get((long) x << 32 | z & 0xffffffffL);
        }

    }
    public static class Player extends EntityPlayerMP {

        ItemStack main, off;
        boolean burning, spectator;
        Player() {
            super(null, null, null, null);
        }
        @Override
        public boolean isSpectator() {
            return spectator;
        }
        @Override
        public boolean isEntityAlive() {
            return !isDead;
        }
        @Override
        public boolean isBurning() {
            return burning;
        }
        @Override
        public float getEyeHeight() {
            return 0;
        }
        @Override
        public ItemStack getHeldItemMainhand() {
            return main;
        }
        @Override
        public ItemStack getHeldItemOffhand() {
            return off;
        }

    }
    public static class PendingNetwork extends net.minecraft.network.NetworkManager {

        boolean open;
        PendingNetwork() {
            super(net.minecraft.network.EnumPacketDirection.SERVERBOUND);
        }
        @Override
        public boolean isChannelOpen() {
            return open;
        }

    }
    public static class PendingConnection extends net.minecraft.network.NetHandlerPlayServer {

        int disconnects;
        PendingConnection() {
            super(null, null, null);
        }
        @Override
        public void disconnect(net.minecraft.util.text.ITextComponent reason) {
            disconnects++;
        }

    }
    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        set(Loader.class, Loader.instance(), "namedMods", Map.of());
        FaceOcclusion.registerDefaults();
        BlockLightColors.defaults();
        BlockLightFilters.defaults();
        BlockLightColors.freeze();
        ProbeWorld world = inert(ProbeWorld.class);
        set(World.class, world, "provider", new WorldProviderSurface());
        set(World.class, world, "worldInfo",
            new net.minecraft.world.storage.WorldInfo(new net.minecraft.nbt.NBTTagCompound()));
        set(World.class, world, "playerEntities", new ArrayList<>());
        set(World.class, world, "loadedEntityList", new ArrayList<>());
        set(World.class, world, "weatherEffects", new ArrayList<>());
        set(World.class, world, "loadedTileEntityList", new ArrayList<>());
        world.chunks = inert(Provider.class);
        world.chunks.loaded = new HashMap<>();
        world.chunks.owner = Thread.currentThread();
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++) {
                var chunk = new Chunk(world, x, z);
                world.chunks.loaded.put((long) x << 32 | z & 0xffffffffL, chunk);
                chunk.getBlockStorageArray()[4] = new ExtendedBlockStorage(64, true);
            }
        var waterCell = world.getChunk(POS.getX() >> 4, POS.getZ() >> 4).getBlockStorageArray()[4];
        waterCell.set(POS.getX() & 15, POS.getY() & 15, POS.getZ() & 15, Blocks.WATER.getDefaultState());
        var config = com.sumirelabs.pulsar.config.PulsarConfig.dynamicLights;
        check(DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.TORCH), true) == 0,
            "Underwater torch lit");
        check(DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.GLOWSTONE), true) != 0,
            "Waterproof source extinguished");
        config.waterSensitiveItems = new String[]{"minecraft:glowstone"};
        check(DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.GLOWSTONE), true) == 0,
            "Configured item stayed lit");
        config.waterSensitiveItems = new String[0];
        config.extinguishTorchesInWater = false;
        check(DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.TORCH), true) != 0,
            "Water sensitivity toggle ignored");
        config.extinguishTorchesInWater = true;
        waterCell.set(POS.getX() & 15, POS.getY() & 15, POS.getZ() & 15, Blocks.AIR.getDefaultState());
        int torch = DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.TORCH), true);
        check((torch >>> 12) == 14, "Torch source level changed");
        check((DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Items.LAVA_BUCKET), false) >>> 12) == 15,
            "Lava bucket source missing");
        check(DynamicLightGeometry.itemEmission(world, POS, new ItemStack(Blocks.REDSTONE_LAMP), true) == 0,
            "Unlit lamp emits");
        check(DynamicLightGeometry.itemEmission(world, POS, ItemStack.EMPTY, true) == 0, "Empty hand emits");
        var snapshot = DynamicLightGeometry.capture(world, POS, 0xFFFF, true);
        var field = java.util.concurrent.CompletableFuture.supplyAsync(snapshot::propagate).get();
        check(field.get(9, 72, 8) == 0xDDDD, "Radial air attenuation");
        // A closed slab face must not pass light straight through into the air below.
        put(world, POS.down(),
            Blocks.WOODEN_SLAB.getDefaultState().withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP));
        var slab = DynamicLightGeometry.capture(world, POS, 0xFFFF, false).propagate();
        check(DynamicLightField.peak(slab.get(8, 71, 8)) <= 12,
            "Closed slab entry leaked instead of taking the longer open-face path");
        put(world, POS.down(), Blocks.AIR.getDefaultState());
        // Seal a corridor so the red filter cannot be bypassed through adjacent air.
        for (int x = 5; x <= 12; x++)
            for (int y = 70; y <= 74; y++)
                for (int z = 6; z <= 10; z++)
                    if (y != 72 || z != 8)
                        put(world, new BlockPos(x, y, z), Blocks.STONE.getDefaultState());
        put(world, POS.east(),
            Blocks.STAINED_GLASS.getStateFromMeta(net.minecraft.item.EnumDyeColor.RED.getMetadata()));
        var filtered = DynamicLightGeometry.capture(world, POS, 0xFFFF, true).propagate();
        check((filtered.get(10, 72, 8) & 0xFF) == 0, "Red glass restored absorbed channels");
        check((filtered.get(10, 72, 8) & 0xF00) != 0, "Red glass lost transmitted red");
        put(world, POS.east(), Blocks.AIR.getDefaultState());
        Player player = inert(Player.class);
        player.world = world;
        player.posX = 8;
        player.posY = 72;
        player.posZ = 8;
        player.main = new ItemStack(Blocks.TORCH);
        player.off = ItemStack.EMPTY;
        world.playerEntities.add(player);
        DynamicLights manager = newManager();
        var tick = new TickEvent.WorldTickEvent(Side.SERVER, TickEvent.Phase.END, world);
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.VISUAL);
        for (int i = 0; i < 5; i++) {
            manager.tick(tick);
            Thread.sleep(10);
        }
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 0, "VISUAL affected gameplay");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.GAMEPLAY);
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 14, "GAMEPLAY missing block query");
        check(world.getLight(POS, true) >= 14, "GAMEPLAY missing combined query");
        check(world.getLightFromNeighbors(POS) >= 14, "GAMEPLAY missing neighbor query");
        check(world.chunks.getLoadedChunk(0, 0).getBlockStorageArray()[4].getBlockLight().get(8, 8, 8) == 0,
            "Dynamic light polluted saved storage");
        player.main = ItemStack.EMPTY;
        player.off = new ItemStack(Blocks.GLOWSTONE);
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) > 0, "Emitting hand switch blanked the published light");
        for (int i = 0; i < 5; i++) {
            manager.tick(tick);
            Thread.sleep(10);
        }
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 15, "Offhand was ignored");
        player.off = ItemStack.EMPTY;
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 0, "Last source left a ghost");
        player.main = new ItemStack(Blocks.TORCH);
        manager.tick(tick);
        world.playerEntities.clear();
        manager.tick(tick);
        Thread.sleep(20);
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 0, "Late worker resurrected logged-out source");
        verifyDroppedItems(world, manager, tick, player);
        verifyBurningEntities(world, manager, tick, player);
        verifyContinuousMovement(world, manager, tick, player);
        verifySlowClientHandshake(player);
        // Real client query hooks, including the vanilla mesh snapshot cache.
        set(World.class, world, "isRemote", true);
        set(DynamicLightClient.class, null, "owner", world);
        var renderWorld = (DynamicLightWorld) (Object) world;
        check(!renderWorld.pulsar$hasReceivedDynamicLight(), "New world already marked as lit");
        try (var empty = DynamicLightClient.beginMesh()) {
            set(DynamicLightClient.class, null, "fields", Map.of(1, field));
            check(renderWorld.pulsar$hasReceivedDynamicLight(), "First field did not enable mesh lookups");
            check(DynamicLightClient.light(world, 8, 72, 8) == 0, "First field changed an in-flight empty mesh");
        }
        check(world.getLightFor(EnumSkyBlock.BLOCK, POS) == 0, "Client overlay mutated raw light");
        check((world.getCombinedLight(POS, 0) >>> 4 & 15) == 15, "World render light missing");
        var cache = new ChunkCache(world, POS.add(-1, -1, -1), POS.add(1, 1, 1), 1);
        check((cache.getCombinedLight(POS, 0) >>> 4 & 15) == 15, "ChunkCache render light missing");
        set(DynamicLightClient.class, null, "fields", Map.of());
        check((cache.getCombinedLight(POS, 0) >>> 4 & 15) == 0, "Renderer retained removed field");
        Object connection = new Object();
        set(DynamicLightClient.class, null, "connection", connection);
        set(DynamicLightClient.class, null, "session", 42L);
        set(DynamicLightClient.class, null, "sequence", 0L);
        var packet = new DynamicLightPacket();
        packet.mode = DynamicLights.Mode.VISUAL;
        packet.session = 42;
        packet.revision = 1;
        packet.dimension = world.provider.getDimension();
        packet.source = 5;
        packet.field = field;
        DynamicLightClient.apply(packet, connection, world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 15, "Client did not install authoritative field");
        packet.session = 41;
        packet.revision = 10;
        packet.field = null;
        DynamicLightClient.apply(packet, connection, world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 15, "Stale world session removed light");
        packet.session = 42;
        packet.revision = 2;
        DynamicLightClient.apply(packet, new Object(), world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 15, "Stale connection removed light");
        DynamicLightClient.apply(packet, connection, world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 0, "Tombstone failed");
        packet.revision = 1;
        packet.field = field;
        DynamicLightClient.apply(packet, connection, world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 0, "Old field resurrected after tombstone");
        packet.revision = 3;
        packet.field = field;
        DynamicLightClient.apply(packet, connection, world, connection);
        world.renderUpdates = 0;
        packet.revision = 4;
        packet.field = new DynamicLightField(9, 72, 8, 0, new short[]{(short) 0xFFFF});
        DynamicLightClient.apply(packet, connection, world, connection);
        check(world.renderUpdates == 1, "Ordinary movement duplicated render invalidation");
        world.renderUpdates = 0;
        packet.revision = 5;
        packet.field = new DynamicLightField(1000, 72, 8, 0, new short[]{(short) 0xFFFF});
        DynamicLightClient.apply(packet, connection, world, connection);
        check(world.renderUpdates == 2, "Teleport rebuilt the entire gap between fields");
        // The local player's own light is predicted on the client; its server field must not replace it.
        set(DynamicLightClient.class, null, "predictedId", 5);
        set(DynamicLightClient.class, null, "predicted",
            new DynamicLightField(20, 72, 8, 0, new short[]{(short) 0xFFFF}));
        DynamicLightClient.publish();
        check(DynamicLightClient.light(world, 20, 72, 8) == 15, "Predicted local light missing");
        check(DynamicLightClient.light(world, 1000, 72, 8) == 0, "Server field shown beside the prediction");
        packet.revision = 6;
        packet.field = field;
        DynamicLightClient.apply(packet, connection, world, connection);
        check(DynamicLightClient.light(world, 8, 72, 8) == 0 && DynamicLightClient.light(world, 20, 72, 8) == 15,
            "Server field replaced the local prediction");
        set(DynamicLightClient.class, null, "predictedId", Integer.MIN_VALUE);
        set(DynamicLightClient.class, null, "predicted", null);
        DynamicLightClient.publish();
        check(DynamicLightClient.light(world, 8, 72, 8) == 15, "Server field not restored after prediction");
        var section = inert(net.minecraft.client.renderer.chunk.RenderChunk.class);
        world.markedChunk = section;
        var reason = (DynamicLightRenderUpdate) section;
        DynamicLightRebuilds.markVanilla(world, 0, 0, 0, 0, 0, 0);
        check(reason.pulsar$onlyDynamicLight(), "Light-only mesh did not qualify for background rebuild");
        section.setNeedsUpdate(false);
        DynamicLightRebuilds.markVanilla(world, 0, 0, 0, 0, 0, 0);
        check(!reason.pulsar$onlyDynamicLight(), "Moving light downgraded a pending geometry update");
        section.clearNeedsUpdate();
        DynamicLightRebuilds.markVanilla(world, 0, 0, 0, 0, 0, 0);
        section.setNeedsUpdate(true);
        check(!reason.pulsar$onlyDynamicLight(), "Moving light retained priority over immediate geometry");
        world.markedChunk = null;
        verifyTerrainRebuilds(section);
        verifyMeshScope(world);
        DynamicLightClient.reset();
        System.out.println("DYNAMIC_LIGHT_PASS");
    }
    private static void verifyTerrainRebuilds(RenderChunk section) throws Exception {
        var mesh = (TerrainMeshSize) new net.minecraft.client.renderer.chunk.CompiledChunk();
        mesh.pulsar$recordLayerSize(4);
        check(!mesh.pulsar$hasLargeLayer(), "Ordinary terrain marked as expensive");
        mesh.pulsar$recordLayerSize(65536);
        mesh.pulsar$recordLayerSize(0);
        check(mesh.pulsar$hasLargeLayer(), "A later empty layer hid the expensive layer");
        var update = (DynamicLightRenderUpdate) section;
        var task = new ChunkCompileTaskGenerator(section, ChunkCompileTaskGenerator.Type.REBUILD_CHUNK, 0);
        set(RenderChunk.class, section, "compileTask", task);
        check(!update.pulsar$rebuildInProgress(), "Unclaimed or abandoned pending build blocked a retry");
        for (var status : List.of(ChunkCompileTaskGenerator.Status.COMPILING,
            ChunkCompileTaskGenerator.Status.UPLOADING)) {
            task.setStatus(status);
            check(update.pulsar$rebuildInProgress(), "Lost outstanding build in " + status);
        }
        task.setStatus(ChunkCompileTaskGenerator.Status.DONE);
        check(!update.pulsar$rebuildInProgress() && section.needsUpdate(), "Deferred edit lost after upload");
        set(RenderChunk.class, section, "lockCompileTask", new java.util.concurrent.locks.ReentrantLock());
        update.pulsar$setResortPending(true);
        section.stopCompileTask();
        check(!update.pulsar$resortPending(), "Retired geometry retained a pending transparency sort");
        var dispatcher = new ChunkRenderDispatcher(2);
        try {
            var first = dispatcher.allocateRenderBuilder();
            var second = dispatcher.allocateRenderBuilder();
            dispatcher.freeRenderBuilder(first);
            dispatcher.freeRenderBuilder(second);
            check(dispatcher.allocateRenderBuilder() == second, "Expanded builder rotated behind idle buffers");
            check(dispatcher.allocateRenderBuilder() == first, "Builder lost from free pool");
            dispatcher.freeRenderBuilder(first);
            dispatcher.freeRenderBuilder(second);
        } finally {
            dispatcher.stopWorkerThreads();
        }
    }
    private static void verifyDroppedItems(ProbeWorld world, DynamicLights manager, TickEvent.WorldTickEvent tick,
        Player player) throws Exception {
        BlockPos pos = new BlockPos(20, 72, 8);
        EntityItem torch = new EntityItem(world, 20.5, 72, 8.5, new ItemStack(Blocks.TORCH, 64));
        torch.setEntityId(300);
        world.loadedEntityList.add(torch);
        awaitLight(world, manager, tick, pos, 14);
        var options = com.sumirelabs.pulsar.config.PulsarConfig.dynamicLights;
        options.entityLightSources = false;
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Disabled dropped light remained active");
        options.entityLightSources = true;
        awaitLight(world, manager, tick, pos, 14);
        int colored = DynamicLightGeometry.itemEmission(world, pos, torch.getItem(), true);
        check((colored & 0xFFF) == BlockLightColors.emission(Blocks.TORCH.getDefaultState(), 14),
            "Dropped source lost palette hue");
        check((DynamicLightGeometry.capture(world, pos, colored, true).propagate().get(20, 72, 8) & 0xFFF) == (colored
            & 0xFFF), "Dropped RGB source changed brightness");
        torch.getItem().setCount(1);
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 14, "Stack count changed brightness");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.VISUAL);
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 0, "Dropped VISUAL light affected gameplay");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.OFF);
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 0, "Dropped OFF light affected gameplay");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.GAMEPLAY);
        torch.setPosition(24.5, 72, 8.5);
        awaitLight(world, manager, tick, new BlockPos(24, 72, 8), 14);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 6, "Moving drop retained its old source");
        torch.setPosition(20.5, 72, 8.5);
        awaitLight(world, manager, tick, pos, 14);
        EntityItem glow = new EntityItem(world, 20.5, 72, 8.5, new ItemStack(Blocks.GLOWSTONE));
        glow.setEntityId(301);
        world.loadedEntityList.add(glow);
        awaitLight(world, manager, tick, pos, 15);
        glow.setDead();
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 14, "Removing overlapping drop removed surviving light");
        torch.setItem(new ItemStack(Blocks.STONE));
        manager.tick(tick);
        check(world.getLightFor(EnumSkyBlock.BLOCK, pos) == 0, "Non-emitting replacement retained light");
        torch.setItem(new ItemStack(Items.LAVA_BUCKET));
        awaitLight(world, manager, tick, pos, 15);
        // Chunk unload can precede removal from loadedEntityList. It must extinguish the source already.
        Chunk removed = world.chunks.loaded.remove(1L << 32);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Unloaded drop retained light");
        world.chunks.loaded.put(1L << 32, removed);
        awaitLight(world, manager, tick, pos, 15);
        torch.setItem(ItemStack.EMPTY);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Empty dropped stack retained light");
        // Pickup transfers the light to a hand; death/despawn/merge share the same live-entity removal path.
        player.posX = 20.5;
        player.posY = 72;
        player.posZ = 8.5;
        player.main = new ItemStack(Blocks.TORCH);
        world.playerEntities.add(player);
        torch.setDead();
        awaitLight(world, manager, tick, pos, 14);
        world.playerEntities.clear();
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Pickup transfer left a duplicate source");
        world.loadedEntityList.clear();
        EntityItem pending = new EntityItem(world, 20.5, 72, 8.5, new ItemStack(Blocks.GLOWSTONE));
        pending.setEntityId(302);
        world.loadedEntityList.add(pending);
        manager.tick(tick);
        world.loadedEntityList.clear();
        manager.tick(tick);
        Thread.sleep(20);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Late worker resurrected removed drop");
        var tnt = new net.minecraft.entity.item.EntityTNTPrimed(world);
        tnt.setEntityId(700);
        tnt.setPosition(20.5, 72, 8.5);
        world.loadedEntityList.add(tnt);
        options.tntLightingQuality = 2;
        tnt.setFuse(80);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Freshly lit FANCY TNT emitted light");
        tnt.setFuse(0);
        awaitLight(world, manager, tick, pos, 10);
        options.tntLightingQuality = 1;
        tnt.setFuse(80);
        awaitLight(world, manager, tick, pos, 10);
        options.tntLightingQuality = 0;
        awaitLight(world, manager, tick, pos, 0);
        world.loadedEntityList.clear();

        var creeper = new net.minecraft.entity.monster.EntityCreeper(world);
        creeper.setEntityId(701);
        creeper.setPosition(20.5, 72, 8.5);
        world.loadedEntityList.add(creeper);
        options.creeperLightingQuality = 2;
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Idle creeper emitted light");
        set(net.minecraft.entity.monster.EntityCreeper.class, creeper, "timeSinceIgnited", 14);
        awaitLight(world, manager, tick, pos, 5);
        set(net.minecraft.entity.monster.EntityCreeper.class, creeper, "timeSinceIgnited", 28);
        awaitLight(world, manager, tick, pos, 10);
        options.creeperLightingQuality = 0;
        awaitLight(world, manager, tick, pos, 0);
        world.loadedEntityList.clear();

        var piston = new net.minecraft.tileentity.TileEntityPiston(Blocks.GLOWSTONE.getDefaultState(),
            net.minecraft.util.EnumFacing.UP, true, false);
        piston.setPos(pos);
        set(World.class, world, "loadedTileEntityList", new ArrayList<>(java.util.List.of(piston)));
        options.blockEntityLightSources = true;
        awaitLight(world, manager, tick, pos, 15);
        options.blockEntityLightSources = false;
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Piston toggle retained light");
        world.loadedTileEntityList.clear();

        var blaze = new net.minecraft.entity.monster.EntityBlaze(world);
        blaze.setEntityId(702);
        blaze.setPosition(20.5, 72, 8.5);
        world.loadedEntityList.add(blaze);
        awaitLight(world, manager, tick, pos, 10);
        world.loadedEntityList.clear();
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Removed blaze retained light");

        var holder = new net.minecraft.entity.monster.EntityZombie(world);
        holder.setEntityId(703);
        holder.setPosition(20.5, 72, 8.5);
        holder.setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND, new ItemStack(Blocks.TORCH));
        world.loadedEntityList.add(holder);
        awaitLight(world, manager, tick, pos, 14);
        options.entityLightLevels = new String[]{"minecraft:zombie=0"};
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Configured level 0 did not disable the mob");
        options.entityLightLevels = new String[]{"minecraft:zombie=5"};
        awaitLight(world, manager, tick, pos, 5);
        options.entityLightLevels = new String[0];
        world.loadedEntityList.clear();

        var orb = new net.minecraft.entity.item.EntityXPOrb(world, 20.5, 72, 8.5, 3);
        orb.setEntityId(704);
        world.loadedEntityList.add(orb);
        awaitLight(world, manager, tick, pos, 6);
        world.loadedEntityList.clear();

        var bolt = new net.minecraft.entity.effect.EntityLightningBolt(world, 20.5, 72, 8.5, true);
        bolt.setEntityId(705);
        world.weatherEffects.add(bolt);
        awaitLight(world, manager, tick, pos, 15);
        world.weatherEffects.clear();
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Lightning retained light");
    }
    private static void awaitLight(ProbeWorld world, DynamicLights manager, TickEvent.WorldTickEvent tick, BlockPos pos,
        int expected) throws Exception {
        long deadline = System.nanoTime() + 2_000_000_000L;
        do {
            manager.tick(tick);
            if (world.getLightFor(EnumSkyBlock.BLOCK, pos) == expected)
                return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Dynamic light at " + pos + ": expected " + expected + ", got "
            + world.getLightFor(EnumSkyBlock.BLOCK, pos));
    }
    private static void verifyBurningEntities(ProbeWorld world, DynamicLights manager, TickEvent.WorldTickEvent tick,
        Player player) throws Exception {
        BlockPos pos = new BlockPos(20, 72, 8);
        var mob = new net.minecraft.entity.monster.EntityZombie(world);
        mob.setEntityId(400);
        mob.setPosition(20.5, 72, 8.5);
        world.loadedEntityList.add(mob);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Unlit mob emitted light");
        mob.setFire(30);
        awaitLight(world, manager, tick, pos, 15);
        int fire = DynamicLightGeometry.fireEmission(world, pos, true);
        check((fire & 0xFFF) == BlockLightColors.emission(Blocks.FIRE.getDefaultState(), 15),
            "Burning light lost fire palette");
        mob.setPosition(24.5, 72, 8.5);
        awaitLight(world, manager, tick, new BlockPos(24, 72, 8), 15);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 7, "Moving fire retained old position");
        mob.extinguish();
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 24, 72, 8) == 0, "Extinguished mob retained light");
        mob.setPosition(20.5, 72, 8.5);
        mob.setFire(30);
        awaitLight(world, manager, tick, pos, 15);
        mob.setHealth(0);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Dying mob retained light before entity removal");
        mob.setHealth(20);
        awaitLight(world, manager, tick, pos, 15);
        Chunk removed = world.chunks.loaded.remove(1L << 32);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "Unloaded burning mob retained light");
        world.chunks.loaded.put(1L << 32, removed);
        awaitLight(world, manager, tick, pos, 15);
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.VISUAL);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "VISUAL fire affected gameplay");
        check(publishedCell(world, pos) == 0xFFFF, "VISUAL fire was not propagated");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.OFF);
        manager.tick(tick);
        check(DynamicLights.gameplay(world, 20, 72, 8) == 0, "OFF fire affected gameplay");
        set(DynamicLights.class, null, "mode", DynamicLights.Mode.GAMEPLAY);
        world.loadedEntityList.clear();
        manager.tick(tick);
        // Burning and held colors combine in one player source, even when the player appears in both lists.
        var palette = com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.current().values;
        com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.install(new com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.Values(
            Map.of(Blocks.FIRE.getDefaultState(), 0xF00, Blocks.GLOWSTONE.getDefaultState(), 0x00F), Map.of()));
        set(com.sumirelabs.pulsar.core.RgbMixinSelection.class, null, "enabled", true);
        try {
            player.main = new ItemStack(Blocks.GLOWSTONE);
            player.off = ItemStack.EMPTY;
            player.burning = true;
            world.playerEntities.add(player);
            world.loadedEntityList.add(player);
            awaitCell(world, manager, tick, pos, 0xFF0F);
            player.burning = false;
            awaitCell(world, manager, tick, pos, 0xF00F);
            player.burning = true;
            player.main = ItemStack.EMPTY;
            awaitCell(world, manager, tick, pos, 0xFF00);
            player.spectator = true;
            manager.tick(tick);
            check(publishedCell(world, pos) == 0, "Burning spectator emitted light");
            player.spectator = false;
            awaitCell(world, manager, tick, pos, 0xFF00);
            player.isDead = true;
            manager.tick(tick);
            check(publishedCell(world, pos) == 0, "Dead player retained fire light");
            player.isDead = false;
            manager.tick(tick);
            player.burning = false;
            manager.tick(tick);
            Thread.sleep(20);
            manager.tick(tick);
            check(publishedCell(world, pos) == 0, "Late worker restored extinguished player fire");
        } finally {
            world.playerEntities.clear();
            world.loadedEntityList.clear();
            manager.tick(tick);
            com.sumirelabs.pulsar.rgb.RgbPaletteOverrides.install(palette);
            set(com.sumirelabs.pulsar.core.RgbMixinSelection.class, null, "enabled", false);
        }
    }
    private static int publishedCell(ProbeWorld world, BlockPos pos) throws Exception {
        var worlds = DynamicLights.class.getDeclaredField("WORLDS");
        worlds.setAccessible(true);
        Object state = ((Map<?, ?>) worlds.get(null)).get(world);
        var visible = state.getClass().getDeclaredField("visible");
        visible.setAccessible(true);
        int value = 0;
        for (Object field : (List<?>) visible.get(state))
            value = DynamicLightField.merge(value, ((DynamicLightField) field).get(pos.getX(), pos.getY(), pos.getZ()));
        return value;
    }
    private static void verifySlowClientHandshake(Player player) throws Exception {
        var constructor = DynamicLightNetwork.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var network = constructor.newInstance();
        var connection = inert(PendingConnection.class);
        var channel = inert(PendingNetwork.class);
        channel.open = true;
        set(net.minecraft.network.NetHandlerPlayServer.class, connection, "netManager", channel);
        var previous = player.connection;
        player.connection = connection;
        var event = new TickEvent.ServerTickEvent(TickEvent.Phase.END);
        var pendingField = DynamicLightNetwork.class.getDeclaredField("PENDING");
        pendingField.setAccessible(true);
        var pending = (Map<?, ?>) pendingField.get(null);
        try {
            network.login(new net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent(player));
            for (int tick = 0; tick < 600; tick++)
                network.tick(event);
            check(connection.disconnects == 0 && pending.containsKey(player),
                "Cold shader compilation was rejected as an incompatible client");
            channel.open = false;
            network.tick(event);
            check(!pending.containsKey(player), "Closed pending connection was retained");
            channel.open = true;
            network.login(new net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent(player));
            for (int tick = 0; tick <= DynamicLightNetwork.HANDSHAKE_TIMEOUT_TICKS; tick++)
                network.tick(event);
            check(connection.disconnects == 1 && !pending.containsKey(player),
                "An unresponsive client has no finite handshake deadline");
        } finally {
            network.logout(new net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedOutEvent(player));
            player.connection = previous;
        }
    }
    private static void verifyContinuousMovement(ProbeWorld world, DynamicLights manager, TickEvent.WorldTickEvent tick,
        Player player) throws Exception {
        player.isDead = false;
        player.burning = false;
        player.spectator = false;
        player.main = new ItemStack(Blocks.TORCH);
        player.off = ItemStack.EMPTY;
        player.posX = 20.5;
        player.posY = 72;
        player.posZ = 8.5;
        world.playerEntities.add(player);
        awaitLight(world, manager, tick, new BlockPos(20, 72, 8), 14);
        var worlds = DynamicLights.class.getDeclaredField("WORLDS");
        worlds.setAccessible(true);
        Object state = ((Map<?, ?>) worlds.get(null)).get(world);
        var sources = state.getClass().getDeclaredField("sources");
        sources.setAccessible(true);
        Object source = ((Map<?, ?>) sources.get(state)).get(player.getEntityId());
        var pending = source.getClass().getDeclaredField("pending");
        pending.setAccessible(true);
        var published = source.getClass().getDeclaredField("field");
        published.setAccessible(true);
        // Saturating the shared worker queue must retain the last valid publication.
        var workerField = DynamicLights.class.getDeclaredField("WORKER");
        workerField.setAccessible(true);
        var worker = (java.util.concurrent.ThreadPoolExecutor) workerField.get(null);
        var release = new java.util.concurrent.CountDownLatch(1);
        var started = new java.util.concurrent.CountDownLatch(2);
        try {
            for (int i = 0; i < 2; i++)
                worker.execute(() -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            check(started.await(2, java.util.concurrent.TimeUnit.SECONDS), "Could not occupy light workers");
            while (worker.getQueue().remainingCapacity() > 0)
                worker.execute(() -> {
                });
            set(source.getClass(), source, "sampled", -100L);
            manager.tick(tick);
            check(DynamicLights.gameplay(world, 20, 72, 8) == 14, "Queue backpressure extinguished a valid light");
        } finally {
            release.countDown();
        }
        long drainDeadline = System.nanoTime() + 2_000_000_000L;
        while (!worker.getQueue().isEmpty() && System.nanoTime() < drainDeadline)
            Thread.sleep(1);
        check(worker.getQueue().isEmpty(), "Light worker queue did not drain");
        // Deterministically delay a worker while the player crosses several cell boundaries.
        var delayed = new java.util.concurrent.CompletableFuture<DynamicLightField>();
        pending.set(source, delayed);
        for (int x = 21; x <= 23; x++) {
            player.posX = x + .5;
            manager.tick(tick);
            check(!delayed.isCancelled() && pending.get(source) == delayed, "Walking cancelled in-flight light work");
            check(DynamicLights.gameplay(world, x, 72, 8) > 0,
                "Walking blanked the visible field before its replacement");
        }
        var completed = DynamicLightGeometry.capture(world, new BlockPos(21, 72, 8), 0xEEEE, false).propagate();
        delayed.complete(completed);
        player.posX = 24.5;
        manager.tick(tick);
        check(published.get(source) == completed, "Movement discarded a completed worker result");
        check(DynamicLights.gameplay(world, 24, 72, 8) > 0, "Completion produced a dark frame");
        var teleportPending = new java.util.concurrent.CompletableFuture<DynamicLightField>();
        pending.set(source, teleportPending);
        player.posX = -20.5;
        manager.tick(tick);
        check(teleportPending.isCancelled(), "Teleport did not retire old work");
        check(DynamicLights.gameplay(world, 21, 72, 8) == 0, "Teleport left the old light behind");
        world.playerEntities.clear();
        manager.tick(tick);
    }
    private static void verifyMeshScope(ProbeWorld world) throws Exception {
        var blue = new DynamicLightField(8, 72, 8, 0, new short[]{(short) 0xF007});
        var red = new DynamicLightField(8, 72, 8, 0, new short[]{(short) 0x8800});
        set(DynamicLightClient.class, null, "fields", Map.of(1, blue));
        set(DynamicLightClient.class, null, "rgb", true);
        set(DynamicLightClient.class, null, "projected", false);
        try (var scope = DynamicLightClient.beginMesh()) {
            int tint = com.sumirelabs.pulsar.rgb.RgbClient.tintAbgr(0xFFFFFFFF, 8.5, 72.5, 8.5);
            set(DynamicLightClient.class, null, "fields", Map.of(1, red));
            set(DynamicLightClient.class, null, "projected", true);
            check(DynamicLightClient.sample(world, 8, 72, 8) == 0xF007, "Mesh changed RGB midway");
            check(DynamicLightClient.light(world, 8, 72, 8) == 15, "Mesh changed canonical brightness midway");
            check(com.sumirelabs.pulsar.rgb.RgbClient.tintAbgr(0xFFFFFFFF, 8.5, 72.5, 8.5) == tint,
                "RGB tint read another publication than scalar light");
            try (var nested = DynamicLightClient.beginMesh()) {
                check(DynamicLightClient.sample(world, 8, 72, 8) == 0xF007, "Nested renderer discarded mesh snapshot");
            }
            check(java.util.concurrent.CompletableFuture.supplyAsync(() -> DynamicLightClient.sample(world, 8, 72, 8))
                .get() == 0x8800, "Mesh snapshot leaked to another thread");
        }
        check(DynamicLightClient.sample(world, 8, 72, 8) == 0x8800, "Mesh scope retained old light after completion");
        int radius = 9, side = radius * 2 + 1, size = DynamicLightField.cube(radius);
        short[] cells = new short[size];
        cells[radius + side * (radius + side * radius)] = (short) 0xeeee;
        var moving = new DynamicLightField(8, 72, 8, radius, cells, new short[size * 4]);
        set(DynamicLightClient.class, null, "fields", Map.of(1, moving));
        set(DynamicLightClient.class, null, "renderSources",
            Map.of(1, DynamicLightRenderSource.at(moving, 8.5, 72.5, 8.5)));
        int before = DynamicLightClient.sample(world, 11, 72, 8);
        try (var pinned = DynamicLightClient.beginMesh()) {
            set(DynamicLightClient.class, null, "renderSources",
                Map.of(1, DynamicLightRenderSource.at(moving, 9.5, 72.5, 8.5)));
            check(DynamicLightClient.sample(world, 11, 72, 8) == before,
                "Moving source changed position inside a mesh");
        }
        check(DynamicLightClient.sample(world, 11, 72, 8) > before,
            "New mesh did not observe fractional source motion");
        Object handler = new Object();
        set(DynamicLightClient.class, null, "connection", handler);
        set(DynamicLightClient.class, null, "session", 90L);
        set(DynamicLightClient.class, null, "sequence", 0L);
        var replacement = new DynamicLightField(8, 72, 8, radius, cells, new short[size * 4]);
        var packet = new DynamicLightPacket();
        packet.session = 90;
        packet.dimension = world.provider.getDimension();
        packet.source = 1;
        packet.field = replacement;
        packet.mode = DynamicLights.Mode.VISUAL;
        packet.revision = 1;
        DynamicLightClient.apply(packet, handler, world, handler);
        try (var pinned = DynamicLightClient.beginMesh()) {
            // The cell array is empty here; only the continuous loss-mask sample can light it.
            check(DynamicLightClient.sample(world, 11, 72, 8) > 0,
                "Packet scheduled a mesh before its render position was installed");
            packet.revision = 2;
            packet.field = null;
            DynamicLightClient.apply(packet, handler, world, handler);
            check(DynamicLightClient.sample(world, 11, 72, 8) > 0,
                "Packet removal changed an in-flight mesh generation");
            check(DynamicLightClient.light(world, 11, 72, 8) > 0,
                "Final light disappeared partway through a lit mesh");
        }
        check(DynamicLightClient.sample(world, 11, 72, 8) == 0, "Removed light survived in published view");
        var renderChunk = net.minecraft.client.renderer.chunk.RenderChunk.class;
        check(Arrays.stream(renderChunk.getDeclaredMethods())
            .anyMatch(m -> m.getName().contains("pulsar$dynamicSnapshot")), "Missing vanilla mesh snapshot wrapper");
        try {
            inert(renderChunk).rebuildChunk(0, 0, 0, null);
        } catch (NullPointerException expected) {
        }
        var local = DynamicLightClient.class.getDeclaredField("MESH_VIEW");
        local.setAccessible(true);
        check(((ThreadLocal<?>) local.get(null)).get() == null, "Exceptional mesh exit leaked a snapshot");
    }
    private static void awaitCell(ProbeWorld world, DynamicLights manager, TickEvent.WorldTickEvent tick, BlockPos pos,
        int expected) throws Exception {
        long deadline = System.nanoTime() + 2_000_000_000L;
        do {
            manager.tick(tick);
            if (publishedCell(world, pos) == expected)
                return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected dynamic cell " + Integer.toHexString(expected) + ", got "
            + Integer.toHexString(publishedCell(world, pos)));
    }
    private static DynamicLights newManager() throws Exception {
        var c = DynamicLights.class.getDeclaredConstructor();
        c.setAccessible(true);
        return c.newInstance();
    }
    private static void put(ProbeWorld world, BlockPos pos, IBlockState state) {
        world.chunks.getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4).getBlockStorageArray()[pos.getY() >> 4]
            .set(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
    }
    private static void set(Class<?> type, Object instance, String name, Object value) throws Exception {
        var f = type.getDeclaredField(name);
        f.setAccessible(true);
        f.set(instance, value);
        if (type == DynamicLightClient.class)
            DynamicLightClient.publish();
    }
    private static <T> T inert(Class<T> type) throws Exception {
        var u = Class.forName("sun.misc.Unsafe");
        var f = u.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return type.cast(u.getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
    }
    private static void check(boolean condition, String message) {
        if (!condition)
            throw new AssertionError(message);
    }

}
