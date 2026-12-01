/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.playtest;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Locale;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.rgb.RgbClient;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

/**
 * Single-player check that a GregTech machine drawn through CodeChickenLib takes the same RGB light color as a stone
 * block beside it. A warm lamp is measured first, then a cool one; both faces must shift toward blue together.
 * Enabled with {@code -Dpulsar.playTestCcl=true}; creates and replaces the save {@code pulsar-ccl-tint}.
 */
@Mod(modid = "pulsar_ccl_tint_test", name = "Pulsar CCL tint test", version = "1", clientSideOnly = true, dependencies = "required-after:pulsar;after:gregtech", acceptableRemoteVersions = "*")
public final class CclTintObserver {

    private static final Logger LOG = LogManager.getLogger("PulsarCclTint");
    private static final String SAVE = "pulsar-ccl-tint";
    // Packs may move a new player after joining, so the room is built where the player settles.
    private BlockPos origin = BlockPos.ORIGIN, lamp, stonePos, machinePos, lastPos;
    private static final int PATCH = 12, STABLE_TICKS = 8;
    private static final String HULL = System.getProperty("pulsar.playTestCclMachine", "gregtech:hull.lv");

    private record Color(double red, double green, double blue) {

        double blueRed() {
            return blue / Math.max(1, red);
        }
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "R=%.1f G=%.1f B=%.1f b/r=%.3f", red, green, blue, blueRed());
        }

    }
    private enum Stage {
        START, BUILD, WARM, COOL, DONE
    }

    private Stage stage = Stage.START;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(PATCH * PATCH * 4);
    private final FloatBuffer model = BufferUtils.createFloatBuffer(16),
        projection = BufferUtils.createFloatBuffer(16), screen = BufferUtils.createFloatBuffer(3);
    private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
    private int lastTick = -1, count, settle;
    private double sumStone[] = new double[3], sumMachine[] = new double[3];
    private Color warmStone, warmMachine;
    private long nextStatus;

    @Mod.EventHandler
    public void initialize(FMLInitializationEvent event) {
        if (!Boolean.getBoolean("pulsar.playTestCcl"))
            return;
        if (!RgbMixinSelection.rgbEnabled())
            throw new IllegalStateException("Set Pulsar's lighting mode to RGB for the CCL tint test");
        MinecraftForge.EVENT_BUS.register(this);
        LOG.info("PULSAR_CCL_READY machine={}", HULL);
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END)
            return;
        Minecraft mc = Minecraft.getMinecraft();
        // Packs may replace the title screen class, so any menu shown after loading counts as the title screen.
        if (stage == Stage.START && mc.world == null && mc.currentScreen != null
            && (mc.currentScreen instanceof GuiMainMenu || settle++ > 100)) {
            stage = Stage.BUILD;
            settle = 0;
            deleteSave(new File(mc.gameDir, "saves/" + SAVE));
            WorldSettings settings = new WorldSettings(1L, GameType.SPECTATOR, false, false, WorldType.FLAT);
            settings.enableCommands();
            LOG.info("PULSAR_CCL_WORLD creating {}", SAVE);
            mc.launchIntegratedServer(SAVE, SAVE, settings);
            return;
        }
        if (stage != Stage.BUILD || mc.player == null || mc.getIntegratedServer() == null)
            return;
        BlockPos at = mc.player.getPosition();
        if (!at.equals(lastPos)) {
            lastPos = at;
            settle = 0;
        }
        if (settle++ < 200)
            return;
        origin = new BlockPos(at.getX(), 200, at.getZ());
        lamp = origin.add(0, 3, 4); // above the line of sight to both faces
        stonePos = origin.add(-1, 1, 6);
        machinePos = origin.add(1, 1, 6);
        int dimension = mc.player.dimension;
        MinecraftServer server = mc.getIntegratedServer();
        server.addScheduledTask(() -> build(server, dimension));
        stage = Stage.WARM;
        settle = 0;
    }

    private void build(MinecraftServer server, int dimension) {
        WorldServer world = server.getWorld(dimension);
        world.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
        world.setWorldTime(18000);
        for (BlockPos pos : BlockPos.getAllInBoxMutable(origin.add(-5, -1, -4), origin.add(5, 5, 6))) {
            int x = pos.getX() - origin.getX(), y = pos.getY() - origin.getY(), z = pos.getZ() - origin.getZ();
            boolean wall = Math.abs(x) == 5 || y == -1 || y == 5 || z == -4 || z == 6;
            world.setBlockState(pos, (wall ? Blocks.STONE : Blocks.AIR).getDefaultState());
        }
        world.setBlockState(lamp, Blocks.GLOWSTONE.getDefaultState());
        Block machine = ForgeRegistries.BLOCKS.getValue(new ResourceLocation("gregtech", "machine"));
        if (machine == null)
            throw new IllegalStateException("GregTech machine block is not installed");
        server.getCommandManager().executeCommand(server, String.format(Locale.ROOT,
            "setblock %d %d %d gregtech:machine 0 replace {MetaId:\"%s\"}", machinePos.getX(), machinePos.getY(),
            machinePos.getZ(), HULL));
        var player = server.getPlayerList().getPlayers().get(0);
        player.setGameType(GameType.SPECTATOR);
        player.connection.setPlayerLocation(origin.getX() + .5, origin.getY(), origin.getZ() + .5, 0, 0);
        LOG.info("PULSAR_CCL_BUILT origin={} dimension={} machineState={} tile={}", origin, dimension,
            world.getBlockState(machinePos), world.getTileEntity(machinePos));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void observe(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (stage != Stage.WARM && stage != Stage.COOL || mc.player == null || mc.world == null
            || mc.player.ticksExisted == lastTick)
            return;
        lastTick = mc.player.ticksExisted;
        var state = mc.world.getBlockState(machinePos);
        if (state.getBlock() != ForgeRegistries.BLOCKS.getValue(new ResourceLocation("gregtech", "machine"))
            || state.getRenderType() == EnumBlockRenderType.MODEL || mc.world.getTileEntity(machinePos) == null) {
            waitFor("GregTech machine at " + machinePos + " state=" + state);
            return;
        }
        Block expectedLamp = stage == Stage.WARM ? Blocks.GLOWSTONE : Blocks.SEA_LANTERN;
        if (mc.world.getBlockState(lamp).getBlock() != expectedLamp || !RgbClient.active() || mc.currentScreen != null
            || Math.abs(mc.player.posX - origin.getX() - .5) > .05 || Math.abs(mc.player.posZ - origin.getZ() - .5) > .05
            || Math.abs(mc.player.rotationPitch) > .5) {
            waitFor("lamp " + expectedLamp.getRegistryName() + " and fixed camera");
            return;
        }
        if (settle++ < 60) // let the chunk rebuild after each edit
            return;
        Color stone = read(mc, event.getPartialTicks(), stonePos), machine = read(mc, event.getPartialTicks(), machinePos);
        if (stone == null || machine == null) {
            waitFor("visible stone and machine faces " + why);
            return;
        }
        add(sumStone, stone);
        add(sumMachine, machine);
        if (++count < STABLE_TICKS)
            return;
        stone = average(sumStone, count);
        machine = average(sumMachine, count);
        count = 0;
        sumStone = new double[3];
        sumMachine = new double[3];
        LOG.info("PULSAR_CCL_{} stone[{}] machine[{}] {}", stage, stone, machine, why);
        net.minecraft.util.ScreenShotHelper.saveScreenshot(mc.gameDir, "pulsar-ccl-" + stage.name().toLowerCase(Locale.ROOT) + ".png",
            mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
        if (stage == Stage.WARM) {
            warmStone = stone;
            warmMachine = machine;
            stage = Stage.COOL;
            settle = 0;
            MinecraftServer server = mc.getIntegratedServer();
            server.addScheduledTask(
                () -> server.getWorld(mc.player.dimension).setBlockState(lamp, Blocks.SEA_LANTERN.getDefaultState()));
            return;
        }
        // The warm ratio is near zero, so compare differences: each light must tint both faces alike, and the cool
        // light must move both toward blue.
        double warmGap = Math.abs(warmMachine.blueRed() - warmStone.blueRed()),
            coolGap = Math.abs(machine.blueRed() - stone.blueRed()),
            stoneRise = stone.blueRed() - warmStone.blueRed(), machineRise = machine.blueRed() - warmMachine.blueRed();
        boolean pass = warmGap < .25 && coolGap < .25 && stoneRise > .4 && machineRise > .4;
        LOG.info(String.format(Locale.ROOT,
            "PULSAR_CCL_%s warmGap=%.3f coolGap=%.3f stoneRise=%.3f machineRise=%.3f", pass ? "PASS" : "FAIL",
            warmGap, coolGap, stoneRise, machineRise));
        stage = Stage.DONE;
        if (!Boolean.getBoolean("pulsar.playTestCclKeepOpen"))
            mc.shutdown();
    }

    /** Mean color of a patch at the center of a block's north face, if that face is what the pixels show. */
    private String why = "";
    private Color read(Minecraft mc, float partial, BlockPos pos) {
        var view = mc.getRenderViewEntity();
        double x = view.lastTickPosX + (view.posX - view.lastTickPosX) * partial;
        double y = view.lastTickPosY + (view.posY - view.lastTickPosY) * partial;
        double z = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partial;
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, model);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, projection);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        if (!project((float) (pos.getX() + .5 - x), (float) (pos.getY() + .5 - y), (float) (pos.getZ() - z))) {
            why = "behind camera";
            return null;
        }
        int sx = Math.round(screen.get(0)), sy = Math.round(screen.get(1));
        why = String.format(Locale.ROOT, "%s at %d,%d of %dx%d viewport=%d,%d,%d,%d", pos, sx, sy, mc.displayWidth,
            mc.displayHeight, viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        if (sx - PATCH < 0 || sy - PATCH < 0 || sx + PATCH > mc.displayWidth || sy + PATCH > mc.displayHeight)
            return null;
        GL11.glReadPixels(sx - PATCH / 2, sy - PATCH / 2, PATCH, PATCH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        double red = 0, green = 0, blue = 0;
        for (int i = 0; i < PATCH * PATCH * 4; i += 4) {
            red += pixels.get(i) & 255;
            green += pixels.get(i + 1) & 255;
            blue += pixels.get(i + 2) & 255;
        }
        double area = PATCH * PATCH;
        return new Color(red / area, green / area, blue / area);
    }

    /** Object to window coordinates, as gluProject computes them. */
    private boolean project(float x, float y, float z) {
        float[] eye = new float[4], clip = new float[4], in = {x, y, z, 1};
        for (int r = 0; r < 4; r++)
            for (int c = 0; c < 4; c++)
                eye[r] += model.get(c * 4 + r) * in[c];
        for (int r = 0; r < 4; r++)
            for (int c = 0; c < 4; c++)
                clip[r] += projection.get(c * 4 + r) * eye[c];
        if (clip[3] <= 0)
            return false;
        screen.put(0, viewport.get(0) + viewport.get(2) * (clip[0] / clip[3] + 1) / 2);
        screen.put(1, viewport.get(1) + viewport.get(3) * (clip[1] / clip[3] + 1) / 2);
        screen.put(2, (clip[2] / clip[3] + 1) / 2);
        return true;
    }
    private static void add(double[] sum, Color color) {
        sum[0] += color.red;
        sum[1] += color.green;
        sum[2] += color.blue;
    }
    private static Color average(double[] sum, int count) {
        return new Color(sum[0] / count, sum[1] / count, sum[2] / count);
    }
    private void waitFor(String condition) {
        count = 0;
        long now = System.nanoTime();
        if (now >= nextStatus) {
            LOG.info("PULSAR_CCL_WAIT stage={} condition={}", stage, condition);
            nextStatus = now + 5_000_000_000L;
        }
    }
    private static void deleteSave(File file) {
        File[] children = file.listFiles();
        if (children != null)
            for (File child : children)
                deleteSave(child);
        file.delete();
    }

}
