/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.config;

import java.io.File;
import java.io.IOException;

import org.apache.logging.log4j.LogManager;

import com.sumirelabs.pulsar.Reference;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * Forge {@link Config @Config}-based runtime configuration for Pulsar.
 *
 * <p>The config file lives at {@code config/pulsar.cfg} and is managed
 * automatically by Forge's {@link ConfigManager}. Values can be changed
 * at runtime through the Mod Options GUI; the {@link EventHandler}
 * re-syncs them on every {@link ConfigChangedEvent}.
 */
@Config(modid = Reference.MOD_ID, name = "pulsar")
public class PulsarConfig {

    public static DynamicLights dynamicLights = new DynamicLights();
    public static class DynamicLights {

        @Config.Comment("Enable dynamic lighting. Enabled by default. Restart to apply.")
        @Config.RequiresMcRestart public boolean enabled = true;

        @Config.Comment("Minimum ticks between movement updates. One tick is 50 ms at 20 TPS. Higher values reduce terrain rebuilds. Presets: 1 REALTIME, 2 FAST, 10 SLOW.")
        @Config.RangeInt(min = 1, max = 40) public int updateIntervalTicks = 1;
        @Config.Comment("Allow players to emit held and burning dynamic light.") public boolean playerLightSources = true;
        @Config.Comment({
            "Allow non-player entities to emit dynamic light: dropped items, items in item frames, items held",
            "by mobs and armor stands, blocks carried by endermen or falling, burning entities, blazes, magma cubes,",
            "fireballs, spectral arrows, experience orbs, end crystals, fireworks, shulker bullets, running furnace",
            "minecarts and lightning."}) public boolean entityLightSources = true;
        @Config.Comment({
            "Allow block entities to emit dynamic light: blocks pushed by pistons, the beams of active beacons",
            "near players, items shown on the block entities in itemDisplayBlockEntities, and blockEntityLightLevels."}) public boolean blockEntityLightSources = true;
        @Config.Comment({
            "Light levels for entities, overriding the built-in ones. Format: id=level or id=level:RGB, where",
            "id is an entity registry ID or a Java class name, level is 0..15 (0 disables the entity) and RGB is a",
            "three-digit hex hue used in RGB mode, for example minecraft:xp_orb=0 or minecraft:bat=6:FA4."}) public String[] entityLightLevels = {};
        @Config.Comment({
            "Light levels for block entities, in the same format as entityLightLevels. id is a block entity",
            "registry ID or a Java class name. Requires blockEntityLightSources."}) public String[] blockEntityLightLevels = {};
        @Config.Comment({
            "Block entities, by registry ID or Java class name (subclasses included), whose first nine stored",
            "items emit dynamic light, such as pedestals and tables that show their items. Requires blockEntityLightSources."}) public String[] itemDisplayBlockEntities = {
                "thaumcraft.common.tiles.crafting.TilePedestal",
                "vazkii.botania.common.block.tile.TileRuneAltar",
                "com.meteor.extrabotany.common.block.tile.TilePedestal",
                "de.ellpeck.actuallyadditions.mod.tile.TileEntityDisplayStand",
                "slimeknights.tconstruct.shared.tileentity.TileTable",
                "slimeknights.tconstruct.smeltery.tileentity.TileCastingTable",
                "WayofTime.bloodmagic.tile.TileAltar"
            };
        @Config.Comment("Extinguish carried or dropped torches when their source position is in water.") public boolean extinguishTorchesInWater = true;
        @Config.Comment("Additional item registry IDs extinguished in water when extinguishTorchesInWater is enabled.") public String[] waterSensitiveItems = {};
        @Config.Comment("Primed TNT light: 0 OFF, 1 SIMPLE (constant level 10), 2 FANCY (brightens to 10 as the fuse runs out).")
        @Config.RangeInt(min = 0, max = 2) public int tntLightingQuality = 2;
        @Config.Comment("Swelling creeper light: 0 OFF, 1 SIMPLE (constant level 10), 2 FANCY (brightens to 10 as it swells).")
        @Config.RangeInt(min = 0, max = 2) public int creeperLightingQuality = 2;

