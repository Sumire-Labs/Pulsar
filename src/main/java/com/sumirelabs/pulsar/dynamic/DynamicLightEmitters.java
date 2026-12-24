package com.sumirelabs.pulsar.dynamic;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToIntFunction;

import com.sumirelabs.pulsar.Pulsar;
import com.sumirelabs.pulsar.config.PulsarConfig;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.effect.EntityLightningBolt;
import net.minecraft.entity.item.*;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityCreeper;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.*;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.tileentity.TileEntityPiston;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.items.CapabilityItemHandler;

/**
 * Decides how much light an entity or block entity carries. Everything here runs on the server thread; the result is
 * the packed emission {@link DynamicLightGeometry#capture} propagates.
 */
public final class DynamicLightEmitters {

    // Hues at full brightness, 0xRGB. Each keeps one channel at 15 so the level is the peak in RGB mode.
    static final int DRAGON_BREATH = 0xC4F, SPECTRAL = 0xFE8, EXPERIENCE = 0xBF4, END_CRYSTAL = 0xFCF,
        SHULKER = 0xFFD, LIGHTNING = 0xCDF;
    /** Beam light sits on the beam column every this many blocks, only near players. */
    static final int BEAM_SPACING = 8, BEAM_PLAYER_RANGE = 96, BEAM_VERTICAL_RANGE = 24, BEAM_LEVEL = 13;
    private static final int DISPLAY_SLOTS = 9;

    private static final List<Handler<Entity>> ENTITY_HANDLERS = new CopyOnWriteArrayList<>();
    private static final List<Handler<TileEntity>> BLOCK_ENTITY_HANDLERS = new CopyOnWriteArrayList<>();
    private record Handler<T>(Class<?> type, ToIntFunction<Object> light) {
    }

    private DynamicLightEmitters() {}

    @SuppressWarnings("unchecked")
    public static <T extends Entity> void registerEntity(Class<T> type, ToIntFunction<? super T> light) {
        ENTITY_HANDLERS
            .add(new Handler<>(Objects.requireNonNull(type), (ToIntFunction<Object>) Objects.requireNonNull(light)));
    }
    @SuppressWarnings("unchecked")
    public static <T extends TileEntity> void registerBlockEntity(Class<T> type, ToIntFunction<? super T> light) {
        BLOCK_ENTITY_HANDLERS
            .add(new Handler<>(Objects.requireNonNull(type), (ToIntFunction<Object>) Objects.requireNonNull(light)));
    }

    /** API value: light level in bits 12..15 and the full-brightness hue {@code 0xRGB} below it. */
    public static int light(int level, int hue) {
        if (level < 0 || level > 15 || (hue & ~0xFFF) != 0)
            throw new IllegalArgumentException("Dynamic light needs a level of 0..15 and a 0xRGB hue");
        return level == 0 ? 0 : level << 12 | hue;
    }

    /** Converts a level and hue to an emission. SCALAR mode ignores the hue. */
    static int colored(int level, int hue, boolean rgb) {
        level = Math.max(0, Math.min(15, level));
        if (level == 0)
            return 0;
        if (!rgb)
            return level << 12 | level * 0x111;
        return level << 12 | ((hue >> 8 & 15) * level / 15) << 8 | ((hue >> 4 & 15) * level / 15) << 4
            | (hue & 15) * level / 15;
    }
    /** Dims an emission to {@code level}, keeping its hue. Brighter targets leave it unchanged. */
    /** Explosive light quality: off, a constant level, or a level that follows the fuse. */
    static final int EXPLOSIVE_OFF = 0, EXPLOSIVE_SIMPLE = 1, EXPLOSIVE_FANCY = 2;
    private static final int EXPLOSIVE_LEVEL = 10, TNT_FUSE = 80;

