/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.playtest;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Locale;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.core.RgbMixinSelection;
import com.sumirelabs.pulsar.rgb.CanonicalLightClient;
import com.sumirelabs.pulsar.rgb.RgbChunk;
import com.sumirelabs.pulsar.rgb.RgbClient;
import com.sumirelabs.pulsar.rgb.RgbSnapshot;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.init.Blocks;
import net.minecraft.init.MobEffects;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

/** Client-side observer for the dedicated-server stone-room play test. */
@Mod(modid = "pulsar_play_test", name = "Pulsar play test", version = "1", clientSideOnly = true, dependencies = "required-after:pulsar", acceptableRemoteVersions = "*")
public final class RoomObserver {

    private static final Logger LOG = LogManager.getLogger("PulsarPlayTest");
    private static final BlockPos LAMP = new BlockPos(6, 102, 11);
    private static final BlockPos SAMPLE = new BlockPos(8, 102, 12);
    private static final BlockPos WALL = new BlockPos(8, 102, 13);
    private static final int PATCH = 24, STABLE_TICKS = 6;
    private enum Stage {
        LIT, COOL, PASS
    }
    private record WallColor(double red, double green, double blue) {

        double luma() {
            return .2126 * red + .7152 * green + .0722 * blue;
        }
        double blueRedRatio() {
            return blue / Math.max(1, red);
        }

    }
    private Stage stage = Stage.LIT;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(PATCH * PATCH * 4);
    private final FloatBuffer depth = BufferUtils.createFloatBuffer(1);
    private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
    private boolean rgb, done, gregChecked;
    private int lastTick = -1, count;
    private double min, max, minRatio, maxRatio, sumRed, sumGreen, sumBlue;
    private WallColor warm, cool;
    private float litFov, litGamma;
    private int litWidth, litHeight;
    private NetHandlerPlayClient litConnection;
    private World litWorld;
    private long nextStatus;

