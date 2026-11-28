package com.sumirelabs.pulsar.dynamic;

import java.util.*;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

/** Installs on the client thread, exposes immutable fields to mesh workers. */
public final class DynamicLightClient {

    public static volatile boolean serverHasChannel;
    private static volatile World owner;
    private static Object connection;
    private static Object player;
    private static long session, sequence;
    private static boolean requested, acknowledged;
    private static int retryTicks, movementTicks;
    private static volatile boolean rgb, projected;
    private static volatile Map<Integer, DynamicLightField> fields = Map.of();
    private static volatile Map<Integer, DynamicLightRenderSource> renderSources = Map.of();
    private static final ThreadLocal<float[]> SCRATCH = ThreadLocal.withInitial(() -> new float[4]);
    private static volatile long generation;
    private static volatile DynamicLights.Mode mode = DynamicLights.Mode.OFF;
    public static DynamicLights.Mode mode() {
        return mode;
    }
    public static Map<Integer, DynamicLightField> visualFields() {
        ReadView view = MESH_VIEW.get();
        return (view == null ? publication : view).fields;
    }
    public static boolean projected() {
        ReadView view = MESH_VIEW.get();
        return (view == null ? publication : view).projected;
    }
    public static boolean colored() {
        ReadView view = MESH_VIEW.get();
        return (view == null ? publication : view).rgb;
    }
    public static boolean inMesh() {
        return MESH_VIEW.get() != null;
    }
    private record ReadView(World world, Map<Integer, DynamicLightField> fields, boolean rgb, boolean projected,
        Map<Integer, DynamicLightRenderSource> sources) {
    }
    private static volatile ReadView publication = new ReadView(null, Map.of(), false, false, Map.of());
    /** Publish one complete generation; mesh workers must never pair a new field with an old position. */
    static void publish() {
        if (!fields.isEmpty() && owner instanceof DynamicLightWorld dynamicWorld
            && !dynamicWorld.pulsar$hasReceivedDynamicLight())
            dynamicWorld.pulsar$markDynamicLightReceived();
        publication = new ReadView(owner, fields, rgb, projected, renderSources);
    }
    private static final ThreadLocal<ReadView> MESH_VIEW = new ThreadLocal<>();
    /** Scalar brightness and RGB vertex tint must use the same publication for an entire mesh. */
    public static final class MeshScope implements AutoCloseable {

        private final ReadView previous;
        private MeshScope() {
            previous = MESH_VIEW.get();
            if (previous == null) {
                ReadView view = publication;
                MESH_VIEW.set(view);
                if (!view.fields.isEmpty())
                    Arrays.fill(CELL_CACHE.get().valid, false);
            }
        }
        @Override
        public void close() {
            if (previous == null) {
                MESH_VIEW.remove();
                com.sumirelabs.pulsar.rgb.RgbClient.clearMeshViews();
            } else
                MESH_VIEW.set(previous);
        }

    }
    public static MeshScope beginMesh() {
        return new MeshScope();
    }
    private DynamicLightClient() {}
    public static long generation() {
        return generation;
    }
    public static boolean rgbActive() {
        ReadView view = MESH_VIEW.get();
        if (view == null)
            view = publication;
        return view.rgb && !view.fields.isEmpty();
    }
    public static boolean intersects(int chunkX, int sectionY, int chunkZ) {
        if (!rgbActive())
            return false;
        int x = chunkX << 4, y = sectionY << 4, z = chunkZ << 4;
        for (var field : visualFields().values()) {
            int r = field.radius;
            if (x <= field.x + r && x + 15 >= field.x - r && y <= field.y + r && y + 15 >= field.y - r
                && z <= field.z + r && z + 15 >= field.z - r)
                return true;
        }
        return false;
    }
    public static int shaderCell(int x, int y, int z) {
        int cell = sample(x, y, z);
        return (cell & 0xFFF) | brightness(cell) << 12;
    }
    // Adjacent vanilla terrain vertices repeatedly sample the same eight block centers.
    // Bound the cache per mesh thread and retain results only for one immutable publication.
    private static final ThreadLocal<CellCache> CELL_CACHE = ThreadLocal.withInitial(CellCache::new);

