/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.util.concurrent.ConcurrentHashMap;

import com.sumirelabs.pulsar.config.PulsarConfig;
import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldUtil;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/** Main-thread installs; mesh workers only read immutable copies, never live World data. */
public final class RgbClient {

    private static final byte[][] NO_FALLBACK_SKY = new byte[0][];
    record View(Chunk chunk, RgbSnapshot rgb, RgbSnapshot skyRgb, byte[][] sky) {
    }
    private static final ConcurrentHashMap<Long, View> VIEWS = new ConcurrentHashMap<>();
    private static World owner;
    public static volatile boolean serverHasRgbChannel;
    private static boolean requested;
    private static Object requester;
    private static volatile boolean active, skyActive;
    public static volatile boolean vanillaRendered, celeritasRendered;
    private static volatile float skyScale = 1;
    private static final ConcurrentHashMap<Long, Chunk> REFRESH = new ConcurrentHashMap<>();
    // A section and its sampling border normally touch at most 3 x 3 chunk columns.
    private static final class MeshViews {

        final long[] keys = new long[16];
        final View[] views = new View[16];
        int valid;

        View get(int x, int z, long key) {
            int slot = (x & 3) | ((z & 3) << 2);
            int bit = 1 << slot;
            if ((valid & bit) == 0 || keys[slot] != key) {
                views[slot] = VIEWS.get(viewKey(x, z));
                keys[slot] = key;
                valid |= bit;
            }
            return views[slot];
        }

    }
    private static final ThreadLocal<MeshViews> MESH_VIEWS = new ThreadLocal<>();

    /** The chunk-view cache of the mesh this thread is building. Call only while building one. */
    private static MeshViews meshViews() {
        MeshViews cache = MESH_VIEWS.get();
        if (cache == null) {
            cache = new MeshViews();
            MESH_VIEWS.set(cache);
        }
        return cache;
    }

