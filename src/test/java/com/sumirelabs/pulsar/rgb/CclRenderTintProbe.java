/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.lang.reflect.*;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.Chunk;

import codechicken.lib.render.block.BlockRenderingRegistry;
import codechicken.lib.render.block.CCBlockRendererDispatcher;
import codechicken.lib.render.block.ICCBlockRenderer;

/**
 * Draws a white quad through CodeChickenLib's real dispatcher subclass, the path GregTech machines, pipes, cables and
 * covers take, under amber RGB light. Without a hook on that subclass the quad stays white.
 */
public final class CclRenderTintProbe {

    private static final BlockPos POS = new BlockPos(6, 0, 8);

    public static void main(String[] args) throws Throwable {
        Bootstrap.register();
        light();
        EnumBlockRenderType type = BlockRenderingRegistry.createRenderType("PULSAR_PROBE");
        BlockRenderingRegistry.registerRenderer(type, new Quad());
        Block block = new Block(Material.IRON) {

            @Override
            public EnumBlockRenderType getRenderType(IBlockState state) {
                return type;
            }

        };
        BlockRendererDispatcher dispatcher = dispatcher();
        BufferBuilder buffer = new BufferBuilder(256);
        buffer.begin(7, DefaultVertexFormats.BLOCK);
        boolean drawn = dispatcher.renderBlock(block.getDefaultState(), POS, world(), buffer);
        check(drawn && buffer.getVertexCount() == 4, "CCL renderer did not draw");
        var format = buffer.getVertexFormat();
        var bytes = buffer.getByteBuffer();
        int stride = format.getSize(), color = format.getColorOffset(), uv = format.getUvOffsetById(1);
        for (int i = 0; i < 4; i++) {
            int at = i * stride, actual = bytes.getInt(at + color);
            if (ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN)
                actual = Integer.reverseBytes(actual);
            int expected = RgbAmbientFloor.preserve(0xFFFFFFFF,
                RgbClient.tintAbgr(0xFFFFFFFF, bytes.getFloat(at), bytes.getFloat(at + 4), bytes.getFloat(at + 8)),
                Short.toUnsignedInt(bytes.getShort(at + uv)) / 16f,
                Short.toUnsignedInt(bytes.getShort(at + uv + 2)) / 16f);
            int r = actual & 255, b = actual >>> 16 & 255;
            System.out.printf("CCL_VERTEX %d color=%08X expected=%08X%n", i, actual, expected);
            check(actual == expected, "CCL vertex " + i + " was not RGB tinted: " + Integer.toHexString(actual));
            check(r - b > 64, "CCL vertex " + i + " is not amber: " + Integer.toHexString(actual));
        }
        System.out.println("CCL_RENDER_PASS");
        System.exit(0);
    }

    /** One amber-lit chunk, the same view state the client keeps for received RGB light. */
    @SuppressWarnings("unchecked")
    private static void light() throws Exception {
        set("active", true);
        set("skyActive", false);
        set("skyScale", 1f);
        Field f = RgbClient.class.getDeclaredField("VIEWS");
        f.setAccessible(true);
        var views = (Map<Long, Object>) f.get(null);
        Constructor<?> view = Class.forName(RgbClient.class.getName() + "$View").getDeclaredConstructor(Chunk.class,
            RgbSnapshot.class, RgbSnapshot.class, byte[][].class);
        view.setAccessible(true);
        int amber = RgbLight.pack(14, 9, 2);
        byte[][][] data = new byte[3][3][];
        byte[][] scalar = new byte[3][];
        for (int s = 0; s < 3; s++) {
            scalar[s] = plane(14);
            for (int c = 0; c < 3; c++)
                data[c][s] = plane(RgbLight.channel(amber, c));
        }
        views.put(RgbClient.viewKey(0, 0), view.newInstance(null, new RgbSnapshot(-1, 1, data, scalar), null,
            new byte[3][]));
    }
    private static byte[] plane(int level) {
        byte[] p = new byte[2048];
        Arrays.fill(p, (byte) (level * 17));
        return p;
    }
    private static void set(String name, Object value) throws Exception {
        Field f = RgbClient.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }
    /** The game installs this subclass in place of Minecraft's dispatcher; its texture setup needs no game here. */
    private static BlockRendererDispatcher dispatcher() throws Exception {
        Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        return (CCBlockRendererDispatcher) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe,
            CCBlockRendererDispatcher.class);
    }
    private static IBlockAccess world() {
        return (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
            new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> {
                Class<?> r = method.getReturnType();
                if (r == WorldType.class)
                    return WorldType.DEFAULT;
                if (r == boolean.class)
                    return false;
                if (r == int.class)
                    return 0;
                return null;
            });
    }
    private static void check(boolean condition, String message) {
        if (!condition) {
            System.out.println("CCL_RENDER_FAIL " + message);
            System.exit(2);
        }
    }

    /** Writes material white with partial block light, as GregTech's CCL pipeline does before Pulsar tints it. */
    private static final class Quad implements ICCBlockRenderer {

        public boolean renderBlock(IBlockAccess world, BlockPos pos, IBlockState state, BufferBuilder buffer) {
            double x = pos.getX(), y = pos.getY() + .5, z = pos.getZ();
            vertex(buffer, x, y, z);
            vertex(buffer, x, y, z + 1);
            vertex(buffer, x + 1, y, z + 1);
            vertex(buffer, x + 1, y, z);
            return true;
        }
        private static void vertex(BufferBuilder buffer, double x, double y, double z) {
            buffer.pos(x, y, z).color(255, 255, 255, 255).tex(0, 0).lightmap(0, 200).endVertex();
        }
        public void handleRenderBlockDamage(IBlockAccess world, BlockPos pos, IBlockState state,
            TextureAtlasSprite sprite, BufferBuilder buffer) {}
        public void renderBrightness(IBlockState state, float brightness) {}
        public void registerTextures(TextureMap map) {}

    }

}
