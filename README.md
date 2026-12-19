# Pulsar Lighting Engine

## Overview

Pulsar is a lighting engine mod for Minecraft 1.12.2 (Forge and Cleanroom), based on Starlight and SuperNova.
On Forge it requires [MixinBooter](https://www.curseforge.com/minecraft/mc-mods/mixin-booter); Cleanroom includes it.
It replaces Minecraft's vanilla lighting engine with queue-based breadth-first search (BFS) light propagation derived from Starlight.
It offers a non-colored SCALAR lighting mode like Starlight and a full RGB colored lighting mode like SuperNova.

## Features

- RGB colored lighting: Calculates block light and sky light per RGB channel, accounting for light source colors and filtering through blocks such as stained glass.
- SCALAR mode: Uses conventional, non-colored lighting calculations, like Starlight.
- Dynamic lighting (gameplay lighting enabled by default) for light-emitting blocks and lava buckets held in either hand or dropped on the ground, with visual-only or gameplay lighting.
- Burning mobs and players also emit dynamic light using the fire source color, combined with any held light.
- Dynamic light uses a round 7.75-block falloff in open air, preserving source hues while respecting closed faces, opacity and colored-glass absorption. Detours around obstacles add attenuation.
- Asynchronous and parallel processing: Runs server-side light propagation on separate worker threads.
- Batched lighting updates: Groups lighting updates caused by large numbers of block changes.
- Light data caching: Saves calculated light data in chunk NBT to avoid recalculation when chunks are loaded.
- Various additional bug fixes and quality-of-life improvements not listed here.
- Natural lighting for Thaumcraft crystals.

Dynamic terrain lighting uses distance-based CPU samples and coalesced mesh updates on client ticks.
Players, held items and dropped items share a continuous per-draw sample for model brightness and RGB tint.
The server remains authoritative for obstruction, colored-glass absorption and GAMEPLAY light queries.
No separate per-frame dynamic-terrain shader or 64-source rendering cutoff is used.

### Fixed Bugs

- [MC-92](https://bugs.mojang.com/browse/MC-92)
- [MC-1531](https://bugs.mojang.com/browse/MC-1531)
- [MC-3329](https://bugs.mojang.com/browse/MC-3329)
- [MC-80966](https://bugs.mojang.com/browse/MC-80966)
- [MC-104532](https://bugs.mojang.com/browse/MC-104532)
- [MC-116690](https://bugs.mojang.com/browse/MC-116690)
- [MC-117067](https://bugs.mojang.com/browse/MC-117067)
- [MC-117094](https://bugs.mojang.com/browse/MC-117094)
- [MC-249343](https://bugs.mojang.com/browse/MC-249343)

### Compatibility

- Fancier Block Particles / Fanciest Block Particles: Applies RGB lighting to their 3D particles while preserving material colors, transparency and full-bright effects.
- JSON Paintings: Applies smooth lighting to paintings added by the mod.
- SpongeForge: Includes compatibility support for asynchronous lighting.
- Fluidlogged API: Accounts for the opacity and light emission of fluids stored inside blocks.
- Future MC: Warm lanterns and campfires, and pale cyan soul lanterns, retaining their original brightness and lit/unlit behavior.
- CBMultipart: Standard microblocks inherit their materials' light source colors. Custom parts retain neutral emission unless handled by a dedicated integration.
- ProjectRed: RGB emission for full-block lamps, multipart fixtures, light buttons, and light microblock materials, preserving their actual brightness and power state.
- Height extensions: Pulsar uses `World.getHeight()` for worlds starting at Y=0 with sections stored in ascending order. The height mod supplies extended chunk storage and client synchronization. Depths Update worlds use their own section mapping, including negative Y.
- Thaumcraft: Adds smooth lighting to crystals.
- Celeritas: Supports its rendering pipeline.
- Demonica Shader: Tested and confirmed working with Complementary Reimagined.
  - Compatibility with forks such as Pintonium and Impetus is not guaranteed.

### Incompatibilities

Pulsar completely replaces the lighting engine and is incompatible with other lighting engine mods.

- [Alfheim](https://www.curseforge.com/minecraft/mc-mods/alfheim-lighting-engine)
- Phosphor
- Hesperus
- Starlight-1.12
- OptiFine: Use Celeritas instead. Demonica Shader provides shader support, while Celeritas Extra and Celeritas Leaf Culling should cover the additional video options.
- Actinium: Targets Cleanroom 0.6.x, while Pulsar requires Cleanroom 0.7.14-alpha or newer within the 0.7.x series.
- The Aether II: Use [The Aether II: Phosphor Not Included](https://www.curseforge.com/minecraft/mc-mods/the-aether-ii-phosphor-not-included) instead.

## Configuration

- With Celeritas installed, the main settings are also on Pulsar's Lighting and Dynamic Lights pages in its video settings.
- `config/pulsar.cfg`: Selects the lighting mode and configures additional features.
  - Dynamic lights use distance-based mesh lighting, updated on client ticks with coalesced section rebuilds. Server RGB filtering and gameplay light remain authoritative.
  - `dynamicLights.enabled` turns dynamic lights on or off. It defaults to `true`; upgrading to config version 4 turns it on once in existing configurations.
  - `dynamicLights.mode` defaults to `GAMEPLAY`, which affects server light queries such as mob spawning. Choose `VISUAL` for rendering only. The server controls both settings, and changes take effect after a restart. Enabled modes require compatible Pulsar clients. Dynamic lights support held and dropped block items and lava buckets in SCALAR and RGB, with occlusion and colored-glass filtering. Stack size does not increase brightness. Other non-block item sources are not yet supported. Disable other dynamic-light mods to avoid duplicate lighting. Dynamic light is transient and never saved in chunk lighting data.
  - `dynamicLights.updateIntervalTicks` sets the minimum movement update interval (1–40 ticks, default 1). The server uses its setting for moving source fields. Each client uses its setting for terrain tracking. At 20 TPS, 1 tick is 50 ms.
  - `playerLightSources` and `entityLightSources` in the same category independently enable player sources and non-player sources. Both default to true. Non-player sources include dropped items, items in item frames, items held by mobs and armor stands, blocks carried by endermen or falling, burning entities, blazes, magma cubes, fireballs, spectral arrows, experience orbs, end crystals, fireworks, shulker bullets, running furnace minecarts and lightning.
  - `blockEntityLightSources` (default true) enables luminous blocks carried by moving pistons, active beacon beams near players, and the items shown on block entities listed in `itemDisplayBlockEntities` (pedestals and tables from Thaumcraft, Botania, ExtraBotany, Actually Additions, Tinkers' Construct and Blood Magic by default). Ordinary placed block lighting still uses the block's native emission.
  - `entityLightLevels` and `blockEntityLightLevels` override the light of an entity or block entity, by registry ID or class name: `id=level` or `id=level:RGB`, for example `minecraft:xp_orb=0` to turn experience orbs off. Mods can register their own sources with `com.sumirelabs.pulsar.api.DynamicLightSources`.
  - `extinguishTorchesInWater` defaults to true. It suppresses light from held or dropped torches when their source is in water. Add other emitting item IDs to `waterSensitiveItems` to give them the same behavior.
  - `tntLightingQuality` and `creeperLightingQuality` set the light of primed TNT and swelling creepers: 0 OFF, 1 SIMPLE (constant level 10), 2 FANCY (brightens to level 10 as the fuse runs out or the creeper swells, as in CeleritasDynamicLights). Both default to 2.
  - `lightingMode`: `SCALAR` (default, conventional, non-colored lighting) or `RGB` (RGB colored lighting).
  - `lightingModeSelected`: `false` by default. On the first client launch, choose SCALAR or RGB once for this instance; the selection sets this to `true`. Changing the active mode requires restarting Minecraft. Modpacks can set this to `true` to skip the prompt; dedicated servers use `lightingMode` directly.
  - `rgbGameplayLight`: `RGB_MAX` (default, uses the brightest RGB component as gameplay brightness; per-channel attenuation affects light checks such as mob spawning) or `VANILLA` (calculates non-colored lighting separately for gameplay light checks).
  - `rgbBlendMode`: Includes an optional `MAXIMUM` mode that combines block and sky light by taking the brightest value per channel. Full daylight stays neutral around colored sources. This controls normal rendering; shader packs handle their own shading.
  - `debug.traceLightUpdates`: Opt-in diagnostics for lighting queues, render requests, and Celeritas rebuilds. Logs a bounded summary every 200 client ticks; caller and position samples cover 1 in 64 requests.
- `config/pulsar-colors.cfg`: Defines light source colors.
- `config/pulsar-filters.cfg`: Defines attenuation for each RGB channel.

### Mods with RGB presets

Pulsar includes RGB presets for selected light sources from the following mods:

- Actually Additions
- Advanced Chimneys
- Advanced Rocketry
- Aether: Lost Content
- Applied Energistics 2
- Ars Magica 2: Rekindled
- BetterNether
- BiblioCraft
- Biomes O' Plenty
- Botania
- BuildCraft
- Charm
- Chisel
- Coloured Sea Lanterns
- Deep Mob Learning
- Embers / Embers Construct
- End Reborn
- Ender IO
- Exotic Birds
- Extra Utilities 2
- Forestry
- Future MC
- Galacticraft
- GregTech CE Unofficial (GTCEu)
- Ice and Fire
- Immersive Engineering
- Inspirations
- Integrated Dynamics
- Journey Into The Light
- Mekanism / Mekanism Generators
- MIA
- Natura / Natura Legacy
- NetherEx
- NuclearCraft
- OpenComputers
- Pam's HarvestCraft
- ProjectRed
- Quark
- Railcraft
- Random Things
- Rustic
- Simply Light
- TAIGA
- Techguns
- Thaumcraft
- Thaumic Additions
- Thaumic Augmentation
- The Aether (Aether Legacy)
- The Aurorian
- Thermal Expansion
- Thermal Foundation
- Tinker I/O
- Tinkers' Construct
- Twilight Forest
- Unseen's Dungeon Additions (BOMD/DA)
- Unseen's Nether Backport
- Xtones

Presets include selected crystals, luminous plants, working machines and glowing fluids, as well as lamps and torches. Coverage varies by mod version; blocks whose colors depend on their contents or custom APIs are not assigned a blanket fixed color.

These presets preserve each block's native light level, redstone behavior and contextual emission.

## API

Pulsar provides APIs for other mods to define light source colors and light transmission properties.

- `ColoredLightSource` / `PositionalColoredLightSource`: Define RGB emission based on block state or position.
- `ColoredTranslucency` / `PositionalColoredTranslucency`: Define per-channel RGB transmittance.
- `FaceLightOcclusion`: Define light opacity for individual block faces.
- `BlockLightColors` / `BlockLightFilters`: Register light source colors and minimum per-channel absorption for blocks or block states.
- `RegisterLightPropertiesEvent`: Forge event for registering light source colors and filters.
- `PackedLightColor`: Pack and unpack `0xRGB` values with components from 0 to 15, and convert to and from SuperNova's format.
- `LightColors`: Provides basic color constants.
- `ExtendedChunk` / `ExtendedWorld`: Query chunk lighting readiness and pending world lighting updates.

See the [API documentation](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/src/main/java/com/sumirelabs/pulsar/api/package-info.java) and [integration example](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/src/apiExample/java/example/pulsar/PulsarCompat.java) for details.

Starting with releases containing the Maven publishing workflow, the compile-only
API and its sources are published to Sumire Labs' Artifact Keeper:

```groovy
repositories {
    maven {
        url = 'https://artifact.sumirelabs.com/maven/releases'
        content { includeGroup 'com.sumirelabs' }
    }
}

dependencies {
    // Replace <version> with a published Pulsar release version.
    compileOnly 'com.sumirelabs:pulsar-api:<version>'
}
```

## Benchmarks

Measured on 2026-10-30 with Minecraft 1.12.2 / Cleanroom 0.6.13-alpha, comparing vanilla lighting, Alfheim 1.6, and Pulsar `0.6.0` in SCALAR and RGB (`RGB_MAX`) modes.

The charts measure dedicated-server latency from a block change through completed lighting, including the completion adapter. Each value is the median of four fresh-JVM run means; whiskers show the minimum and maximum. The CPU is a Ryzen AI MAX+ 395, with Java 25 and a fixed 4 GiB heap. Lower is better; axes use a logarithmic scale.

![Block light update completion times](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-10-30/block-updates.png)

![Sky light update completion times](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-10-30/sky-updates.png)

Vanilla passes the open-sky block-light test, but fails the roof fixture's initial stored sky-light validation, so no vanilla sky-update time is scored. RGB computes additional colored-light information. These repeated, individually awaited updates do not measure FPS, chunk generation, or concurrent update throughput.

See the [measured values and run ranges](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-10-30/results.md) and [raw measurement results](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-10-30/measurement-evidence.zip) for the full comparison.

For an end-to-end lighting check, the [dedicated-server play test](src/playTest/README.md) compares the light received over TCP with the color and brightness of a rendered wall in SCALAR and RGB clients.

## Credits

- [Starlight](https://github.com/PaperMC/Starlight): The foundation for the lighting engine's architecture and core algorithms.
- [SuperNova](https://github.com/GTNewHorizons/SuperNova): The source of the ported lighting engine, per-world task management, and packed RGB propagation code.
- [Alfheim](https://github.com/Red-Studio-Ragnarok/Alfheim): A reference for various lighting bug fixes.
- MDK-Collection (Sumire Labs): The 1.12.2 Forge development kit this project is built on.
- RetroFuturaGradle and JvmDowngrader: Build plugins for the Forge toolchain and for running modern Java source on Java 8.
- CleanroomVersioning: Build plugin for version management.
- TokenEnvoy: Build plugin for embedding metadata at build time.

## LLM Usage

LLMs are used to help write some of Pulsar's code and documentation.

## License

Pulsar is licensed under [LGPL-3.0](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/LICENSE.md).