    /** Primed TNT light, as CeleritasDynamicLights computes it: FANCY brightens as the fuse runs out. */
    static int tntLevel(int quality, int fuse) {
        if (quality == EXPLOSIVE_SIMPLE)
            return EXPLOSIVE_LEVEL;
        if (quality != EXPLOSIVE_FANCY)
            return 0;
        float ratio = Math.max(0, Math.min(1, (float) fuse / TNT_FUSE));
        return (int) (-(ratio * ratio) * EXPLOSIVE_LEVEL) + EXPLOSIVE_LEVEL;
    }
    /** Swelling creeper light, as CeleritasDynamicLights computes it from the flash intensity (0 to 1). */
    static int creeperLevel(int quality, float intensity) {
        if (intensity <= .001F)
            return 0;
        return switch (quality) {
            case EXPLOSIVE_SIMPLE -> EXPLOSIVE_LEVEL;
            case EXPLOSIVE_FANCY -> (int) (intensity * EXPLOSIVE_LEVEL);
            default -> 0;
        };
    }

    static int dimmed(int emission, int level) {
        int scalar = emission >>> 12 & 15;
        if (scalar <= level)
            return emission;
        if (level <= 0)
            return 0;
        int result = level << 12;
        for (int shift = 0; shift < 12; shift += 4)
            result |= ((emission >>> shift & 15) * level / scalar) << shift;
        return result;
    }
    private static int api(int value, boolean rgb) {
        return colored(value >>> 12 & 15, value & 0xFFF, rgb);
    }

    // ---- Configured overrides -------------------------------------------------------------------------------------

    /**
     * Parsed {@code id=level} or {@code id=level:RGB} entries, and the level found for each class asked about so far.
     * Unparseable entries are skipped with a warning.
     */
    record Levels(String[] source, Map<String, Integer> values, Map<Class<?>, Optional<Integer>> byClass) {

        static Levels parse(String[] entries) {
            Map<String, Integer> values = new HashMap<>();
            for (String raw : entries) {
                String entry = raw.trim();
                int split = entry.lastIndexOf('=');
                try {
                    if (split <= 0)
                        throw new IllegalArgumentException();
                    String[] value = entry.substring(split + 1).trim().split(":");
                    if (value.length > 2)
                        throw new IllegalArgumentException();
                    int level = Integer.parseInt(value[0].trim());
                    int hue = value.length == 2 ? Integer.parseInt(value[1].trim(), 16) : 0xFFF;
                    values.put(entry.substring(0, split).trim(), level == 0 ? 0 : light(level, hue));
                } catch (IllegalArgumentException invalid) {
                    Pulsar.LOGGER.warn("Ignoring dynamic light entry \"{}\"; expected id=level or id=level:RGB", raw);
                }
            }
            return new Levels(entries, Map.copyOf(values), new ConcurrentHashMap<>());
        }

    }
    private static volatile Levels entityLevels = Levels.parse(new String[0]),
        blockEntityLevels = Levels.parse(new String[0]);
    private static volatile String[] displaySource;
    private static final Map<Class<?>, Boolean> DISPLAYS = new ConcurrentHashMap<>();
    private static final ClassValue<String> ENTITY_IDS = new ClassValue<>() {

        @Override
        @SuppressWarnings("unchecked")
        protected String computeValue(Class<?> type) {
            var id = Entity.class.isAssignableFrom(type) ? EntityList.getKey((Class<? extends Entity>) type) : null;
            return id == null ? "" : id.toString();
        }

    };
    private static final ClassValue<String> BLOCK_ENTITY_IDS = new ClassValue<>() {

        @Override
        @SuppressWarnings("unchecked")
        protected String computeValue(Class<?> type) {
            var id = TileEntity.class.isAssignableFrom(type)
                ? TileEntity.getKey((Class<? extends TileEntity>) type)
                : null;
            return id == null ? "" : id.toString();
        }

    };