    public static void clearMeshViews() {
        MeshViews cache = MESH_VIEWS.get();
        if (cache != null) {
            java.util.Arrays.fill(cache.views, null);
            cache.valid = 0;
        }
    }
    private RgbClient() {}
    // Long.hashCode folds the two chunk coordinates with XOR. Neighboring chunks
    // on a diagonal otherwise collide in the tint lookup for every terrain vertex.
    static long viewKey(int chunkX, int chunkZ) {
        return CoordinateUtils.mixChunkKey(CoordinateUtils.getChunkKey(chunkX, chunkZ));
    }
    public static boolean active() {
        return active || com.sumirelabs.pulsar.dynamic.DynamicLightClient.rgbActive();
    }
    public static boolean skyActive() {
        return skyActive;
    }
    static float shaderSkyScale() {
        return skyScale;
    }
    static void visitShaderViews(java.util.function.BiConsumer<Long, View> visitor) {
        VIEWS.forEach(visitor);
    }
    public static void unload(World world) {
        if (owner == world) {
            VIEWS.clear();
            REFRESH.clear();
            owner = null;
            active = false;
            skyActive = false;
            requested = false;
            requester = null;
            RgbShaderRuntime.clear();
        }
    }
    private static void adopt(World world) {
        if (owner != world) {
            VIEWS.clear();
            REFRESH.clear();
            owner = world;
            active = false;
            skyActive = false;
            requested = false;
        }
    }
    public static void tick() {
        World world = Minecraft.getMinecraft().world;
        adopt(world);
        if (world == null)
            return;
        if (requester != Minecraft.getMinecraft().player) {
            requester = Minecraft.getMinecraft().player;
            requested = false;
        }
        if (!requested && serverHasRgbChannel && Minecraft.getMinecraft().player != null
            && RgbDrawContext.supported()) {
            requested = true;
            RgbNetwork.requestColors();
        }
        // Recompute the darkening: the client never updates World.skylightSubtracted after loading the world,
        // so reading it left skylight at full daytime strength all night and washed out colored block light
        // anywhere open to the sky.
        float nextSky = Math.max(0, 15 - world.calculateSkylightSubtracted(1f)) / 15f;
        if (skyScale != nextSky || RgbTintBlendMode.current != PulsarConfig.rgbBlendMode) {
            skyScale = nextSky;
            RgbTintBlendMode.current = PulsarConfig.rgbBlendMode;
            var height = WorldUtil.getHeightContext(world);
            for (View view : VIEWS.values())
                world.markBlockRangeForRenderUpdate(view.chunk.x << 4, height.getMinBlockY(), view.chunk.z << 4,
                    (view.chunk.x << 4) + 15, height.getMaxBlockY(), (view.chunk.z << 4) + 15);
        }
        for (var entry : REFRESH.entrySet())
            if (REFRESH.remove(entry.getKey(), entry.getValue())
                && world.getChunkProvider().getLoadedChunk(entry.getValue().x, entry.getValue().z) == entry.getValue())
                refresh(entry.getValue());
        VIEWS.entrySet().removeIf(e -> world.getChunkProvider().getLoadedChunk(e.getValue().chunk.x,
            e.getValue().chunk.z) != e.getValue().chunk);
        boolean shaderBefore = RgbShaderRuntime.active();
        RgbShaderRuntime.tick(world);
        // Meshes contain either original material colors or legacy pre-tinted colors.
        // Drop the previous representation when switching ownership; never shade it twice.
        if (shaderBefore != RgbShaderRuntime.active())
            Minecraft.getMinecraft().renderGlobal.loadRenderers();
    }
    public static void receive(RgbPacket packet, Object connection) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.addScheduledTask(() -> {
            if (mc.getConnection() != connection || mc.world == null
                || mc.world.provider.getDimension() != packet.dimension
                || !com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled())
                return;
            if (owner != mc.world) {
                VIEWS.clear();
                owner = mc.world;
            }
            Chunk chunk = mc.world.getChunkProvider().getLoadedChunk(packet.x, packet.z);
            if (chunk == null || chunk instanceof net.minecraft.world.chunk.EmptyChunk
                || chunk.x != packet.x || chunk.z != packet.z)
                return;
            RgbChunk rgb = (RgbChunk) chunk;
            RgbSnapshot previous = packet.sky ? rgb.pulsar$getRgbSkySnapshot() : rgb.pulsar$getRgbSnapshot();
            if (previous != null && previous.revision > packet.snapshot.revision)
                return;
            var height = WorldUtil.getHeightContext(mc.world);
            if (packet.sky && !mc.world.provider.hasSkyLight())
                return;
            if (packet.snapshot.minSection != height.getMinLightSection()
                || packet.snapshot.sectionCount() != height.getTotalLightSections())
                return;
            if (packet.sky)
                rgb.pulsar$setRgbSkySnapshot(packet.snapshot);
            else
                rgb.pulsar$setRgbSnapshot(packet.snapshot);
            SWMRNibbleArray[] block = new SWMRNibbleArray[height.getTotalLightSections()];
            for (int i = 0; i < block.length; i++)
                block[i] = canonicalNibble(chunk, height, packet.snapshot, i, packet.sky);
            if (packet.sky)
                ((PulsarChunk) chunk).pulsar$setSkyNibbles(block);
            else
                ((PulsarChunk) chunk).pulsar$setBlockNibbles(block);
            var rendered = VIEWS.get(viewKey(chunk.x, chunk.z));
            RgbSnapshot renderedSnapshot = rendered == null || rendered.chunk != chunk
                ? null
                : packet.sky ? (skyActive ? rendered.skyRgb : null) : (active ? rendered.rgb : null);
            refresh(chunk);
            if (packet.sky)
                skyActive = true;
            else
                active = true;
            var manager = ((com.sumirelabs.pulsar.world.PulsarWorld) mc.world).pulsar$getLightManager();
            if (renderedSnapshot == null || renderedSnapshot.minSection != packet.snapshot.minSection
                || renderedSnapshot.sectionCount() != block.length || manager == null
                || manager.getLoadedChunk(packet.x, packet.z) != chunk) {
                mc.world.markBlockRangeForRenderUpdate((packet.x << 4) - 1, height.getMinBlockY(), (packet.z << 4) - 1,
                    (packet.x << 4) + 16, height.getMaxBlockY(), (packet.z << 4) + 16);
                return;
            }
            for (int s = 0; s < block.length; s++) {
                long bounds = packet.snapshot.changedBounds(renderedSnapshot, s);
                if (bounds >= 0)
                    manager.queueClientRenderUpdate(chunk, packet.snapshot.minSection + s, bounds);
            }
        });
    }
    /**
     * This client computed a snapshot itself: its server sends no colors. Light tasks run on the main thread and
     * have already queued render updates for the cells they changed, so only the view needs refreshing.
     */
    public static void computed(Chunk chunk, boolean sky) {
        World world = chunk.getWorld();
        // Like a server that is asked for no colors, leave GPUs that cannot draw them untinted.
        if (world != Minecraft.getMinecraft().world || !RgbDrawContext.supported())
            return;
        // The first light of a new world can run before this tick adopts that world.
        adopt(world);
        refresh(chunk);
        if (sky)
            skyActive = true;
        else
            active = true;
    }
    /** A client that computes its own colors relights an opened cell itself before the next frame. */
    private static boolean computesColors(World world) {
        var manager = ((com.sumirelabs.pulsar.world.PulsarWorld) world).pulsar$getLightManager();
        return manager != null && manager.computesClientColors();
    }
    /** The scalar level of one section as the client's own light storage, kept in step with vanilla's. */
    private static SWMRNibbleArray canonicalNibble(Chunk chunk, com.sumirelabs.pulsar.util.WorldHeightContext height,
        RgbSnapshot snapshot, int i, boolean sky) {
        var sections = chunk.getBlockStorageArray();
        int slot = height.getStorageIndex(height.getMinLightSection() + i);
        if (slot >= 0 && slot < sections.length && sections[slot] != null) {
            byte[] vanilla = (sky ? sections[slot].getSkyLight() : sections[slot].getBlockLight()).getData();
            snapshot.copyCanonicalTo(i, vanilla);
            return new SWMRNibbleArray(vanilla);
        }
        if (snapshot.canonicalFull(i)) {
            SWMRNibbleArray nibble = new SWMRNibbleArray();
            nibble.setFull();
            nibble.updateVisible();
            return nibble;
        }
        return new SWMRNibbleArray(snapshot.canonicalSection(i));
    }

    /**
     * The local player removed a block. Its light is the server's to compute and arrives a few ticks later;
     * until then the opened cell would stay as dark as the solid block was, which shows as a black flash on the
     * faces around it and as black break particles. Give the cell what one step of propagation from its
     * neighbours gives. The next snapshot from the server replaces it.
     */
    public static void predictOpened(World world, net.minecraft.util.math.BlockPos pos) {
        if (world != owner || !active && !skyActive || computesColors(world))
            return;
        int opacity = world.getBlockState(pos).getLightOpacity(world, pos);
        if (opacity >= 15)
            return;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        Chunk chunk = world.getChunkProvider().getLoadedChunk(x >> 4, z >> 4);
        View view = VIEWS.get(viewKey(x >> 4, z >> 4));
        if (chunk == null || view == null || view.chunk != chunk)
            return;
        var height = WorldUtil.getHeightContext(world);
        boolean changed = false;
        for (int lane = 0; lane < 2; lane++) {
            boolean sky = lane == 1;
            RgbSnapshot snapshot = sky ? view.skyRgb : view.rgb;
            if (snapshot == null || !(sky ? skyActive : active))
                continue;
            int rgb = snapshot.get(x, y, z), level = snapshot.canonical(x, y, z);
            int r = RgbLight.channel(rgb, 0), g = RgbLight.channel(rgb, 1), b = RgbLight.channel(rgb, 2);
            int before = rgb << 4 | level;
            for (net.minecraft.util.EnumFacing side : net.minecraft.util.EnumFacing.VALUES) {
                int nx = x + side.getXOffset(), ny = y + side.getYOffset(), nz = z + side.getZOffset();
                View near = (nx >> 4) == (x >> 4) && (nz >> 4) == (z >> 4)
                    ? view
                    : VIEWS.get(viewKey(nx >> 4, nz >> 4));
                RgbSnapshot from = near == null ? null : sky ? near.skyRgb : near.rgb;
                if (from == null)
                    continue;
                int light = from.get(nx, ny, nz), nearLevel = from.canonical(nx, ny, nz);
                // Full skylight falls straight down without fading.
                int loss = sky && side == net.minecraft.util.EnumFacing.UP && nearLevel == 15 && opacity == 0
                    ? 0
                    : Math.max(1, opacity);
                r = Math.max(r, RgbLight.channel(light, 0) - loss);
                g = Math.max(g, RgbLight.channel(light, 1) - loss);
                b = Math.max(b, RgbLight.channel(light, 2) - loss);
                level = Math.max(level, nearLevel - loss);
            }
            int after = r << 8 | g << 4 | b;
            if ((after << 4 | level) == before)
                continue;
            RgbSnapshot predicted = snapshot.withCell(x, y, z, after, level);
            int section = (y >> 4) - predicted.minSection;
            SWMRNibbleArray[] current = sky
                ? ((PulsarChunk) chunk).pulsar$getSkyNibbles()
                : ((PulsarChunk) chunk).pulsar$getBlockNibbles();
            if (current == null || section < 0 || section >= current.length)
                continue;
            SWMRNibbleArray[] nibbles = current.clone();
            nibbles[section] = canonicalNibble(chunk, height, predicted, section, sky);
            if (sky) {
                ((RgbChunk) chunk).pulsar$setRgbSkySnapshot(predicted);
                ((PulsarChunk) chunk).pulsar$setSkyNibbles(nibbles);
            } else {
                ((RgbChunk) chunk).pulsar$setRgbSnapshot(predicted);
                ((PulsarChunk) chunk).pulsar$setBlockNibbles(nibbles);
            }
            changed = true;
        }
        if (changed) {
            refresh(chunk);
            world.markBlockRangeForRenderUpdate(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1);
        }
    }

    public static void chunkRead(Chunk chunk) {
        if (((RgbChunk) chunk).pulsar$getRgbSnapshot() != null || ((RgbChunk) chunk).pulsar$getRgbSkySnapshot() != null)
            REFRESH.put(CoordinateUtils.getChunkKey(chunk.x, chunk.z), chunk);
    }
    public static void refresh(Chunk chunk) {
        if (!chunk.getWorld().isRemote)
            return;
        RgbSnapshot rgb = ((RgbChunk) chunk).pulsar$getRgbSnapshot();
        RgbSnapshot skyRgb = ((RgbChunk) chunk).pulsar$getRgbSkySnapshot();
        if (rgb == null && skyRgb == null)
            return;
        SWMRNibbleArray[] sky = ((PulsarChunk) chunk).pulsar$getSkyNibbles();
        long key = viewKey(chunk.x, chunk.z);
        byte[][] copy = NO_FALLBACK_SKY;
        if (skyRgb == null && chunk.getWorld().provider.hasSkyLight() && sky != null) {
            View previous = VIEWS.get(key);
            copy = RgbStorage.snapshotSky(sky, previous != null && previous.chunk == chunk ? previous.sky : null);
        }
        VIEWS.put(key, new View(chunk, rgb, skyRgb, copy));
    }
    /** Prototype vertex modulation retains vanilla AO and the scalar lightmap.
     * Sky and a small ambient term desaturate color; it is not shader-level RGB lightmaps.
     */
    public static int tintAbgr(int color, double x, double y, double z) {
        return tintAbgr(color, x, y, z, null);
    }
    public static int tintAbgr(int color, double x, double y, double z, float[] surfaceLight) {
        if (!active() && !skyActive)
            return color;
        // Read each thread-local once. A tint looks at eight cells, and particles and block entities take
        // thousands of tints a frame on the client thread, where these lookups are slow in large packs.
        var meshView = com.sumirelabs.pulsar.dynamic.DynamicLightClient.meshView();
        return tintAbgr(color, x, y, z, surfaceLight, meshView,
            meshView != null ? null : DynamicObjectLight.currentOutsideMesh());
    }
    /**
     * {@link #tintAbgr(int, double, double, double, float[])} with the thread state a caller read once for many
     * tints: the mesh view of this thread, null outside a mesh, and outside one the object light in scope.
     */
    static int tintAbgr(int color, double x, double y, double z, float[] surfaceLight,
        com.sumirelabs.pulsar.dynamic.DynamicLightClient.ReadView meshView, DynamicObjectLight.Sample objectLight) {
        if (!active() && !skyActive)
            return color;
        boolean mesh = meshView != null;
        var dynamicView = mesh ? meshView : com.sumirelabs.pulsar.dynamic.DynamicLightClient.published();
        int bx = (int) Math.floor(x - .5), by = (int) Math.floor(y - .5), bz = (int) Math.floor(z - .5);
        // Without object or surface light, a white tint depends only on the eight cells. The client thread
        // takes the same ones many times a frame: block entities share corners and particles share blocks.
        int frameSlot = !mesh && color == 0xFFFFFFFF && objectLight == null && surfaceLight == null
            && RgbFrameTints.owns() ? RgbFrameTints.find(bx, by, bz) : RgbFrameTints.NONE;
        if (frameSlot >= 0)
            return RgbFrameTints.value(frameSlot);
        float r = 0, g = 0, b = 0, canonical = 0;
        int sky = 0, sr = 0, sg = 0, sb = 0;
        boolean found = false;
        boolean dynamicLit = objectLight == null && surfaceLight == null
            && com.sumirelabs.pulsar.dynamic.DynamicLightClient.lit(dynamicView);
        MeshViews cache = mesh ? meshViews() : null;
        long previousKey = 0;
        View previousView = null;
        boolean havePrevious = false;
        // Both Y samples share a chunk; adjacent columns normally share it too.
        for (int dx = 0; dx < 2; dx++)
            for (int dz = 0; dz < 2; dz++) {
                int xx = bx + dx, zz = bz + dz;
                int cx = xx >> 4, cz = zz >> 4;
                long key = CoordinateUtils.getChunkKey(cx, cz);
                View view;
                if (havePrevious && key == previousKey)
                    view = previousView;
                else {
                    previousKey = key;
                    previousView = view = cache == null ? VIEWS.get(viewKey(cx, cz)) : cache.get(cx, cz, key);
                    havePrevious = true;
                }
                if (view != null)
                    found = true;
                for (int dy = 0; dy < 2; dy++) {
                    int yy = by + dy;
                    int dynamic = dynamicLit
                        ? com.sumirelabs.pulsar.dynamic.DynamicLightClient.sample(dynamicView, mesh, xx, yy, zz)
                        : 0;
                    if (dynamic != 0) {
                        found = true;
                        r = Math.max(r, RgbLight.channel(dynamic, 0));
                        g = Math.max(g, RgbLight.channel(dynamic, 1));
                        b = Math.max(b, RgbLight.channel(dynamic, 2));
                        canonical = Math.max(canonical,
                            com.sumirelabs.pulsar.dynamic.DynamicLightClient.brightness(dynamicView, dynamic));
                    }
                    if (view == null)
                        continue;
                    int rgb = view.rgb == null ? 0 : view.rgb.get(xx, yy, zz);
                    if (view.rgb != null)
                        canonical = Math.max(canonical, view.rgb.canonical(xx, yy, zz));
                    r = Math.max(r, RgbLight.channel(rgb, 0));
                    g = Math.max(g, RgbLight.channel(rgb, 1));
                    b = Math.max(b, RgbLight.channel(rgb, 2));
                    int s = (yy >> 4) - (view.rgb == null ? view.skyRgb.minSection : view.rgb.minSection);
                    int skyColor;
                    if (view.skyRgb != null) {
                        skyColor = view.skyRgb.get(xx, yy, zz);
                        sky = Math.max(sky, view.skyRgb.canonical(xx, yy, zz));
                    } else {
                        int value = 0;
                        if (s >= 0 && s < view.sky.length && view.sky[s] != null) {
                            int index = (xx & 15) | (zz & 15) << 4 | (yy & 15) << 8;
                            value = (view.sky[s][index >> 1] & 255) >> ((index & 1) * 4) & 15;
                        }
                        skyColor = value * 0x111;
                        sky = Math.max(sky, value);
                    }
                    sr = Math.max(sr, RgbLight.channel(skyColor, 0));
                    sg = Math.max(sg, RgbLight.channel(skyColor, 1));
                    sb = Math.max(sb, RgbLight.channel(skyColor, 2));
                }
            }
        if (objectLight != null) {
            r = Math.max(r, objectLight.red());
            g = Math.max(g, objectLight.green());
            b = Math.max(b, objectLight.blue());
            canonical = Math.max(canonical, objectLight.brightness());
            found |= canonical > 0 || r > 0 || g > 0 || b > 0;
        }
        if (surfaceLight != null) {
            r = Math.max(r, surfaceLight[0]);
            g = Math.max(g, surfaceLight[1]);
            b = Math.max(b, surfaceLight[2]);
            canonical = Math.max(canonical,
                com.sumirelabs.pulsar.dynamic.DynamicLightClient.surfaceBrightness(surfaceLight));
            found |= canonical > 0;
        }
        int tint = !found ? color
            : RgbAmbientFloor.preserve(color,
                RgbTintBlendMode.current.tintAbgr(color, r, g, b, canonical, sr, sg, sb, sky, skyScale), canonical,
                sky);
        if (frameSlot != RgbFrameTints.NONE)
            RgbFrameTints.put(frameSlot, bx, by, bz, tint);
        return tint;
    }
    public static int modulate(int color, int r, int g, int b, float sky) {
        return modulate(color, r, g, b, sky, Math.max(r, Math.max(g, b)));
    }
    public static int modulateSky(int color, int r, int g, int b, int canonical,
        int sr, int sg, int sb, int skyCanonical, float skyScale) {
        float red = r + sr * skyScale, green = g + sg * skyScale, blue = b + sb * skyScale;
        float max = .6f + Math.max(canonical + skyCanonical * skyScale, Math.max(red, Math.max(green, blue)));
        int rr = Math.round((color & 255) * (.6f + red) / max);
        int gg = Math.round((color >> 8 & 255) * (.6f + green) / max);
        int bb = Math.round((color >> 16 & 255) * (.6f + blue) / max);
        return color & 0xFF000000 | rr | gg << 8 | bb << 16;
    }
    public static int modulate(int color, int r, int g, int b, float sky, int canonical) {
        float ambient = .6f + sky, max = ambient + Math.max(canonical, Math.max(r, Math.max(g, b)));
        int red = Math.round((color & 255) * (ambient + r) / max);
        int green = Math.round((color >> 8 & 255) * (ambient + g) / max);
        int blue = Math.round((color >> 16 & 255) * (ambient + b) / max);
        return color & 0xFF000000 | red | green << 8 | blue << 16;
    }

}