        @Config.Comment({"Mode used when dynamic lighting is enabled. The default is GAMEPLAY.",
            "Server-authoritative held and dropped block light sources and lava buckets.",
            "Burning mobs and players also emit light using the fire source palette.",
            "Open-air dynamic light has a round 7.75-block falloff; obstacles and colored filters still absorb light.",
            "VISUAL changes rendering only. OFF is a legacy way to disable dynamic lighting.",
            "GAMEPLAY also changes server light queries (for example mob spawning).",
            "Enabled modes require compatible Pulsar clients. No dynamic light is saved in chunks.",
            "Disable other dynamic-light mods to avoid duplicate lighting. Restart to apply."})
        @Config.RequiresMcRestart public com.sumirelabs.pulsar.dynamic.DynamicLights.Mode mode = com.sumirelabs.pulsar.dynamic.DynamicLights.Mode.GAMEPLAY;

    }
    public enum LightingMode {
        SCALAR, RGB
    }
    @Config.Comment({"RGB block and sky light. SCALAR preserves the original engine and memory layout.",
        "RGB adds server-authoritative color; rgbGameplayLight selects gameplay brightness behavior.",
        "A server with Pulsar must use RGB too. On a server without Pulsar, the client computes color",
        "itself and keeps that server's brightness. Restart Minecraft and the server to apply.",
        "SCALAR is the default; existing explicit RGB settings are retained."})
    @Config.RequiresMcRestart public static LightingMode lightingMode = LightingMode.SCALAR;

    @Config.Comment({"Whether the client has completed the one-time lighting mode selection for this instance.",
        "False opens the selection screen at the next main menu. Dedicated servers do not show this screen.",
        "Modpacks can set this to true to keep their configured lighting mode without prompting."}) public static boolean lightingModeSelected = false;

    @Config.Comment({"Client RGB blend: MAXIMUM, ADDITIVE, SQUARED_WEIGHT, LINEAR_WEIGHT, OKLAB or VIVID.",
        "MAXIMUM uses the brightest value per channel; full daylight stays neutral around colored sources.",
        "LEGACY retains the original prototype appearance for comparisons.",
        "Applies in-game without a restart; existing terrain is rebuilt when the mode changes.",
        "Ignored in SCALAR mode. This client blend setting does not change gameplay brightness."}) public static volatile com.sumirelabs.pulsar.rgb.RgbTintBlendMode rgbBlendMode = com.sumirelabs.pulsar.rgb.RgbTintBlendMode.SQUARED_WEIGHT;

    @Config.Comment({"Server RGB gameplay brightness policy; ignored in SCALAR mode.",
        "RGB_MAX derives block/sky brightness from the brightest RGB component, like SuperNova.",
        "It avoids an additional scalar propagation pass; color absorption also affects spawning.",
        "VANILLA keeps a separate scalar propagation pass to retain the existing gameplay brightness.",
        "RGB_MAX requires compatible Pulsar clients for authoritative lighting. Restart to apply."})
    @Config.RequiresMcRestart public static com.sumirelabs.pulsar.rgb.RgbSettings.GameplayLight rgbGameplayLight = com.sumirelabs.pulsar.rgb.RgbSettings.GameplayLight.RGB_MAX;

    @Config.Ignore public static final int CURRENT_CONFIG_VERSION = 4;

    // ASM discovery can initialize this class before mod preInit. Do the migration
    // before either that injection or our explicit ConfigManager registration.
    static {
        if (Launch.minecraftHome != null) {
            final File file = new File(new File(Launch.minecraftHome, "config"), "pulsar.cfg");
            try {
                if (PulsarConfigVersion.prepare(file, CURRENT_CONFIG_VERSION)) {
                    LogManager.getLogger("Pulsar Config").info(
                        "Prepared Pulsar Config Version {}",
                        CURRENT_CONFIG_VERSION);
                }
            } catch (final IOException exception) {
                throw new IllegalStateException("Cannot migrate Pulsar config: " + file, exception);
            }
        }
    }

    @Config.Comment({
        "Pulsar Config Version " + CURRENT_CONFIG_VERSION,
        "Do not edit this version. Managed by Pulsar.",
        "Version changes preserve existing settings; missing options use current defaults.",
        "Malformed config syntax regenerates the main config with current defaults."
    })
    @Config.RangeInt(min = CURRENT_CONFIG_VERSION, max = CURRENT_CONFIG_VERSION)
    @Config.RequiresMcRestart public static int configVersion = CURRENT_CONFIG_VERSION;