    @Mod.EventHandler
    public void initialize(FMLInitializationEvent event) {
        String mode = System.getProperty("pulsar.playTest");
        if (mode == null)
            return;
        if (!"RGB".equals(mode) && !"SCALAR".equals(mode))
            throw new IllegalArgumentException("Expected -Dpulsar.playTest=SCALAR or RGB");
        rgb = "RGB".equals(mode);
        if (rgb != RgbMixinSelection.rgbEnabled())
            throw new IllegalStateException("Pulsar's selected lighting mode differs from " + mode);
        MinecraftForge.EVENT_BUS.register(this);
        LOG.info("PULSAR_PLAYTEST_READY mode={}", mode);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void observe(RenderWorldLastEvent event) {
        if (done)
            return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null || mc.world == null || mc.player.ticksExisted == lastTick)
            return;
        lastTick = mc.player.ticksExisted;
        if (warm != null && (mc.world != litWorld || mc.getConnection() != litConnection))
            throw new IllegalStateException("Play test changed world/connection between measurements");
        if (mc.getConnection() == null || mc.isIntegratedServerRunning()
            || mc.getConnection().getNetworkManager().isLocalChannel()
            || !CanonicalLightClient.active(mc.world) || rgb && (!RgbClient.active() || !RgbClient.skyActive())) {
            waitFor("TCP canonical light and negotiated channels");
            return;
        }
        if (mc.currentScreen != null || mc.gameSettings.thirdPersonView != 0 || mc.getRenderViewEntity() != mc.player
            || mc.player.isPotionActive(MobEffects.BLINDNESS) || mc.player.isPotionActive(MobEffects.NIGHT_VISION)
            || mc.world.provider.getDimension() != 0 || Math.abs(mc.player.posX - 8.5) > .025
            || Math.abs(mc.player.posY - 101) > .025 || Math.abs(mc.player.posZ - 8.5) > .025
            || Math.abs(MathHelper.wrapDegrees(mc.player.rotationYaw)) > .2 || Math.abs(mc.player.rotationPitch) > .2) {
            waitFor("fixed first-person room camera");
            return;
        }
        float partial = event.getPartialTicks();
        Vec3d eye = mc.player.getPositionEyes(partial);
        RayTraceResult hit = mc.world.rayTraceBlocks(eye, eye.add(mc.player.getLook(partial).scale(8)), false, true,
            false);
        if (event.getContext() != mc.renderGlobal || hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK
            || !WALL.equals(hit.getBlockPos()) || hit.sideHit != EnumFacing.NORTH
            || mc.world.getBlockState(WALL).getBlock() != Blocks.STONE || !mc.world.isAirBlock(SAMPLE)) {
            waitFor("central north face of the stone wall");
            return;
        }
        if (rgb && !gregChecked && Boolean.getBoolean("pulsar.playTestGregTech")) {
            checkGregLamp("red_lamp", 0xF00);
            checkGregLamp("blue_lamp", 0x00F);
            gregChecked = true;
            LOG.info("PULSAR_PLAYTEST_GREGTECH_PASS states=32");
        }
        boolean on = stage != Stage.PASS;
        int block = mc.world.getLightFor(EnumSkyBlock.BLOCK, SAMPLE);
        int sky = mc.world.getLightFor(EnumSkyBlock.SKY, SAMPLE);
        int sourceRgb = 0, sampleRgb = 0;
        if (rgb) {
            var chunk = (RgbChunk) mc.world.getChunk(SAMPLE);
            RgbSnapshot plane = chunk.pulsar$getRgbSnapshot();
            RgbSnapshot skyPlane = chunk.pulsar$getRgbSkySnapshot();
            if (plane == null || skyPlane == null || skyPlane.get(8, 102, 12) != 0) {
                waitFor("published RGB block and dark sky planes");
                return;
            }
            sourceRgb = plane.get(6, 102, 11);
            sampleRgb = plane.get(8, 102, 12);
        }
        Block expectedLamp = switch (stage) {
            case LIT -> Blocks.GLOWSTONE;
            case COOL -> Blocks.SEA_LANTERN;
            case PASS -> Blocks.AIR;
        };
        int expectedSource = stage == Stage.COOL ? 0xAFF : on ? 0xFD3 : 0;
        int expectedSample = stage == Stage.COOL ? 0x7CC : on ? 0xCA0 : 0;
        if (mc.world.getBlockState(LAMP).getBlock() != expectedLamp
            || block != (on ? 12 : 0) || sky != 0
            || rgb && (sourceRgb != expectedSource || sampleRgb != expectedSample)) {
            waitFor("room light block=" + block + " sky=" + sky + " sourceRGB=" + Integer.toHexString(sourceRgb)
                + " sampleRGB=" + Integer.toHexString(sampleRgb));
            return;
        }
        WallColor color = readWall(mc);
        if (color == null) {
            waitFor("world framebuffer and stone depth");
            return;
        }
        double luma = color.luma(), ratio = color.blueRedRatio();
        double litLuma = warm == null ? 0 : warm.luma();
        double darkReference = cool == null ? litLuma : Math.min(litLuma, cool.luma());
        if (on ? luma < 12 : luma > darkReference * .75 || darkReference - luma < 5) {
            waitFor("rendered wall contrast luma=" + luma + " lit=" + darkReference);
            return;
        }
        if (stage == Stage.COOL && (color.red < 5 || ratio < warm.blueRedRatio() + .10
            || ratio < warm.blueRedRatio() * 1.15)) {
            waitFor("wall color " + color + " blue/red=" + ratio + " warm=" + warm.blueRedRatio());
            return;
        }
        if (count == 0 || Math.max(max, luma) - Math.min(min, luma) > 2
            || on && rgb && Math.max(maxRatio, ratio) - Math.min(minRatio, ratio) > .08) {
            count = 0;
            min = max = luma;
            minRatio = maxRatio = ratio;
            sumRed = sumGreen = sumBlue = 0;
        }
        min = Math.min(min, luma);
        max = Math.max(max, luma);
        minRatio = Math.min(minRatio, ratio);
        maxRatio = Math.max(maxRatio, ratio);
        sumRed += color.red;
        sumGreen += color.green;
        sumBlue += color.blue;
        if (++count < STABLE_TICKS)
            return;
        checkRoom(mc.world);
        WallColor average = new WallColor(sumRed / count, sumGreen / count, sumBlue / count);
        count = 0;
        if (stage == Stage.LIT) {
            warm = average;
            litConnection = mc.getConnection();
            litWorld = mc.world;
            litWidth = mc.displayWidth;
            litHeight = mc.displayHeight;
            litGamma = mc.gameSettings.gammaSetting;
            litFov = mc.gameSettings.fovSetting;
        } else if (mc.displayWidth != litWidth || mc.displayHeight != litHeight
            || mc.gameSettings.gammaSetting != litGamma || mc.gameSettings.fovSetting != litFov) {
            throw new IllegalStateException("Play test changed resolution, gamma or FOV between measurements");
        }
        LOG.info(String.format(Locale.ROOT,
            "PULSAR_PLAYTEST_%s mode=%s block=%d sky=%d rgb=%03X sampleRGB=%03X luma=%.3f litLuma=%.3f"
                + " meanR=%.3f meanG=%.3f meanB=%.3f blueRed=%.3f warmBlueRed=%.3f depth=%.6f ticks=%d",
            stage, rgb ? "RGB" : "SCALAR", block, sky, sourceRgb, sampleRgb, average.luma(), warm.luma(),
            average.red, average.green, average.blue, average.blueRedRatio(), warm.blueRedRatio(), depth.get(0),
            STABLE_TICKS));
        switch (stage) {
            case LIT -> stage = rgb ? Stage.COOL : Stage.PASS;
            case COOL -> {
                cool = average;
                stage = Stage.PASS;
            }
            case PASS -> {
                done = true;
                mc.shutdown();
            }
        }
    }

