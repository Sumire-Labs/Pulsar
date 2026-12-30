/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import java.util.Set;

import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.proxy.ClientProxy;
import com.sumirelabs.pulsar.rgb.CanonicalLightClient;
import com.sumirelabs.pulsar.rgb.CanonicalLightNetwork;
import com.sumirelabs.pulsar.rgb.RgbNetwork;
import com.sumirelabs.pulsar.rgb.RgbSettings;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLEmbeddedChannel;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.fml.common.network.FMLOutboundHandler;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.internal.FMLProxyPacket;
import net.minecraftforge.fml.relauncher.Side;

import io.netty.buffer.Unpooled;

import static com.sumirelabs.pulsar.light.nativeprobe.PacketLightProbe.allocate;
import static com.sumirelabs.pulsar.light.nativeprobe.PacketLightProbe.setField;

/** Headless PLAY connections with the socket hop replaced by Forge's in-memory channels. */
final class CanonicalHandshake implements AutoCloseable {

    static final class ScalarWorld extends WorldClient implements PulsarWorld {

        WorldLightManager manager;
        /** Sections marked to be drawn again, without the ones that a range only touches. */
        BitSet drawn;
        private ScalarWorld() {
            super(null, null, 0, null, null);
        }
        public WorldLightManager pulsar$getLightManager() {
            return manager;
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return manager.getLoadedChunk(x, z);
        }
        @Override
        public Chunk getChunk(int x, int z) {
            return manager.getLoadedChunk(x, z);
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return manager.hasChunkPendingLight(x, z);
        }
        public void pulsar$flushLightUpdates() {}
        public void pulsar$shutdown() {
            manager.shutdown();
        }
        @Override
        public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {
            if (drawn != null)
                drawn.set(y1 >> 4, (y2 >> 4) + 1);
        }

    }

    final ClientProxy proxy = new ClientProxy();
    private final ScalarWorld world;
    private final EntityPlayerMP player;
    private final Minecraft previous;
    private final FMLEmbeddedChannel server, client;
    private final NetworkManager clientLink = new NetworkManager(EnumPacketDirection.CLIENTBOUND);
    private final NetHandlerPlayClient handler;

    CanonicalHandshake(ScalarWorld world, EntityPlayerMP player) throws Exception {
        this.world = world;
        this.player = player;
        previous = Minecraft.getMinecraft();
        var mc = allocate(Minecraft.class);
        setField(null, Minecraft.class, "instance", mc);
        setField(mc, Minecraft.class, "thread", Thread.currentThread());
        mc.world = world;
        mc.player = allocate(EntityPlayerSP.class);
        handler = allocate(NetHandlerPlayClient.class);
        setField(handler, NetHandlerPlayClient.class, "world", world);
        setField(handler, NetHandlerPlayClient.class, "client", mc);
        setField(world, World.class, "eventListeners", List.of());
        setField(mc.player, EntityPlayerSP.class, "connection", handler);
        clientLink.setNetHandler(handler);

        CanonicalLightNetwork.initialize();
        RgbNetwork.initialize();
        MinecraftForge.EVENT_BUS.register(proxy);
        server = endpoint(Side.SERVER, player.connection);
        client = endpoint(Side.CLIENT, handler);
    }

    private static FMLEmbeddedChannel endpoint(Side side, INetHandler handler) {
        FMLEmbeddedChannel channel = NetworkRegistry.INSTANCE.getChannel("pulsar_light", side);
        channel.attr(NetworkRegistry.NET_HANDLER).set(handler);
        channel.pipeline().remove(FMLOutboundHandler.class);
        return channel;
    }