    @Config.Comment("Feature toggles") public static final Features features = new Features();
    @Config.Comment("Debug options") public static final Debug debug = new Debug();
    @Config.Comment("Lighting scheduling, contextual polling and memory tuning.") public static final Performance performance = new Performance();
    @Config.Comment({
        "Enable Pulsar's mob-spawn lighting gate. False uses vanilla spawn checks.",
        "This does not disable the lighting engine or mixins. Changes apply without a restart."
    }) public static boolean enabled = true;

    public static class Features {

        @Config.Comment({
            "Server side: poll tracked TileEntity emission/opacity with a shared per-world tick budget.",
            "Large source counts are spread over multiple ticks; see performance.tileEntityLight* settings.",
            "Disable to reduce sampling cost or diagnose compatibility; changing TileEntity lights may then stay stale.",
            "Normal block-change sampling remains enabled. Changes apply without a restart."
        }) public boolean trackTileEntityLight = true;

        @Config.Comment({
            "Use shared private work maps for /pulsar relight <radius>. Experimental; default false.",
            "Only affects manual relighting, not ordinary lighting updates. Applies to the next relight command."
        }) public boolean experimentalRangeRelight = false;

        @Config.Comment({
            "Client side: coalesce lighting render notifications within each tick. Default true.",
            "False sends notifications directly for comparison. Light values are unchanged.",
            "Changes apply without a restart."
        }) public boolean coalesceClientRenderUpdates = true;

        @Config.Comment({
            "Server-side lighting workers, including the integrated server in singleplayer.",
            "Default -1 selects logical CPU threads/3 automatically, clamped to 1..16.",
            "1..16 sets the pool size explicitly. 0 is kept for older configs and means 2.",
            "Tasks read a 5x5 chunk halo and write within 3x3; only read-only halos may overlap.",
            "More threads may increase CPU and memory use without improving FPS or latency.",
            "Restart Minecraft/the server to apply. Values are preserved while the config version matches."
        })
        @Config.RangeInt(min = -1, max = 16)
        @Config.RequiresMcRestart public int experimentalServerLightThreads = -1;

        @Config.Comment({
            "Shared client lighting budget per tick in milliseconds. Default 2 favors frame pacing.",
            "Sky and block tasks alternate. A task already running may exceed this soft limit.",
            "Higher values finish queued lighting sooner but can delay rendering. Client only.",
            "Changes apply to the next tick without a restart."
        })
        @Config.RangeInt(min = 1, max = 10) public int clientLightBudgetMs = 2;

        @Config.Comment({
            "Minimum block-light level for Thaumcraft 6's placed vis crystal clusters.",
            "0 keeps Thaumcraft's original emission. Default 10 is dimmer than a torch (14).",
            "Uses normal uncolored block-light propagation; held items are not affected.",
            "Restart Minecraft/the server to apply. Saved light is recalculated on chunk load.",
            "Stronger emission from other mods is preserved. Use matching settings on both sides."
        })
        @Config.RangeInt(min = 0, max = 15)
        @Config.RequiresMcRestart public int thaumcraftCrystalLightLevel = 10;

        @Config.Comment({
            "Allow the server to send chunks to clients before initial lighting has propagated.",
            "1.12.2 has no light-update packet, so light sent wrong stays wrong on the client",
            "until a block change. Chunks with valid persisted light are ready instantly, so",
            "keeping this off only delays freshly generated chunks by a few worker milliseconds."
        }) public boolean sendChunksWithoutLight = false;

    }

    public static class Performance {

        @Config.Comment({
            "Use the previous exclusive 5x5 chunk reservations in the shared server lighting pool.",
            "Default false permits overlapping read-only halos while preserving isolated 3x3 writes.",
            "Set true for compatibility diagnosis; nearby jobs then run less concurrently.",
            "Only affects the shared pool, not dedicated workers. Restart Minecraft/the server to apply."
        })
        @Config.RequiresMcRestart public boolean conservativeLightTaskReservations = false;

        @Config.Comment({
            "Maximum fallback TileEntity light samples per server tick, shared by all worlds. Default 4096.",
            "A round-robin cursor prevents starvation; larger source counts take multiple ticks to revisit.",
            "Sources whose light stays unchanged are revisited less often, up to every 16th pass.",
            "Explicit block changes, TileEntity installation/removal and worker misses are processed first",
            "and are not limited by this fallback budget. Changes apply without a restart."
        })
        @Config.RangeInt(min = 1, max = 1000000) public volatile int tileEntityLightSamplesPerTick = 4096;

