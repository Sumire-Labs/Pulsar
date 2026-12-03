/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.playtest;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.rgb.RgbClient;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.NonNullList;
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
 * Single-player check that GregTech blocks take the same RGB light color as stone. A row of GregTech blocks (single
 * machines, multiblock controllers and casings, a fluid pipe and a cable) is placed in a stone wall, and each is compared
 * with the stone directly above it, first under glowstone, then under a sea lantern. Enabled with
 * {@code -Dpulsar.playTestCcl=true}; creates and replaces the save {@code pulsar-ccl-tint}.
 */
@Mod(modid = "pulsar_ccl_tint_test", name = "Pulsar CCL tint test", version = "1", clientSideOnly = true, dependencies = "required-after:pulsar;after:gregtech", acceptableRemoteVersions = "*")
public final class CclTintObserver {

    private static final Logger LOG = LogManager.getLogger("PulsarCclTint");
    private static final String SAVE = "pulsar-ccl-tint";
    private static final int PATCH = 12, STABLE_TICKS = 8;
    // Instead of measuring, builds a torch-lit sandstone cellar of GregTech machines like the original report and saves
    // one screenshot, pulsar-ccl-scene.png.
    private static final boolean SCENE = Boolean.getBoolean("pulsar.playTestCclScene");

    /** How a target is placed: a GregTech machine id, a block variant, or the first material of a pipe block. */
    private enum Kind {
        MACHINE, VARIANT, PIPE
    }

    private record Target(String label, Kind kind, String spec, String prefer) {
    }

    // One per column x = -4..4 of the far wall.
    private static final Target[] TARGETS = {
        new Target("hull.lv", Kind.MACHINE, "gregtech:hull.lv", null),
        new Target("macerator.lv", Kind.MACHINE, "gregtech:macerator.lv", null),
        new Target("ebf controller", Kind.MACHINE, "gregtech:electric_blast_furnace", null),
        new Target("steam grinder controller", Kind.MACHINE, "gregtech:steam_grinder", null),
        new Target("bronze casing", Kind.VARIANT, "gregtech:metal_casing", "bronze_bricks"),
        new Target("steel casing", Kind.VARIANT, "gregtech:metal_casing", "steel_solid"),
        new Target("bronze hull", Kind.VARIANT, "gregtech:steam_casing", "bronze_hull"),
        new Target("fluid pipe", Kind.PIPE, "gregtech:fluid_pipe_large", null),
        new Target("cable", Kind.PIPE, "gregtech:cable_hex", null),
    };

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

    // Packs may move a new player after joining, so the room is built where the player settles.
    private BlockPos origin = BlockPos.ORIGIN, lamp, lastPos;
    private final List<BlockPos> targets = new ArrayList<>(), references = new ArrayList<>();
    private Stage stage = Stage.START;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(PATCH * PATCH * 4);
    private final FloatBuffer model = BufferUtils.createFloatBuffer(16),
        projection = BufferUtils.createFloatBuffer(16), screen = BufferUtils.createFloatBuffer(3);
    private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
    private int lastTick = -1, count, settle;
    private double[][] sumTarget, sumReference;
    private Color[] warmTarget, warmReference;
    private long nextStatus;

    @Mod.EventHandler
    public void initialize(FMLInitializationEvent event) {
        if (!Boolean.getBoolean("pulsar.playTestCcl"))
            return;
        if (!RgbMixinSelection.rgbEnabled())
            throw new IllegalStateException("Set Pulsar's lighting mode to RGB for the CCL tint test");
        MinecraftForge.EVENT_BUS.register(this);
        resetSums();
        LOG.info("PULSAR_CCL_READY targets={}", TARGETS.length);
        if (SCENE)
            try { // a larger window for a readable screenshot
                org.lwjgl.opengl.Display.setDisplayMode(new org.lwjgl.opengl.DisplayMode(1600, 900));
            } catch (Exception | LinkageError e) {
                LOG.warn("PULSAR_CCL_SCENE window size unchanged", e);
            }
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
        lamp = origin.add(0, 3, 4); // above the line of sight to every face
        for (int i = 0; i < TARGETS.length; i++) {
            targets.add(origin.add(i - 4, 1, 6));
            references.add(origin.add(i - 4, 2, 6)); // stone wall directly above
        }
        int dimension = mc.player.dimension;
        MinecraftServer server = mc.getIntegratedServer();
        server.addScheduledTask(() -> {
            if (SCENE)
                buildScene(server, dimension);
            else
                build(server, dimension);
        });
        stage = Stage.WARM;
        settle = 0;
    }