    void negotiate() throws Exception {
        MinecraftForge.EVENT_BUS.post(new TickEvent.ClientTickEvent(TickEvent.Phase.END));
        if (client.readOutbound() != null || proxy.authoritativeClientLight(world))
            throw new AssertionError("SCALAR client requested light before channel advertisement");
        MinecraftForge.EVENT_BUS.post(new FMLNetworkEvent.CustomPacketRegistrationEvent<>(
            clientLink, Set.of("pulsar_light"), "REGISTER", Side.CLIENT, NetHandlerPlayClient.class));
        MinecraftForge.EVENT_BUS.post(new TickEvent.ClientTickEvent(TickEvent.Phase.END));
        FMLProxyPacket hello = packet(client, FMLOutboundHandler.OutboundTarget.TOSERVER);
        // Both endpoints share one JVM here. Select the server policy only while delivering its messages.
        Path config = (Launch.minecraftHome == null ? Path.of(".") : Launch.minecraftHome.toPath())
            .resolve("config/pulsar.cfg");
        Files.createDirectories(config.getParent());
        byte[] original = Files.exists(config) ? Files.readAllBytes(config) : null;
        var selector = new RgbMixinSelection();
        try {
            Files.writeString(config, "general {\nI:configVersion=" + PulsarConfig.CURRENT_CONFIG_VERSION
                + "\nS:lightingMode=RGB\n}\n");
            selector.onLoad("com.sumirelabs.pulsar.mixin");
            RgbSettings.initialize();
            if (!RgbSettings.projectsGameplayLight())
                throw new AssertionError("Test server did not select RGB_MAX");
            PacketBuffer invalid = new PacketBuffer(hello.payload().copy());
            invalid.setInt(invalid.readerIndex() + 1, -1);
            server.writeInbound(new FMLProxyPacket(invalid, hello.channel()));
            if (CanonicalLightNetwork.supported(player) || server.readOutbound() != null)
                throw new AssertionError("Server accepted the wrong canonical protocol version");
            server.writeInbound(hello);
        } finally {
            if (original == null)
                Files.deleteIfExists(config);
            else
                Files.write(config, original);
            selector.onLoad("com.sumirelabs.pulsar.mixin");
        }
        if (RgbMixinSelection.rgbEnabled() || !CanonicalLightNetwork.supported(player)
            || proxy.authoritativeClientLight(world))
            throw new AssertionError("Negotiation crossed the client/server boundary before Ack");
        FMLProxyPacket ack = packet(server, FMLOutboundHandler.OutboundTarget.PLAYER);
        if (server.attr(FMLOutboundHandler.FML_MESSAGETARGETARGS).get() != player)
            throw new AssertionError("Ack targeted a different player");
        var oldConnection = allocate(NetHandlerPlayClient.class);
        client.attr(NetworkRegistry.NET_HANDLER).set(oldConnection);
        client.writeInbound(new FMLProxyPacket(new PacketBuffer(ack.payload().copy()), ack.channel()));
        if (proxy.authoritativeClientLight(world))
            throw new AssertionError("An Ack on a stale connection enabled canonical light");
        client.attr(NetworkRegistry.NET_HANDLER).set(handler);
        client.writeInbound(ack);
        if (!proxy.authoritativeClientLight(world) || proxy.authoritativeClientLight(player.world)
            || !world.manager.usesAuthoritativeClientLight(false))
            throw new AssertionError("The active SCALAR connection did not adopt the server's light");
        System.out.println("CANONICAL_HANDSHAKE_PASS");
    }

    private static FMLProxyPacket packet(FMLEmbeddedChannel from, FMLOutboundHandler.OutboundTarget target) {
        Object outbound = from.readOutbound();
        if (!(outbound instanceof FMLProxyPacket message) || !"pulsar_light".equals(message.channel())
            || from.attr(FMLOutboundHandler.FML_MESSAGETARGET).get() != target)
            throw new AssertionError("Expected encoded canonical packet for " + target + ", got " + outbound);
        return message;
    }

    void serverTick() {
        MinecraftForge.EVENT_BUS.post(new TickEvent.ServerTickEvent(TickEvent.Phase.END));
    }

    void receive(SPacketChunkData sent) throws Exception {
        PacketBuffer bytes = new PacketBuffer(Unpooled.buffer());
        try {
            sent.writePacketData(bytes);
            var incoming = new SPacketChunkData();
            incoming.readPacketData(bytes);
            if (bytes.isReadable())
                throw new AssertionError("Canonical packet left unread bytes");
            PacketLightProbe.sectionsInData = incoming.getExtractedSize();
            // The mask of a tall world can have one bit for several sections.
            if (PacketLightProbe.SECTIONS_IN_DATA)
                setField(incoming, SPacketChunkData.class, "availableSections",
                    Integer.lowestOneBit(incoming.getExtractedSize()));
            incoming.processPacket(handler);
        } finally {
            bytes.release();
        }
    }

    public void close() throws Exception {
        MinecraftForge.EVENT_BUS.post(new FMLNetworkEvent.ClientDisconnectionFromServerEvent(clientLink));
        MinecraftForge.EVENT_BUS.post(
            new net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedOutEvent(player));
        MinecraftForge.EVENT_BUS.unregister(proxy);
        setField(null, Minecraft.class, "instance", previous);
        if (CanonicalLightNetwork.supported(player) || CanonicalLightClient.serverHasChannel)
            throw new AssertionError("Disconnect retained canonical negotiation state");
    }

}