    private static Levels levels(Levels current, String[] configured, boolean entities) {
        if (current.source() == configured)
            return current;
        var parsed = Levels.parse(configured);
        if (entities)
            entityLevels = parsed;
        else
            blockEntityLevels = parsed;
        return parsed;
    }
    /** A configured level for this class or the nearest superclass listed by registry ID or class name. */
    private static Integer configured(Levels levels, Class<?> type, ClassValue<String> ids) {
        if (levels.values().isEmpty())
            return null;
        var known = levels.byClass().get(type);
        if (known != null)
            return known.orElse(null);
        Integer value = null;
        for (Class<?> c = type; value == null && c != null && c != Object.class; c = c.getSuperclass()) {
            value = levels.values().get(ids.get(c));
            if (value == null)
                value = levels.values().get(c.getName());
        }
        levels.byClass().put(type, Optional.ofNullable(value));
        return value;
    }
    static boolean isItemDisplay(Class<?> type) {
        String[] configured = PulsarConfig.dynamicLights.itemDisplayBlockEntities;
        if (displaySource != configured) {
            DISPLAYS.clear();
            displaySource = configured;
        }
        Boolean known = DISPLAYS.get(type);
        return known != null ? known : DISPLAYS.computeIfAbsent(type, t -> {
            var names = Set.of(configured);
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass())
                if (names.contains(c.getName()) || names.contains(BLOCK_ENTITY_IDS.get(c)))
                    return true;
            return false;
        });
    }

    // ---- Entities -------------------------------------------------------------------------------------------------

    /**
     * False only for an entity that certainly carries no light. Nearly all entities are mobs with empty hands, and there
     * can be thousands of them every tick, so this comes before looking up their chunk or their health.
     */
    static boolean mayEmit(Entity entity) {
        if (entity.isBurning() || handled(ENTITY_HANDLERS, entity) || configured(
            levels(entityLevels, PulsarConfig.dynamicLights.entityLightLevels, true), entity.getClass(),
            ENTITY_IDS) != null)
            return true;
        if (entity instanceof EntityItem item)
            return DynamicLightGeometry.mayEmit(item.getItem());
        if (entity instanceof EntityItemFrame frame)
            return DynamicLightGeometry.mayEmit(frame.getDisplayedItem());
        if (entity instanceof EntityLivingBase living)
            return living instanceof EntityEnderman || living instanceof EntityBlaze || living instanceof EntityMagmaCube
                || living instanceof EntityCreeper && living instanceof CreeperFuse fuse
                    && fuse.pulsar$flashIntensity() > 0
                || DynamicLightGeometry.mayEmit(living.getHeldItemMainhand())
                || DynamicLightGeometry.mayEmit(living.getHeldItemOffhand());
        return true;
    }
    /** Light carried by a non-player entity, or 0. Flashing TNT and creepers are decided by the caller. */
    static int entity(World world, Entity entity, BlockPos pos, boolean rgb) {
        var options = PulsarConfig.dynamicLights;
        Integer override = configured(levels(entityLevels, options.entityLightLevels, true), entity.getClass(),
            ENTITY_IDS);
        if (override != null)
            return api(override, rgb);
        int light = builtIn(world, entity, pos, rgb);
        if (entity.isBurning() && !(entity instanceof EntityItem)
            && !(entity instanceof EntityLivingBase living && !living.isEntityAlive()))
            light = DynamicLightField.merge(light, DynamicLightGeometry.fireEmission(world, pos, rgb));
        for (var handler : ENTITY_HANDLERS)
            if (handler.type().isInstance(entity))
                light = DynamicLightField.merge(light, call(handler, entity, rgb));
        return light;
    }
    private static int builtIn(World world, Entity entity, BlockPos pos, boolean rgb) {
        if (entity instanceof EntityItem item)
            return DynamicLightGeometry.itemEmission(world, pos, item.getItem(), rgb);
        if (entity instanceof EntityItemFrame frame)
            return DynamicLightGeometry.itemEmission(world, pos, frame.getDisplayedItem(), rgb);
        if (entity instanceof EntityLivingBase living) {
            if (!living.isEntityAlive() || living instanceof EntityPlayer)
                return 0;
            int light = DynamicLightField.merge(
                DynamicLightGeometry.itemEmission(world, pos, living.getHeldItemMainhand(), rgb),
                DynamicLightGeometry.itemEmission(world, pos, living.getHeldItemOffhand(), rgb));
            if (living instanceof EntityEnderman enderman && enderman.getHeldBlockState() != null)
                light = DynamicLightField.merge(light, state(world, pos, enderman.getHeldBlockState(), rgb));
            if (living instanceof EntityBlaze)
                light = DynamicLightField.merge(light,
                    dimmed(DynamicLightGeometry.fireEmission(world, pos, rgb), 10));
            if (living instanceof EntityMagmaCube cube)
                light = DynamicLightField.merge(light, dimmed(state(world, pos, Blocks.LAVA.getDefaultState(), rgb),
                    cube.squishFactor > .6F ? 11 : 8));
            return light;
        }
        if (entity instanceof EntityFallingBlock falling)
            return falling.getBlock() == null ? 0 : state(world, pos, falling.getBlock(), rgb);
        if (entity instanceof EntityWitherSkull)
            return 0;
        if (entity instanceof EntityDragonFireball)
            return colored(14, DRAGON_BREATH, rgb);
        if (entity instanceof EntityFireball)
            return dimmed(DynamicLightGeometry.fireEmission(world, pos, rgb), 14);
        if (entity instanceof EntitySpectralArrow)
            return colored(8, SPECTRAL, rgb);
        if (entity instanceof EntityXPOrb)
            return colored(6, EXPERIENCE, rgb);
        if (entity instanceof EntityEnderCrystal)
            return colored(14, END_CRYSTAL, rgb);
        if (entity instanceof EntityFireworkRocket)
            return dimmed(DynamicLightGeometry.fireEmission(world, pos, rgb), 12);
        if (entity instanceof EntityShulkerBullet)
            return colored(8, SHULKER, rgb);
        if (entity instanceof EntityMinecartFurnace cart && (cart.pushX != 0 || cart.pushZ != 0))
            return state(world, pos, Blocks.LIT_FURNACE.getDefaultState(), rgb);
        if (entity instanceof EntityLightningBolt)
            return colored(15, LIGHTNING, rgb);
        return 0;
    }
    private static int state(World world, BlockPos pos, net.minecraft.block.state.IBlockState state, boolean rgb) {
        try {
            return DynamicLightGeometry.stateEmission(world, pos, state, rgb);
        } catch (RuntimeException unsupported) {
            return 0; // A contextual mod block may need its own block entity at this position.
        }
    }
    private static <T> boolean handled(List<Handler<T>> handlers, Object source) {
        for (var handler : handlers)
            if (handler.type().isInstance(source))
                return true;
        return false;
    }
    private static int call(Handler<?> handler, Object source, boolean rgb) {
        try {
            int value = handler.light().applyAsInt(source);
            return value == 0 ? 0 : api(value, rgb);
        } catch (RuntimeException exception) {
            Pulsar.LOGGER.debug("Dynamic light handler for {} failed", handler.type().getName(), exception);
            return 0;
        }
    }

    // ---- Block entities -------------------------------------------------------------------------------------------

    /** Where a block entity's light starts: its own cell, or the cell above when its block is opaque. */
    static BlockPos blockEntityPos(World world, TileEntity tile) {
        BlockPos pos = tile.getPos();
        return world.getBlockState(pos).isOpaqueCube() ? pos.up() : pos;
    }
    /** Light of a block entity other than pistons and beacons, or 0. */
    static int blockEntity(World world, TileEntity tile, BlockPos pos, boolean rgb) {
        Integer override = configured(
            levels(blockEntityLevels, PulsarConfig.dynamicLights.blockEntityLightLevels, false), tile.getClass(),
            BLOCK_ENTITY_IDS);
        if (override != null)
            return api(override, rgb);
        int light = 0;
        if (isItemDisplay(tile.getClass()))
            for (ItemStack stack : displayed(tile))
                light = DynamicLightField.merge(light, DynamicLightGeometry.itemEmission(world, pos, stack, rgb));
        for (var handler : BLOCK_ENTITY_HANDLERS)
            if (handler.type().isInstance(tile))
                light = DynamicLightField.merge(light, call(handler, tile, rgb));
        return light;
    }
    /** False only for a block entity that certainly carries no light, which is nearly all of them. */
    static boolean mayEmit(TileEntity tile) {
        return tile instanceof TileEntityPiston || tile instanceof TileEntityBeacon || isItemDisplay(tile.getClass())
            || handled(BLOCK_ENTITY_HANDLERS, tile) || configured(
                levels(blockEntityLevels, PulsarConfig.dynamicLights.blockEntityLightLevels, false), tile.getClass(),
                BLOCK_ENTITY_IDS) != null;
    }
    private static List<ItemStack> displayed(TileEntity tile) {
        try {
            var handler = tile.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, null);
            List<ItemStack> stacks = new ArrayList<>();
            if (handler != null) {
                for (int i = 0, n = Math.min(DISPLAY_SLOTS, handler.getSlots()); i < n; i++)
                    stacks.add(handler.getStackInSlot(i));
            } else if (tile instanceof IInventory inventory) {
                for (int i = 0, n = Math.min(DISPLAY_SLOTS, inventory.getSizeInventory()); i < n; i++)
                    stacks.add(inventory.getStackInSlot(i));
            }
            return stacks;
        } catch (RuntimeException unsupported) {
            return List.of();
        }
    }

    // ---- Beacon beams ---------------------------------------------------------------------------------------------

    /** One light on a beacon beam. */
    record BeamLight(BlockPos pos, int emission) {
    }

    /**
     * Lights along an active beacon's beam, every {@link #BEAM_SPACING} blocks, limited to the stretch near players so a
     * beam to the sky does not cost thirty captures. The hue follows stained glass the way vanilla tints the beam.
     */
    static List<BeamLight> beam(World world, TileEntityBeacon beacon, boolean rgb) {
        if (beacon.getField(0) <= 0)
            return List.of();
        BlockPos base = beacon.getPos();
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (var player : world.playerEntities) {
            double dx = player.posX - base.getX() - .5, dz = player.posZ - base.getZ() - .5;
            if (dx * dx + dz * dz > BEAM_PLAYER_RANGE * BEAM_PLAYER_RANGE)
                continue;
            low = Math.min(low, (int) player.posY - BEAM_VERTICAL_RANGE);
            high = Math.max(high, (int) player.posY + BEAM_VERTICAL_RANGE);
        }
        if (low > high)
            return List.of();
        int top = Math.min(high, world.getHeight() - 1);
        List<BeamLight> lights = new ArrayList<>();
        float[] color = null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = base.getY() + 1; y <= top; y++) {
            pos.setPos(base.getX(), y, base.getZ());
            var state = world.getBlockState(pos);
            float[] glass;
            if (state.getBlock() == Blocks.STAINED_GLASS)
                glass = state.getValue(net.minecraft.block.BlockStainedGlass.COLOR).getColorComponentValues();
            else if (state.getBlock() == Blocks.STAINED_GLASS_PANE)
                glass = state.getValue(net.minecraft.block.BlockStainedGlassPane.COLOR).getColorComponentValues();
            else if (state.getLightOpacity(world, pos) >= 15 && state.getBlock() != Blocks.BEDROCK)
                break; // Vanilla stops the beam here.
            else
                glass = state.getBlock().getBeaconColorMultiplier(state, world, pos, base);
            if (glass != null)
                color = color == null
                    ? glass.clone()
                    : new float[]{(color[0] + glass[0]) / 2, (color[1] + glass[1]) / 2, (color[2] + glass[2]) / 2};
            if (y >= low && Math.floorMod(y - base.getY(), BEAM_SPACING) == 0)
                lights.add(new BeamLight(pos.toImmutable(), colored(BEAM_LEVEL, hue(color), rgb)));
        }
        return lights;
    }
    static int hue(float[] color) {
        if (color == null)
            return 0xFFF;
        float peak = Math.max(color[0], Math.max(color[1], color[2]));
        if (peak <= 0)
            return 0xFFF;
        int r = Math.round(color[0] / peak * 15), g = Math.round(color[1] / peak * 15),
            b = Math.round(color[2] / peak * 15);
        return r << 8 | g << 4 | b;
    }

}