        @Config.Comment({
            "Soft time limit in microseconds for fallback TileEntity light polling per server tick. Default 1000 (1 ms).",
            "Worlds with tracked sources share this limit, so loaded dimensions do not multiply the cost.",
            "Polling stops at the first of this limit and tileEntityLightSamplesPerTick.",
            "A single MOD callback cannot be interrupted and may exceed this limit.",
            "Lower budgets reduce tick cost but delay changes from MODs which do not notify light updates.",
            "Explicit update processing is not limited. Changes apply without a restart."
        })
        @Config.RangeInt(min = 1, max = 50000) public volatile int tileEntityLightBudgetMicros = 1000;

        @Config.Comment({
            "Maximum server ticks a finished chunk update waits for touching chunks whose light is still being",
            "calculated, so edits spanning several chunks (for example many machines switching at once) reach",
            "players in the same tick instead of appearing chunk by chunk. Default 4.",
            "0 sends each chunk as soon as its own light is ready. Changes apply without a restart."
        })
        @Config.RangeInt(min = 0, max = 40) public volatile int chunkPacketGroupWaitTicks = 4;

        @Config.Comment({
            "Total milliseconds per server world tick allowed for waiting on lighting during chunk unload.",
            "Default 10. Lower values reduce unload stalls but may invalidate saved light for recalculation.",
            "0 never waits for unfinished lighting; it does not discard blocks or bypass saved-light validation.",
            "Higher values allow more work to finish before unloading but may lengthen the server tick.",
            "Reload the world/restart the server to apply."
        })
        @Config.RangeInt(min = 0, max = 50)
        @Config.RequiresWorldRestart public int unloadLightWaitBudgetMs = 10;

        @Config.Comment({
            "Target number of idle calculation engines retained per world and light lane in the shared pool.",
            "Default 4. Higher values retain more memory and reduce engine allocation during bursts.",
            "0 disables this idle pool. Active jobs are never limited or cancelled by this setting.",
            "Dedicated server workers and client lanes retain their single reusable engine independently.",
            "Concurrent completions can briefly exceed this target. Reload the world/restart the server to apply."
        })
        @Config.RangeInt(min = 0, max = 16)
        @Config.RequiresWorldRestart public int cachedEnginesPerLane = 4;

    }

    public static class Debug {

        @Config.Comment({"Trace lighting/render update origins and Celeritas rebuilds in the normal game log.",
            "Opt-in diagnostics: exact counts, 1/64 sampled positions/callers, bounded maps, one summary per 200 client ticks.",
            "Celeritas positions are section coordinates; other positions are block coordinates."}) public volatile boolean traceLightUpdates = false;

        @Config.Comment("Emit per-tick stats to logs/pulsar-stats.log.") public boolean enableDebugStats = false;

        @Config.Comment({
            "Ticks per statistics log entry while enableDebugStats is true. Default 20 (about one second at 20 TPS).",
            "Smaller values give finer detail but increase log volume and formatting/disk overhead.",
            "Larger values aggregate a longer measurement window. Changes apply without a restart.",
            "Has no effect while statistics logging is disabled."
        })
        @Config.RangeInt(min = 1, max = 1200) public volatile int statsLogIntervalTicks = 20;

    }

    /** Calling this method initializes the version guard before registration reads the file. */
    public static void initialize() {
        try {
            // Cleanroom registers a config class on request, before its own scan of the mod.
            ConfigManager.class.getMethod("register", Class.class).invoke(null, PulsarConfig.class);
        } catch (NoSuchMethodException forge) {
            // Forge has no such method; it loads the classes it found by annotation.
            ConfigManager.sync(Reference.MOD_ID, Config.Type.INSTANCE);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot register the Pulsar config", failure);
        }
    }

    @Mod.EventBusSubscriber(modid = Reference.MOD_ID)
    public static class EventHandler {

        @SubscribeEvent
        public static void onConfigChanged(final ConfigChangedEvent.OnConfigChangedEvent event) {
            if (Reference.MOD_ID.equals(event.getModID())) {
                ConfigManager.sync(Reference.MOD_ID, Config.Type.INSTANCE);
            }
        }

    }

}
