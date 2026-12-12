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

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.init.Blocks;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Client half of the toggle scenario. Samples one cell per chunk of the toggled
 * glowstone floor every client tick and records how long block light takes to
 * agree with the block the client already shows, and how often some chunks
 * agree while others do not (visible chunk-shaped patches).
 */
public final class ClientProbe {

    private static final String P = "pulsar.loadTest.";

    private static final class Sample {

        final BlockPos block;
        final BlockPos air;
        Boolean shown;
        int shownTick;
        boolean consistent = true;
        Sample(BlockPos block) {
            this.block = block;
            this.air = block.up();
        }

    }

    private final List<Sample> samples = new ArrayList<>();
    private final List<Integer> lags = new ArrayList<>();
    private final int toggles = Integer.getInteger(P + "clientToggles", 20);
    private final Path out = Paths.get(System.getProperty(P + "out", "pulsar-load-result.json"));
    private final String label = System.getProperty(P + "label", "client");
    private int tick;
    private int observedToggles;
    private int mixedLightTicks;
    private int mixedBlockTicks;
    private int laggingTicks;
    private int screenshots;
    private boolean done;
    private static final boolean AUTO_WORLD = Boolean.getBoolean(P + "autoWorld");
    private boolean launched;
    private int menuTicks;

    public ClientProbe() {
        // One sample per chunk overlapped by the floor, at the cell nearest the chunk centre.
        for (int cx = ToggleFloor.MIN >> 4; cx <= ToggleFloor.MAX >> 4; cx++)
            for (int cz = ToggleFloor.MIN >> 4; cz <= ToggleFloor.MAX >> 4; cz++) {
                int x = Math.max(ToggleFloor.MIN, Math.min(ToggleFloor.MAX, (cx << 4) + 8));
                int z = Math.max(ToggleFloor.MIN, Math.min(ToggleFloor.MAX, (cz << 4) + 8));
                this.samples.add(new Sample(new BlockPos(x, ToggleFloor.Y, z)));
            }
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc.world;
        if (event.phase == TickEvent.Phase.END && !this.done && world == null && AUTO_WORLD && !this.launched
            && mc.currentScreen != null && (mc.currentScreen instanceof GuiMainMenu || this.menuTicks++ > 100)) {
            // Modpack run without a dedicated server: open a fresh flat world so the integrated server drives the floor.
            this.launched = true;
            // The window is usually in the background; a pause menu would stop the integrated server.
            mc.gameSettings.pauseOnLostFocus = false;
            WorldSettings settings = new WorldSettings(1L, GameType.SPECTATOR, false, false, WorldType.FLAT);
            settings.enableCommands();
            String save = "pulsar-load-" + System.currentTimeMillis();
            System.out.println("[PulsarLoad] creating world " + save);
            mc.launchIntegratedServer(save, save, settings);
            return;
        }
        if (event.phase != TickEvent.Phase.END || this.done || world == null || mc.player == null)
            return;
        this.tick++;
        int lit = 0, unlit = 0, on = 0, off = 0, lagging = 0;
        boolean toggled = false;
        for (Sample sample : this.samples) {
            if (!world.isBlockLoaded(sample.block))
                return;
            boolean shown = world.getBlockState(sample.block).getBlock() == Blocks.GLOWSTONE;
            if (sample.shown == null || sample.shown != shown) {
                if (sample.shown != null)
                    toggled = true;
                sample.shown = shown;
                sample.shownTick = this.tick;
                sample.consistent = false;
            }
            int light = world.getLightFor(EnumSkyBlock.BLOCK, sample.air);
            boolean agrees = shown ? light >= 14 : light <= 1;
            if (!sample.consistent && agrees) {
                sample.consistent = true;
                if (this.observedToggles > 0)
                    this.lags.add(this.tick - sample.shownTick);
            }
            if (shown)
                on++;
            else
                off++;
            if (agrees)
                lit++;
            else {
                unlit++;
                lagging++;
            }
        }
        if (toggled)
            this.observedToggles++;
        if (this.observedToggles == 0)
            return;
        if (lagging > 0)
            this.laggingTicks++;
        // Some chunks already show matching light while others still do not.
        boolean mixedLight = lit > 0 && unlit > 0;
        if (mixedLight)
            this.mixedLightTicks++;
        if (on > 0 && off > 0) {
            this.mixedBlockTicks++;
            StringBuilder grid = new StringBuilder();
            for (Sample sample : this.samples)
                grid.append(sample.shown ? '#' : '.');
            System.out.println("[PulsarLoad] mixed tick " + this.tick + " " + grid);
        }
        if (mixedLight && this.screenshots < 4 && Boolean.getBoolean(P + "screenshots")) {
            ScreenShotHelper.saveScreenshot(mc.gameDir, this.label + "-" + this.screenshots++ + ".png",
                mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
        }
        if (this.observedToggles > this.toggles)
            this.finish();
    }

    private void finish() {
        this.done = true;
        int[] sorted = this.lags.stream().mapToInt(Integer::intValue).sorted().toArray();
        String json = String.format(Locale.ROOT,
            "{\"label\":\"%s\",\"scenario\":\"toggle-client\",\"samples\":%d,\"toggles\":%d,\"lagP50Ticks\":%d,"
                + "\"lagP95Ticks\":%d,\"lagMaxTicks\":%d,\"laggingTicks\":%d,\"mixedLightTicks\":%d,\"mixedBlockTicks\":%d,"
                + "\"observedTicks\":%d}",
            this.label, this.samples.size(), this.observedToggles - 1,
            sorted.length == 0 ? -1 : sorted[sorted.length / 2],
            sorted.length == 0 ? -1 : sorted[Math.min(sorted.length - 1, (int) (sorted.length * 0.95))],
            sorted.length == 0 ? -1 : sorted[sorted.length - 1], this.laggingTicks, this.mixedLightTicks,
            this.mixedBlockTicks, this.tick);
        System.out.println("[PulsarLoad] CLIENT RESULT " + json);
        try {
            Files.writeString(this.out, json + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.out.println("[PulsarLoad] could not write " + this.out + ": " + e);
        }
        Minecraft.getMinecraft().shutdown();
    }

}
