package com.sumirelabs.pulsar.dynamic;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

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
    /** The view of the mesh this thread is building, or null outside a mesh. */
    public static ReadView meshView() {
        return MESH_VIEW.get();
    }
    /** The latest publication, which reads outside a mesh use. */
    public static ReadView published() {
        return publication;
    }
    /** Whether any light of the view can reach a cell. Without one, every sample of it is 0. */
    public static boolean lit(ReadView view) {
        return view.world != null && !view.fields.isEmpty();
    }
    /** {@link #sample(int, int, int)} for a view read once for several cells. The view must be {@link #lit}. */
    public static int sample(ReadView view, int x, int y, int z) {
        return view.reach.contains(x, y, z) ? cells().sample(view, x, y, z) : 0;
    }
    /** {@link #brightness(int)} for a cell sampled from this view. */
    public static int brightness(ReadView view, int cell) {
        return DynamicLightField.brightness(cell, view.projected);
    }
    /** One published generation of lights, with a number of its own. Callers outside this class only pass it back. */
    public record ReadView(long id, World world, Map<Integer, DynamicLightField> fields, boolean rgb,
        boolean projected, Map<Integer, DynamicLightRenderSource> sources, Reach reach, Map<Long, Nearby> nearby) {

        private static final AtomicLong IDS = new AtomicLong();

        ReadView(World world, Map<Integer, DynamicLightField> fields, boolean rgb, boolean projected,
            Map<Integer, DynamicLightRenderSource> sources) {
            this(IDS.incrementAndGet(), world, fields, rgb, projected, sources, Reach.of(fields.values()),
                new ConcurrentHashMap<>());
        }

        /**
         * The lights that can reach a block in section ({@code sx}, {@code sy}, {@code sz}). A terrain mesh
         * samples thousands of vertices in one section; testing every light in the world for each of them made
         * meshing cost grow with the total number of lights instead of the nearby ones.
         */
        Nearby nearby(int sx, int sy, int sz) {
            long key = (long) sx << 42 ^ (long) (sy & 0x1FFFFF) << 21 ^ sz & 0x1FFFFF;
            Nearby cached = LAST_NEARBY.get();
            if (cached != null && cached.view == this && cached.key == key)
                return cached;
            Nearby found = nearby.computeIfAbsent(key, k -> Nearby.of(this, k, sx, sy, sz));
            LAST_NEARBY.set(found);
            return found;
        }

    }
    /** Bounds of the blocks the lights of a view can reach. Most of what is drawn around a player lies outside. */
    private record Reach(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

        static Reach of(Collection<DynamicLightField> fields) {
            int minX = Integer.MAX_VALUE, minY = minX, minZ = minX, maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
            for (var field : fields) {
                minX = Math.min(minX, field.x);
                minY = Math.min(minY, field.y);
                minZ = Math.min(minZ, field.z);
                maxX = Math.max(maxX, field.x);
                maxY = Math.max(maxY, field.y);
                maxZ = Math.max(maxZ, field.z);
            }
            // No field is larger than this, and a light drawn away from the center of its field reaches less far.
            int r = DynamicLightField.CAPTURE_RADIUS;
            return new Reach(minX - r, minY - r, minZ - r, maxX + r, maxY + r, maxZ + r);
        }
        boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

    }
    /** Lights near one section, split by how {@link #sampleCell} and {@link #sampleSurface} read them. */
    private record Nearby(ReadView view, long key, DynamicLightRenderSource[] surface, DynamicLightField[] cellFields,
        DynamicLightRenderSource[] cellSources) {

        // Points sampled for a section lie within one block of it (vertex corners, cell centres, side masks).
        private static final int MARGIN = 1;

        static Nearby of(ReadView view, long key, int sx, int sy, int sz) {
            int minX = (sx << 4) - MARGIN, minY = (sy << 4) - MARGIN, minZ = (sz << 4) - MARGIN;
            int maxX = (sx << 4) + 16 + MARGIN, maxY = (sy << 4) + 16 + MARGIN, maxZ = (sz << 4) + 16 + MARGIN;
            var surface = new ArrayList<DynamicLightRenderSource>();
            for (var source : view.sources.values())
                if (source.field().hasVisualData() && reaches(source, minX, minY, minZ, maxX, maxY, maxZ))
                    surface.add(source);
            var fields = new ArrayList<DynamicLightField>();
            var sources = new ArrayList<DynamicLightRenderSource>();
            for (var entry : view.fields.entrySet()) {
                var field = entry.getValue();
                var source = view.sources.get(entry.getKey());
                boolean visual = field.hasVisualData() && source != null && source.field() == field;
                if (visual
                    ? reaches(source, minX, minY, minZ, maxX, maxY, maxZ)
                    : field.x + field.radius >= minX && field.x - field.radius <= maxX
                        && field.y + field.radius >= minY && field.y - field.radius <= maxY
                        && field.z + field.radius >= minZ && field.z - field.radius <= maxZ) {
                    fields.add(field);
                    sources.add(visual ? source : null);
                }
            }
            return new Nearby(view, key, surface.toArray(DynamicLightRenderSource[]::new),
                fields.toArray(DynamicLightField[]::new), sources.toArray(DynamicLightRenderSource[]::new));
        }
        /** Whether any point of the box is within the visual range of the source. */
        private static boolean reaches(DynamicLightRenderSource source, int minX, int minY, int minZ, int maxX,
            int maxY, int maxZ) {
            double dx = Math.max(0, Math.max(minX - source.x(), source.x() - maxX));
            double dy = Math.max(0, Math.max(minY - source.y(), source.y() - maxY));
            double dz = Math.max(0, Math.max(minZ - source.z(), source.z() - maxZ));
            return dx * dx + dy * dy + dz * dz < DynamicLightField.RANGE * DynamicLightField.RANGE;
        }

    }
    private static final ThreadLocal<Nearby> LAST_NEARBY = new ThreadLocal<>();
    private static volatile ReadView publication = new ReadView(null, Map.of(), false, false, Map.of());
    /** Publish one complete generation; mesh workers must never pair a new field with an old position. */
    static void publish() {
        var visible = effectiveFields();
        if (!visible.isEmpty() && owner instanceof DynamicLightWorld dynamicWorld
            && !dynamicWorld.pulsar$hasReceivedDynamicLight())
            dynamicWorld.pulsar$markDynamicLightReceived();
        publication = new ReadView(owner, visible, rgb, projected, renderSources);
    }

    // Local player light, computed on the client. The server's field for the local player arrives a tick or more
    // later and then waits for a mesh rebuild, so a torch taken in hand lit late and a running player's light lagged
    // behind or stopped at the edge of its last field. The client owns its own player's visual light instead.
    private static final int NOT_PREDICTING = Integer.MIN_VALUE;
    /** How often a still prediction is captured again, as the server refreshes still lights. */
    private static final int PREDICTION_REFRESH_TICKS = 10;
    private static int predictedId = NOT_PREDICTING;
    private static DynamicLightField predicted;
    private static net.minecraft.util.math.BlockPos predictedPos;
    private static int predictedEmission, predictionAge;
    private static boolean predictionFailureLogged;
    private static boolean predictionStale;

    /**
     * A block that light passes differently changed on the client. A player standing still keeps the same
     * prediction for several ticks, so a block it just broke stayed as dark as the solid block until the next
     * refresh. Capture again on this tick when the change is within the light's reach.
     */
    public static void blockChanged(World world, int x, int y, int z) {
        var at = predictedPos;
        if (world == owner && predicted != null && at != null
            && Math.abs(x - at.getX()) <= DynamicLightField.CAPTURE_RADIUS
            && Math.abs(y - at.getY()) <= DynamicLightField.CAPTURE_RADIUS
            && Math.abs(z - at.getZ()) <= DynamicLightField.CAPTURE_RADIUS)
            predictionStale = true;
    }

    /** Server fields with the local player's replaced by the client's prediction while predicting. */
    private static Map<Integer, DynamicLightField> effectiveFields() {
        if (predictedId == NOT_PREDICTING)
            return fields;
        var merged = new HashMap<>(fields);
        merged.remove(predictedId);
        if (predicted != null)
            merged.put(predictedId, predicted);
        return Map.copyOf(merged);
    }
    private static void predict(Minecraft mc) {
        var self = mc.player;
        var settings = com.sumirelabs.pulsar.config.PulsarConfig.dynamicLights;
        if (owner == null || self == null || self.world != owner || mode == DynamicLights.Mode.OFF
            || !settings.playerLightSources || self.isSpectator() || !self.isEntityAlive()) {
            stopPredicting();
            return;
        }
        var pos = new net.minecraft.util.math.BlockPos(self.posX, self.posY + self.getEyeHeight(), self.posZ);
        int emission;
        try {
            emission = DynamicLightField.merge(
                DynamicLightGeometry.itemEmission(owner, pos, self.getHeldItemMainhand(), rgb),
                DynamicLightGeometry.itemEmission(owner, pos, self.getHeldItemOffhand(), rgb));
            if (self.isBurning())
                emission = DynamicLightField.merge(emission, DynamicLightGeometry.fireEmission(owner, pos, rgb));
        } catch (RuntimeException unsupported) {
            emission = 0; // The server treats unsupported item states as no light too.
        }
        if (predictedId != NOT_PREDICTING && predictedId != self.getEntityId())
            stopPredicting();
        boolean starting = predictedId == NOT_PREDICTING;
        predictedId = self.getEntityId();
        if (emission == predictedEmission && pos.equals(predictedPos) && !starting && !predictionStale
            && (emission == 0 || ++predictionAge < PREDICTION_REFRESH_TICKS))
            return;
        DynamicLightField before = starting ? fields.get(predictedId) : predicted, after = null;
        if (emission != 0)
            try {
                after = DynamicLightGeometry.capture(owner, pos, emission, rgb).propagate();
            } catch (RuntimeException failure) {
                // Never hide the server's light because the client could not compute its own.
                if (!predictionFailureLogged) {
                    predictionFailureLogged = true;
                    com.sumirelabs.pulsar.Pulsar.LOGGER.warn("Cannot predict the local player's dynamic light",
                        failure);
                }
                stopPredicting();
                return;
            }
        predicted = after;
        predictedPos = pos;
        predictedEmission = emission;
        predictionAge = 0;
        predictionStale = false;
        updatePredictedSource();
        invalidate(before, after);
        DynamicLightRebuilds.flush(owner);
    }
    private static void stopPredicting() {
        if (predictedId == NOT_PREDICTING)
            return;
        int id = predictedId;
        DynamicLightField before = predicted;
        predictedId = NOT_PREDICTING;
        predicted = null;
        predictedPos = null;
        predictedEmission = 0;
        // Hand the light back to the server's field, if any.
        var positions = new HashMap<>(renderSources);
        positions.remove(id);
        var server = fields.get(id);
        if (server != null)
            positions.put(id, source(id, server, 1, false));
        renderSources = Map.copyOf(positions);
        ++generation;
        publish();
        invalidate(before, server);
    }
    private static void updatePredictedSource() {
        var positions = new HashMap<>(renderSources);
        positions.remove(predictedId);
        if (predicted != null)
            positions.put(predictedId, source(predictedId, predicted, 1, false));
        renderSources = Map.copyOf(positions);
        ++generation;
        publish();
    }
    private static final ThreadLocal<ReadView> MESH_VIEW = new ThreadLocal<>();
    /** Scalar brightness and RGB vertex tint must use the same publication for an entire mesh. */
    public static final class MeshScope implements AutoCloseable {

        private final ReadView previous;
        private MeshScope() {
            previous = MESH_VIEW.get();
            if (previous == null)
                MESH_VIEW.set(publication);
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
    /**
     * Cells one thread sampled lately. Adjacent terrain vertices share most of the eight cells around them, and block
     * entities and particles ask for the same cells frame after frame. A cell stays the same for one publication.
     */
    private static final class CellCache {

        private final int[] xs, ys, zs, values;
        /** Publication each cell was sampled from. */
        private final long[] views;
        CellCache(int size) {
            xs = new int[size];
            ys = new int[size];
            zs = new int[size];
            values = new int[size];
            views = new long[size];
        }
        int sample(ReadView view, int x, int y, int z) {
            int i = (x * 31 + y * 103 + z * 317) & (values.length - 1);
            if (views[i] != view.id || xs[i] != x || ys[i] != y || zs[i] != z) {
                values[i] = sampleCell(view, x, y, z);
                xs[i] = x;
                ys[i] = y;
                zs[i] = z;
                views[i] = view.id;
            }
            return values[i];
        }

    }
    private static final ThreadLocal<CellCache> THREAD_CELLS = ThreadLocal.withInitial(() -> new CellCache(2048));
    /** For the client thread, which draws everything in sight and is slow to look up its thread-locals. */
    private static final CellCache CLIENT_CELLS = new CellCache(8192);
    private static volatile Thread clientThread;

    private static CellCache cells() {
        return Thread.currentThread() == clientThread ? CLIENT_CELLS : THREAD_CELLS.get();
    }
    public static int sample(World world, int x, int y, int z) {
        ReadView view = MESH_VIEW.get();
        return sample(view == null ? publication : view, world, x, y, z);
    }
    private static int sample(ReadView view, World world, int x, int y, int z) {
        return world == null || world != view.world || view.fields.isEmpty() ? 0 : sample(view, x, y, z);
    }
    private static int sampleCell(ReadView view, int x, int y, int z) {
        int value = 0;
        float[] light = SCRATCH.get();
        Arrays.fill(light, 0);
        var nearby = view.nearby(x >> 4, y >> 4, z >> 4);
        var fields = nearby.cellFields();
        var sources = nearby.cellSources();
        for (int i = 0; i < fields.length; i++) {
            if (sources[i] == null)
                value = DynamicLightField.merge(value, fields[i].get(x, y, z));
            else
                sources[i].sample(x + .5, y + .5, z + .5, false, light);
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
        if (mesh != null)
            return DynamicLightField.brightness(sample(mesh, world, x, y, z), mesh.projected);
        Integer objectLight = com.sumirelabs.pulsar.rgb.DynamicObjectLight.blockLight(world);
        if (objectLight != null)
            return objectLight;
        ReadView view = publication;
        return DynamicLightField.brightness(sample(view, world, x, y, z), view.projected);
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
        forgetPrediction();
        publish();
    }
    /** Drops the prediction without rebuilding: the world it lit is gone. */
    private static void forgetPrediction() {
        predictedId = NOT_PREDICTING;
        predicted = null;
        predictedPos = null;
        predictedEmission = 0;
        predictionAge = 0;
        predictionStale = false;
    }
    public static void tick() {
        clientThread = Thread.currentThread();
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
            forgetPrediction();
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
        predict(mc);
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
        if (packet.source == predictedId) {
            // The client shows its own prediction for the local player; keep the server's field for when it stops.
            fields = Map.copyOf(next);
            return;
        }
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
        var visible = effectiveFields();
        if (owner == null || visible.isEmpty()) {
            renderSources = Map.of();
            publish();
            return;
        }
        var next = new HashMap<Integer, DynamicLightRenderSource>();
        var invalidated = new ArrayList<DynamicLightRenderSource>();
        for (var entry : visible.entrySet()) {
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
        if (view.sources.isEmpty())
            return;
        var nearby = view.nearby((int) Math.floor(x) >> 4, (int) Math.floor(y) >> 4, (int) Math.floor(z) >> 4);
        for (var source : nearby.surface())
            DynamicLightVisualSample.mergeSurface(source.field(), source.x(), source.y(), source.z(), x, y, z,
                x + nx * .501, y + ny * .501, z + nz * .501, false, light);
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
        int replaced = predictedId;
        for (var entry : fields.entrySet())
            if (entry.getKey() != replaced)
                source(entry.getKey(), entry.getValue(), partial, true).sample(x, y, z, entry.getKey() == id, light);
        var own = predicted;
        if (replaced != NOT_PREDICTING && own != null)
            source(replaced, own, partial, true).sample(x, y, z, replaced == id, light);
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