    private WallColor readWall(Minecraft mc) {
        Framebuffer frame = mc.getFramebuffer();
        int target = OpenGlHelper.isFramebufferEnabled() ? frame.framebufferObject : 0;
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        if (target < 0 || GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) != target
            || GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) != target
            || GL11.glGetInteger(GL11.GL_READ_BUFFER) != (target == 0 ? GL11.GL_BACK : GL30.GL_COLOR_ATTACHMENT0)
            || GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING) != 0
            || GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH) != 0 || GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS) != 0
            || GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS) != 0 || viewport.get(0) != 0 || viewport.get(1) != 0
            || viewport.get(2) != mc.displayWidth || viewport.get(3) != mc.displayHeight
            || mc.displayWidth < 160 || mc.displayHeight < 160)
            return null;
        int x = mc.displayWidth / 2, y = mc.displayHeight / 2;
        depth.put(0, Float.NaN);
        GL11.glReadPixels(x, y, 1, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depth);
        if (!(depth.get(0) > 0 && depth.get(0) < .9999f))
            return null;
        GL11.glReadPixels(x - PATCH / 2, y - PATCH / 2, PATCH, PATCH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        int red = 0, green = 0, blue = 0;
        for (int i = 0; i < PATCH * PATCH * 4; i += 4) {
            red += pixels.get(i) & 255;
            green += pixels.get(i + 1) & 255;
            blue += pixels.get(i + 2) & 255;
        }
        double area = PATCH * PATCH;
        return new WallColor(red / area, green / area, blue / area);
    }

    private void waitFor(String condition) {
        count = 0;
        long now = System.nanoTime();
        if (now >= nextStatus) {
            LOG.info("PULSAR_PLAYTEST_WAIT stage={} condition={}", stage, condition);
            nextStatus = now + 5_000_000_000L;
        }
    }

    private static void checkRoom(World world) {
        for (BlockPos pos : BlockPos.getAllInBoxMutable(3, 100, 3, 13, 106, 13)) {
            if ((pos.getX() == 3 || pos.getX() == 13 || pos.getY() == 100 || pos.getY() == 106
                || pos.getZ() == 3 || pos.getZ() == 13) && world.getBlockState(pos).getBlock() != Blocks.STONE)
                throw new IllegalStateException("Play-test room has an opening at " + pos);
        }
    }

    @SuppressWarnings("deprecation")
    private static void checkGregLamp(String name, int color) {
        ResourceLocation id = new ResourceLocation("gregtech", name);
        Block lamp = ForgeRegistries.BLOCKS.getValue(id);
        if (lamp == null || !id.equals(lamp.getRegistryName()))
            throw new IllegalStateException("Missing installed GregTech lamp " + id);
        for (int meta = 0; meta < 16; meta++) {
            var state = lamp.getStateFromMeta(meta);
            boolean lit = (meta & 2) == 0 && ((meta & 4) != 0) == ((meta & 8) != 0);
            int emission = state.getLightValue();
            if (emission != (lit ? 15 : 0) || BlockLightColors.emission(state, emission) != (lit ? color : 0))
                throw new IllegalStateException("Unexpected light from " + id + " metadata " + meta);
        }
    }

}