    private static final class CellCache {

        final int[] x = new int[2048], y = new int[2048], z = new int[2048], value = new int[2048];
        final boolean[] valid = new boolean[2048];

    }
    public static int sample(World world, int x, int y, int z) {
        ReadView view = MESH_VIEW.get();
        if (view != null)
            return view.fields.isEmpty() ? 0 : sampleMesh(view, world, x, y, z);
        return samplePublished(publication, world, x, y, z);
    }
    private static int samplePublished(ReadView view, World world, int x, int y, int z) {
        return world == null || world != view.world || view.fields.isEmpty() ? 0 : sampleCell(view, x, y, z);
    }
    private static int sampleMesh(ReadView view, World world, int x, int y, int z) {
        if (world == null || world != view.world)
            return 0;
        CellCache cache = CELL_CACHE.get();
        int i = (x * 31 + y * 103 + z * 317) & (cache.valid.length - 1);
        if (!cache.valid[i] || cache.x[i] != x || cache.y[i] != y || cache.z[i] != z) {
            cache.value[i] = sampleCell(view, x, y, z);
            cache.x[i] = x;
            cache.y[i] = y;
            cache.z[i] = z;
            cache.valid[i] = true;
        }
        return cache.value[i];
    }
    private static int sampleCell(ReadView view, int x, int y, int z) {
        int value = 0;
        float[] light = SCRATCH.get();
        Arrays.fill(light, 0);
        var sources = view.sources;
        for (var entry : view.fields.entrySet()) {
            var field = entry.getValue();
            var source = sources.get(entry.getKey());
            if (!field.hasVisualData() || source == null || source.field() != field) {
                value = DynamicLightField.merge(value, field.get(x, y, z));
            } else
                source.sample(x + .5, y + .5, z + .5, false, light);
        }
        int sampled = (int) light[2] | (int) light[1] << 4 | (int) light[0] << 8 | (int) light[3] << 12;
        return DynamicLightField.merge(value, sampled);
    }
    public static int sample(int x, int y, int z) {
        ReadView view = MESH_VIEW.get();
        return sample(view == null ? publication.world : view.world, x, y, z);
    }
    public static int brightness(int cell) {
        ReadView view = MESH_VIEW.get();
        return DynamicLightField.brightness(cell, view == null ? publication.projected : view.projected);
    }
    public static int light(World world, int x, int y, int z) {
        // Marked before the first nonempty publication and never cleared: a running
        // mesh or entity scope may still be using a field after the last torch is removed.
        if (world instanceof DynamicLightWorld dynamicWorld && !dynamicWorld.pulsar$hasReceivedDynamicLight())
            return 0;
        // A terrain mesh pins one publication and never uses an entity draw's light.
        ReadView mesh = MESH_VIEW.get();
        if (mesh != null) {
            if (mesh.fields.isEmpty())
                return 0;
            return DynamicLightField.brightness(sampleMesh(mesh, world, x, y, z), mesh.projected);
        }
        Integer objectLight = com.sumirelabs.pulsar.rgb.DynamicObjectLight.blockLight(world);
        if (objectLight != null)
            return objectLight;
        ReadView view = publication;
        return DynamicLightField.brightness(samplePublished(view, world, x, y, z), view.projected);
    }
    public static void reset() {
        DynamicLightRebuilds.clear();
        fields = Map.of();
        renderSources = Map.of();
        owner = null;
        connection = null;
        player = null;
        requested = false;
        acknowledged = false;
        rgb = false;
        serverHasChannel = false;
        ++generation;
        ++session;
        mode = DynamicLights.Mode.OFF;
        publish();
    }
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world != owner || mc.getConnection() != connection || mc.player != player) {
            DynamicLightRebuilds.clear();
            if (mc.world == owner)
                fields.values().forEach(DynamicLightClient::invalidate);
            fields = Map.of();
            renderSources = Map.of();
            owner = mc.world;
            connection = mc.getConnection();
            player = mc.player;
            requested = false;
            acknowledged = false;
            rgb = false;
            sequence = 0;
            retryTicks = 0;
            ++session;
            ++generation;
            mode = DynamicLights.Mode.OFF;
            publish();
        }
        if (requested && !acknowledged && ++retryTicks >= 40) {
            requested = false;
            retryTicks = 0;
        }
        if (!requested && owner != null && mc.player != null && serverHasChannel) {
            requested = true;
            DynamicLightNetwork.request(session, owner.provider.getDimension());
        }
        if (++movementTicks >= Math.max(1,
            com.sumirelabs.pulsar.config.PulsarConfig.dynamicLights.updateIntervalTicks)) {
            movementTicks = 0;
            updateRenderSources();
        }
        DynamicLightRebuilds.flush(owner);
    }
    public static void receive(DynamicLightPacket packet, Object handler) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.addScheduledTask(() -> apply(packet, handler, mc.world, mc.getConnection()));
    }
    static void apply(DynamicLightPacket packet, Object handler, World currentWorld, Object currentConnection) {
        if (handler != connection || currentConnection != handler || currentWorld == null || currentWorld != owner
            || packet.session != session || packet.dimension != owner.provider.getDimension()
            || packet.revision <= sequence)
            return;
        sequence = packet.revision;
        acknowledged = true;
        mode = packet.mode;
        rgb = packet.rgb && com.sumirelabs.pulsar.core.RgbMixinSelection.rgbEnabled();
        projected = packet.projected;
        if (packet.mode == DynamicLights.Mode.OFF) {
            fields.values().forEach(DynamicLightClient::invalidate);
            fields = Map.of();
            renderSources = Map.of();
            ++generation;
            publish();
            return;
        }
        if (packet.source == Integer.MIN_VALUE) {
            publish();
            return;
        }
        var next = new HashMap<>(fields);
        DynamicLightField previous = next.remove(packet.source);
        if (packet.field != null)
            next.put(packet.source, packet.field);
        var positions = new HashMap<>(renderSources);
        DynamicLightRenderSource oldPosition = positions.remove(packet.source);
        if (packet.field != null)
            positions.put(packet.source, source(packet.source, packet.field, 1, false));
        fields = Map.copyOf(next);
        renderSources = Map.copyOf(positions);
        ++generation;
        publish();
        // Include the actual old footprint, which can be offset from the server's cell center.
        if (oldPosition != null && (Math.floor(oldPosition.x()) != oldPosition.field().x
            || Math.floor(oldPosition.y()) != oldPosition.field().y
            || Math.floor(oldPosition.z()) != oldPosition.field().z))
            invalidate(oldPosition);
        invalidate(previous, packet.field);
        // A complete packet generation can be rendered immediately; do not add a whole tick of latency.
        DynamicLightRebuilds.flush(owner);
    }
    private static DynamicLightRenderSource source(int id, DynamicLightField field, float partial,
        boolean interpolate) {
        var entity = owner == null ? null : owner.getEntityByID(id);
        if (entity == null || entity.isDead)
            return DynamicLightRenderSource.at(field, field.x + .5, field.y + .5, field.z + .5);
        double x = entity.posX, y = entity.posY, z = entity.posZ;
        if (interpolate) {
            x = entity.lastTickPosX + (x - entity.lastTickPosX) * partial;
            y = entity.lastTickPosY + (y - entity.lastTickPosY) * partial;
            z = entity.lastTickPosZ + (z - entity.lastTickPosZ) * partial;
        }
        y += entity instanceof net.minecraft.entity.player.EntityPlayer ? entity.getEyeHeight() : entity.height * .5;
        return DynamicLightRenderSource.at(field, x, y, z);
    }
    private static void updateRenderSources() {
        if (owner == null || fields.isEmpty()) {
            renderSources = Map.of();
            publish();
            return;
        }
        var next = new HashMap<Integer, DynamicLightRenderSource>();
        var invalidated = new ArrayList<DynamicLightRenderSource>();
        for (var entry : fields.entrySet()) {
            var current = source(entry.getKey(), entry.getValue(), 1, false);
            var previous = renderSources.get(entry.getKey());
            if (current.movedFrom(previous)) {
                if (previous != null)
                    invalidated.add(previous);
                invalidated.add(current);
            } else
                current = previous;
            next.put(entry.getKey(), current);
        }
        if (invalidated.isEmpty())
            return;
        renderSources = Map.copyOf(next);
        ++generation;
        // Publish before scheduling workers: each new mesh must see the new positions.
        publish();
        invalidated.forEach(DynamicLightClient::invalidate);
    }
    private static void invalidate(DynamicLightRenderSource source) {
        if (owner == null || source == null)
            return;
        int r = (int) Math.ceil(DynamicLightField.RANGE) + 1;
        int x = (int) Math.floor(source.x()), y = (int) Math.floor(source.y()), z = (int) Math.floor(source.z());
        mark(x - r, y - r, z - r, x + r, y + r, z + r);
    }
    /** Continuous vertex light; sample the visible side's mask without moving the distance evaluation. */
    public static void sampleSurface(double x, double y, double z, int nx, int ny, int nz, float[] light) {
        Arrays.fill(light, 0);
        ReadView view = MESH_VIEW.get();
        if (view == null)
            view = publication;
        for (var entry : view.sources.entrySet()) {
            var source = entry.getValue();
            DynamicLightVisualSample.mergeSurface(source.field(), source.x(), source.y(), source.z(), x, y, z,
                x + nx * .501, y + ny * .501, z + nz * .501, false, light);
        }
    }
    public static float surfaceBrightness(float[] light) {
        ReadView view = MESH_VIEW.get();
        if (view == null)
            view = publication;
        return view.projected ? Math.max(light[0], Math.max(light[1], light[2])) : light[3];
    }
    /** Object light is sampled per draw; terrain uses immutable 20 Hz positions instead. */
    public static void sampleObject(int id, double x, double y, double z, float partial, float[] light) {
        Arrays.fill(light, 0);
        for (var entry : fields.entrySet())
            source(entry.getKey(), entry.getValue(), partial, true).sample(x, y, z, entry.getKey() == id, light);
    }
    private static void invalidate(DynamicLightField before, DynamicLightField after) {
        if (owner != null && before != null && after != null
            && Math.abs((long) before.x - after.x) <= meshRadius(before) + meshRadius(after)
            && Math.abs((long) before.y - after.y) <= meshRadius(before) + meshRadius(after)
            && Math.abs((long) before.z - after.z) <= meshRadius(before) + meshRadius(after)) {
            // Normal movement shares most of the affected sections. Issue one rebuild request,
            // rather than immediately invalidating the same section a second time.
            int a = meshRadius(before), b = meshRadius(after);
            mark(Math.min(before.x - a, after.x - b), Math.min(before.y - a, after.y - b),
                Math.min(before.z - a, after.z - b),
                Math.max(before.x + a, after.x + b), Math.max(before.y + a, after.y + b),
                Math.max(before.z + a, after.z + b));
        } else {
            // Do not rebuild the empty gap between distant teleports.
            invalidate(before);
            invalidate(after);
        }
    }
    private static void invalidate(DynamicLightField field) {
        if (field == null || owner == null)
            return;
        int r = meshRadius(field);
        mark(field.x - r, field.y - r, field.z - r, field.x + r, field.y + r, field.z + r);
    }
    private static int meshRadius(DynamicLightField field) {
        return Math.min(field.radius, (int) Math.ceil(DynamicLightField.RANGE)) + 1;
    }
    private static void mark(int x, int y, int z, int xx, int yy, int zz) {
        if (!DynamicLightRebuilds.invalidate(owner, x, y, z, xx, yy, zz))
            DynamicLightRebuilds.markVanilla(owner, x, y, z, xx, yy, zz);
    }

}