    private void build(MinecraftServer server, int dimension) {
        WorldServer world = server.getWorld(dimension);
        world.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
        world.setWorldTime(18000);
        for (BlockPos pos : BlockPos.getAllInBoxMutable(origin.add(-5, -1, -4), origin.add(5, 5, 7))) {
            int x = pos.getX() - origin.getX(), y = pos.getY() - origin.getY(), z = pos.getZ() - origin.getZ();
            boolean wall = Math.abs(x) == 5 || y == -1 || y == 5 || z == -4 || z >= 6; // z = 7 seals the gaps around pipes
            world.setBlockState(pos, (wall ? Blocks.STONE : Blocks.AIR).getDefaultState());
        }
        world.setBlockState(lamp, Blocks.GLOWSTONE.getDefaultState());
        EntityPlayerMP player = server.getPlayerList().getPlayers().get(0);
        for (int i = 0; i < TARGETS.length; i++) {
            BlockPos pos = targets.get(i);
            try {
                place(server, world, player, TARGETS[i], pos);
            } catch (RuntimeException e) {
                LOG.warn("PULSAR_CCL_PLACE_FAILED {}", TARGETS[i].label(), e);
            }
            LOG.info("PULSAR_CCL_PLACED {} at {} state={} tile={}", TARGETS[i].label(), pos, world.getBlockState(pos),
                world.getTileEntity(pos));
        }
        player.setGameType(GameType.SPECTATOR);
        player.connection.setPlayerLocation(origin.getX() + .5, origin.getY(), origin.getZ() + .5, 0, 0);
        LOG.info("PULSAR_CCL_BUILT origin={} dimension={}", origin, dimension);
    }

