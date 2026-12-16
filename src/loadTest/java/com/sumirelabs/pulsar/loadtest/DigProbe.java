/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.loadtest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.GameType;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Client probe for the player's own digging. The client removes a block at once and the server follows a tick
 * later, as in play. The broken block sits beside a glowstone buried in stone, so its cell must go from dark to
 * lit. Records how many client ticks the cell stays dark in the client's own light and in the colors that RGB
 * mode receives from the server.
 */
public final class DigProbe {

    private static final String P = "pulsar.loadTest.";
    private final int rounds = Integer.getInteger(P + "digRounds", 20);
    private final Path out = Paths.get(System.getProperty(P + "out", "pulsar-load-result.json"));
    private final String label = System.getProperty(P + "label", "dig");
    // "dynamic": no light source in the world; the player holds a torch and digs within its reach.
    private final boolean dynamic = "dynamic".equals(System.getProperty(P + "digLight"));
    private final List<Integer> scalarLag = new ArrayList<>(), colorLag = new ArrayList<>();
    private boolean launched, done;
    private int menuTicks, tick, phaseTick, round;
    private int phase; // 0 wait for world, 1 built, 2 dug and watching, 3 restoring
    private BlockPos glow, target;
    private int scalarAt, colorAt, firstColor, corrected;

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc.world;
        if (event.phase != TickEvent.Phase.END || this.done)
            return;
        if (world == null) {
            if (!this.launched && mc.currentScreen != null
                && (mc.currentScreen instanceof GuiMainMenu || this.menuTicks++ > 100)) {
                this.launched = true;
                mc.gameSettings.pauseOnLostFocus = false;
                WorldSettings settings = new WorldSettings(1L, GameType.CREATIVE, false, false, WorldType.FLAT);
                settings.enableCommands();
                String save = "pulsar-dig-" + System.currentTimeMillis();
                mc.launchIntegratedServer(save, save, settings);
            }
            return;
        }
        if (mc.player == null || mc.getIntegratedServer() == null)
            return;
        this.tick++;
        switch (this.phase) {
            case 0 -> {
                if (this.tick < 100)
                    return;
                BlockPos base = new BlockPos(mc.player).add(4, 6, 0);
                this.glow = base;
                this.target = this.dynamic ? base.add(-2, 0, 0) : base.west();
                java.util.UUID self = mc.player.getUniqueID();
                this.onServer(server -> {
                    for (BlockPos pos : BlockPos.getAllInBox(base.add(-2, -2, -2), base.add(2, 2, 2)))
                        server.setBlockState(pos, Blocks.STONE.getDefaultState(), 3);
                    if (this.dynamic)
                        server.getPlayerEntityByUUID(self).setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND,
                            new net.minecraft.item.ItemStack(Blocks.TORCH));
                    else
                        server.setBlockState(base, Blocks.GLOWSTONE.getDefaultState(), 3);
                });
                this.next(1);
            }
            case 1, 3 -> {
                // Let the build or the restored stone, and its light, settle on both sides.
                // An odd wait, so rounds fall on different ticks of any periodic refresh.
                if (this.tick - this.phaseTick < 43)
                    return;
                if (world.getBlockState(this.target).getBlock() != Blocks.STONE
                    || !this.dynamic && world.getBlockState(this.glow).getBlock() != Blocks.GLOWSTONE) {
                    if (this.tick - this.phaseTick > 400)
                        this.finish("setup never reached the client");
                    return;
                }
                BlockPos dug = this.target;
                // The same call the game makes when the player finishes breaking a block.
                mc.playerController.onPlayerDestroyBlock(dug);
                this.onServer(server -> server.setBlockToAir(dug));
                this.scalarAt = this.colorAt = -1;
                this.firstColor = -1;
                this.next(2);
                this.watch(world);
            }
            case 2 -> this.watch(world);
            default -> {}
        }
    }

    private void watch(World world) {
        int waited = this.tick - this.phaseTick;
        if (this.scalarAt < 0 && (this.dynamic || world.getLightFor(EnumSkyBlock.BLOCK, this.target) >= 13))
            this.scalarAt = waited;
        int color = this.dynamic ? dynamicLight(this.target) : color(this.target);
        if (this.firstColor < 0 && color > 0)
            this.firstColor = color;
        if (this.colorAt < 0 && color != 0)
            this.colorAt = waited;
        // Keep watching long enough for the server's own light to replace the prediction.
        if (waited >= 20) {
            this.scalarLag.add(this.scalarAt < 0 ? 999 : this.scalarAt);
            this.colorLag.add(this.colorAt < 0 ? 999 : this.colorAt);
            System.out.println("[PulsarLoad] dig round " + this.round + " scalar=" + this.scalarAt + " color="
                + this.colorAt + " first=" + Integer.toHexString(this.firstColor) + " settled="
                + Integer.toHexString(color));
            if (color != this.firstColor)
                this.corrected++;
            if (++this.round >= this.rounds) {
                this.finish(null);
                return;
            }
            BlockPos dug = this.target;
            this.onServer(server -> server.setBlockState(dug, Blocks.STONE.getDefaultState(), 3));
            this.next(3);
        }
    }

    private void next(int phase) {
        this.phase = phase;
        this.phaseTick = this.tick;
    }

    private void onServer(java.util.function.Consumer<WorldServer> action) {
        var server = Minecraft.getMinecraft().getIntegratedServer();
        server.addScheduledTask(() -> action.accept(server.getWorld(0)));
    }

    /** The server-sent block color of a cell, 0 while it is black or not yet received. Reflection: optional mod. */
    private static int color(BlockPos pos) {
        try {
            Class<?> client = Class.forName("com.sumirelabs.pulsar.rgb.RgbClient");
            var views = client.getDeclaredField("VIEWS");
            views.setAccessible(true);
            var keyOf = client.getDeclaredMethod("viewKey", int.class, int.class);
            keyOf.setAccessible(true);
            Object view = ((Map<?, ?>) views.get(null)).get(keyOf.invoke(null, pos.getX() >> 4, pos.getZ() >> 4));
            if (view == null)
                return 0;
            var rgbOf = view.getClass().getDeclaredMethod("rgb");
            rgbOf.setAccessible(true);
            Object rgb = rgbOf.invoke(view);
            if (rgb == null)
                return 0;
            return (int) rgb.getClass().getMethod("get", int.class, int.class, int.class)
                .invoke(rgb, pos.getX(), pos.getY(), pos.getZ());
        } catch (ReflectiveOperationException | LinkageError absent) {
            return -1;
        }
    }

    /** The dynamic light reaching a cell, 0 while dark. Reflection: optional mod. */
    private static int dynamicLight(BlockPos pos) {
        try {
            return (int) Class.forName("com.sumirelabs.pulsar.dynamic.DynamicLightClient")
                .getMethod("sample", int.class, int.class, int.class).invoke(null, pos.getX(), pos.getY(), pos.getZ());
        } catch (ReflectiveOperationException | LinkageError absent) {
            return -1;
        }
    }

    private void finish(String failure) {
        this.done = true;
        int[] scalar = this.scalarLag.stream().mapToInt(Integer::intValue).sorted().toArray();
        int[] color = this.colorLag.stream().mapToInt(Integer::intValue).sorted().toArray();
        String json = String.format(Locale.ROOT,
            "{\"label\":\"%s\",\"scenario\":\"dig-client\",\"rounds\":%d,\"failure\":\"%s\",\"scalarLagP50Ticks\":%d,"
                + "\"scalarLagMaxTicks\":%d,\"colorLagP50Ticks\":%d,\"colorLagMaxTicks\":%d,\"corrected\":%d}",
            this.label, scalar.length, failure == null ? "" : failure, mid(scalar), last(scalar), mid(color),
            last(color), this.corrected);
        System.out.println("[PulsarLoad] DIG RESULT " + json);
        try {
            Files.writeString(this.out, json + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.out.println("[PulsarLoad] could not write " + this.out + ": " + e);
        }
        Minecraft.getMinecraft().shutdown();
    }

    private static int mid(int[] sorted) {
        return sorted.length == 0 ? -1 : sorted[sorted.length / 2];
    }

    private static int last(int[] sorted) {
        return sorted.length == 0 ? -1 : sorted[sorted.length - 1];
    }

}