    private static void place(MinecraftServer server, WorldServer world, EntityPlayerMP player, Target target,
        BlockPos pos) {
        switch (target.kind()) {
            case MACHINE -> server.getCommandManager().executeCommand(server,
                String.format(Locale.ROOT, "setblock %d %d %d gregtech:machine 0 replace {MetaId:\"%s\"}", pos.getX(),
                    pos.getY(), pos.getZ(), target.spec()));
            case VARIANT -> {
                Block block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(target.spec()));
                if (block == null)
                    throw new IllegalStateException("missing block " + target.spec());
                IBlockState chosen = null;
                for (IBlockState state : block.getBlockState().getValidStates())
                    if (state.toString().contains("=" + target.prefer() + ",")
                        || state.toString().contains("=" + target.prefer() + "]")) {
                        chosen = state;
                        break;
                    }
                if (chosen == null)
                    throw new IllegalStateException("no variant " + target.prefer() + " in " + target.spec());
                world.setBlockState(pos, chosen);
            }
            case PIPE -> {
                Block block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(target.spec()));
                if (block == null || block == Blocks.AIR) {
                    StringBuilder names = new StringBuilder();
                    for (ResourceLocation name : ForgeRegistries.BLOCKS.getKeys())
                        if (name.getNamespace().equals("gregtech")
                            && (name.getPath().contains("pipe") || name.getPath().contains("cable")))
                            names.append(' ').append(name);
                    throw new IllegalStateException("missing block " + target.spec() + "; have" + names);
                }
                NonNullList<ItemStack> stacks = NonNullList.create();
                block.getSubBlocks(CreativeTabs.SEARCH, stacks);
                ItemStack stack = stacks.isEmpty() ? ItemStack.EMPTY : stacks.get(0);
                if (!(stack.getItem() instanceof ItemBlock item))
                    throw new IllegalStateException("no pipe item for " + block.getRegistryName());
                IBlockState state = block.getStateForPlacement(world, pos, EnumFacing.NORTH, .5f, .5f, .5f,
                    item.getMetadata(stack.getMetadata()), player, EnumHand.MAIN_HAND);
                LOG.info("PULSAR_CCL_PIPE {} item={}", block.getRegistryName(), stack.getDisplayName());
                item.placeBlockAt(stack.copy(), player, world, pos, EnumFacing.NORTH, .5f, .5f, .5f, state);
            }
        }
    }

    private static final String[] SCENE_MACHINES = {"hull.lv", "macerator.lv", "electric_furnace.lv", "compressor.lv",
        "extractor.lv", "wiremill.lv", "bender.lv", "lathe.lv", "assembler.lv", "chemical_reactor.lv",
        "centrifuge.lv", "electrolyzer.lv", "macerator.mv"};

    /** A closed sandstone cellar lit only by torches, with single machines, two multiblocks, pipes and cables. */
    private void buildScene(MinecraftServer server, int dimension) {
        WorldServer world = server.getWorld(dimension);
        world.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
        world.setWorldTime(18000);
        for (BlockPos pos : BlockPos.getAllInBoxMutable(origin.add(-11, -2, -3), origin.add(11, 7, 17))) {
            int x = pos.getX() - origin.getX(), y = pos.getY() - origin.getY(), z = pos.getZ() - origin.getZ();
            boolean wall = Math.abs(x) == 11 || y == 7 || y == -2 || z == -3 || z == 17; // sandstone holds the sand up
            world.setBlockState(pos, (y == -1 ? Blocks.SAND : wall ? Blocks.SANDSTONE : Blocks.AIR).getDefaultState());
        }
        EntityPlayerMP player = server.getPlayerList().getPlayers().get(0);
        // Two rows of single machines along the back wall, fronts facing the camera.
        for (int i = 0; i < SCENE_MACHINES.length; i++)
            for (int y = 0; y < 2; y++)
                scenePlace(server, world, player,
                    new Target("", Kind.MACHINE, "gregtech:" + SCENE_MACHINES[(i + y * 5) % SCENE_MACHINES.length],
                        null),
                    origin.add(6 - i, y, 15));
        // A bronze steam multiblock on the left and an electric blast furnace on the right.
        for (BlockPos pos : BlockPos.getAllInBoxMutable(origin.add(5, 0, 9), origin.add(8, 2, 11)))
            scenePlace(server, world, player, new Target("", Kind.VARIANT, "gregtech:metal_casing", "bronze_bricks"),
                pos.toImmutable());
        scenePlace(server, world, player, new Target("", Kind.MACHINE, "gregtech:steam_grinder", null),
            origin.add(6, 1, 9));
        for (BlockPos pos : BlockPos.getAllInBoxMutable(origin.add(-8, 0, 9), origin.add(-6, 3, 11))) {
            int y = pos.getY() - origin.getY();
            scenePlace(server, world, player, y == 1 || y == 2
                ? new Target("", Kind.VARIANT, "gregtech:wire_coil", "cupronickel")
                : new Target("", Kind.VARIANT, "gregtech:metal_casing", "invar_heatproof"), pos.toImmutable());
        }
        scenePlace(server, world, player, new Target("", Kind.MACHINE, "gregtech:electric_blast_furnace", null),
            origin.add(-7, 0, 9));
        scenePlace(server, world, player, new Target("", Kind.VARIANT, "gregtech:steam_casing", "bronze_hull"),
            origin.add(4, 0, 9));
        scenePlace(server, world, player, new Target("", Kind.VARIANT, "gregtech:metal_casing", "steel_solid"),
            origin.add(-5, 0, 9));
        // A pipe and a cable running across the floor.
        for (int x = -4; x <= 4; x++) {
            scenePlace(server, world, player, new Target("", Kind.PIPE, "gregtech:fluid_pipe_normal", null),
                origin.add(x, 0, 7));
            scenePlace(server, world, player, new Target("", Kind.PIPE, "gregtech:cable_single", null),
                origin.add(x, 0, 12));
        }
        for (BlockPos torch : new BlockPos[]{origin.add(-3, 0, 4), origin.add(3, 0, 4), origin.add(0, 0, 10),
            origin.add(-3, 0, 13), origin.add(3, 0, 13), origin.add(9, 0, 6), origin.add(-9, 0, 6)})
            world.setBlockState(torch, Blocks.TORCH.getDefaultState());
        player.setGameType(GameType.SPECTATOR);
        player.connection.setPlayerLocation(origin.getX() + .5, origin.getY() + 2, origin.getZ() + 5.5, 0, 12);
        LOG.info("PULSAR_CCL_SCENE_BUILT origin={}", origin);
    }

    private static void scenePlace(MinecraftServer server, WorldServer world, EntityPlayerMP player, Target target,
        BlockPos pos) {
        try {
            place(server, world, player, target, pos);
        } catch (RuntimeException e) {
            LOG.warn("PULSAR_CCL_PLACE_FAILED {} {}", target.spec(), target.prefer(), e);
        }
    }

    private void captureScene(Minecraft mc) {
        if (mc.currentScreen != null || !RgbClient.active()) {
            waitFor("scene with no menu open");
            return;
        }
        mc.gameSettings.hideGUI = true;
        if (Math.abs(mc.player.rotationPitch - 12) > .5 || Math.abs(mc.player.posX - origin.getX() - .5) > .05
            || Math.abs(mc.player.posZ - origin.getZ() - 5.5) > .05
            || Math.abs(mc.player.posY - origin.getY() - 2) > .05
            || mc.world.getBlockState(origin.add(0, 0, 10)).getBlock() != Blocks.TORCH) {
            settle = 0;
            waitFor(String.format(Locale.ROOT, "camera in the scene: at %.2f %.2f %.2f pitch %.1f, origin %s, torch %s",
                mc.player.posX, mc.player.posY, mc.player.posZ, mc.player.rotationPitch, origin,
                mc.world.getBlockState(origin.add(0, 0, 10))));
            return;
        }
        if (settle++ < 300) // let tile entities arrive and chunks rebuild
            return;
        net.minecraft.util.ScreenShotHelper.saveScreenshot(mc.gameDir, "pulsar-ccl-scene.png", mc.displayWidth,
            mc.displayHeight, mc.getFramebuffer());
        LOG.info("PULSAR_CCL_SCENE_SAVED");
        stage = Stage.DONE;
        if (!Boolean.getBoolean("pulsar.playTestCclKeepOpen"))
            mc.shutdown();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void observe(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (stage != Stage.WARM && stage != Stage.COOL || mc.player == null || mc.world == null
            || mc.player.ticksExisted == lastTick)
            return;
        lastTick = mc.player.ticksExisted;
        if (SCENE) {
            captureScene(mc);
            return;
        }
        Block expectedLamp = stage == Stage.WARM ? Blocks.GLOWSTONE : Blocks.SEA_LANTERN;
        if (mc.world.getBlockState(lamp).getBlock() != expectedLamp || !RgbClient.active() || mc.currentScreen != null
            || Math.abs(mc.player.posX - origin.getX() - .5) > .05
            || Math.abs(mc.player.posZ - origin.getZ() - .5) > .05
            || Math.abs(mc.player.rotationPitch) > .5) {
            waitFor("lamp " + expectedLamp.getRegistryName() + " and fixed camera");
            return;
        }
        if (settle++ < 100) // let the chunk and tile entities arrive and rebuild after each edit
            return;
        int n = TARGETS.length;
        Color[] target = new Color[n], reference = new Color[n];
        for (int i = 0; i < n; i++) {
            target[i] = read(mc, event.getPartialTicks(), targets.get(i));
            reference[i] = read(mc, event.getPartialTicks(), references.get(i));
            if (target[i] == null || reference[i] == null) {
                waitFor("visible faces of " + TARGETS[i].label() + " " + why);
                return;
            }
        }
        for (int i = 0; i < n; i++) {
            add(sumTarget[i], target[i]);
            add(sumReference[i], reference[i]);
        }
        if (++count < STABLE_TICKS)
            return;
        for (int i = 0; i < n; i++) {
            target[i] = average(sumTarget[i], count);
            reference[i] = average(sumReference[i], count);
            LOG.info("PULSAR_CCL_{} {} target[{}] stone[{}]", stage, TARGETS[i].label(), target[i], reference[i]);
        }
        count = 0;
        resetSums();
        net.minecraft.util.ScreenShotHelper.saveScreenshot(mc.gameDir,
            "pulsar-ccl-" + stage.name().toLowerCase(Locale.ROOT) + ".png",
            mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
        if (stage == Stage.WARM) {
            warmTarget = target;
            warmReference = reference;
            stage = Stage.COOL;
            settle = 0;
            MinecraftServer server = mc.getIntegratedServer();
            server.addScheduledTask(
                () -> server.getWorld(mc.player.dimension).setBlockState(lamp, Blocks.SEA_LANTERN.getDefaultState()));
            return;
        }
        // A pixel is texture times light, so the cool/warm ratio of each channel cancels the texture (bronze has
        // almost no blue). Relative to red, that ratio is how far the light color moved; a block lit like the stone
        // above it moves as far as the stone. Channels the texture lacks are skipped.
        boolean all = true;
        for (int i = 0; i < n; i++) {
            double[] targetShift = shift(warmTarget[i], target[i]), stoneShift = shift(warmReference[i], reference[i]);
            // Under the warm lamp the blue channel is usually black, so green alone may carry the comparison.
            boolean pass = stoneShift[0] > 1.3 || stoneShift[1] > 1.5;
            int used = 0;
            for (int c = 0; c < 2; c++)
                if (!Double.isNaN(targetShift[c]) && !Double.isNaN(stoneShift[c])) {
                    used++;
                    pass &= Math.abs(Math.log(targetShift[c] / stoneShift[c])) < Math.log(1.3);
                }
            pass &= used > 0;
            all &= pass;
            LOG.info(String.format(Locale.ROOT,
                "PULSAR_CCL_RESULT %s %s green shift %.2f (stone %.2f) blue shift %.2f (stone %.2f)",
                pass ? "PASS" : "FAIL", TARGETS[i].label(), targetShift[0], stoneShift[0], targetShift[1],
                stoneShift[1]));
        }
        LOG.info("PULSAR_CCL_{}", all ? "PASS" : "FAIL");
        stage = Stage.DONE;
        if (!Boolean.getBoolean("pulsar.playTestCclKeepOpen"))
            mc.shutdown();
    }

    /** Mean color of a patch where a block's center projects, which is its nearest face from this camera. */
    private String why = "";
    private Color read(Minecraft mc, float partial, BlockPos pos) {
        var view = mc.getRenderViewEntity();
        double x = view.lastTickPosX + (view.posX - view.lastTickPosX) * partial;
        double y = view.lastTickPosY + (view.posY - view.lastTickPosY) * partial;
        double z = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partial;
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, model);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, projection);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        // The block center, not the face center, so thin pipes are measured on their own front face.
        if (!project((float) (pos.getX() + .5 - x), (float) (pos.getY() + .5 - y), (float) (pos.getZ() + .5 - z))) {
            why = "behind camera";
            return null;
        }
        int sx = Math.round(screen.get(0)), sy = Math.round(screen.get(1));
        why = String.format(Locale.ROOT, "%s at %d,%d of %dx%d", pos, sx, sy, mc.displayWidth, mc.displayHeight);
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
    /** Green and blue cool/warm ratios relative to red's; NaN where the warm channel is too dark to divide. */
    private static double[] shift(Color warm, Color cool) {
        double red = cool.red / warm.red;
        return new double[]{warm.green < 4 ? Double.NaN : cool.green / warm.green / red,
            warm.blue < 4 ? Double.NaN : cool.blue / warm.blue / red};
    }
    private void resetSums() {
        sumTarget = new double[TARGETS.length][3];
        sumReference = new double[TARGETS.length][3];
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
