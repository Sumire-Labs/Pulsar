# Pulsar Lighting Engine

## Overview

Pulsar is a full RGB colored lighting engine for Minecraft 1.12.2, inspired by SuperNova. It replaces the vanilla lighting engine with queue-based breadth-first search propagation inspired by Starlight.

Choose between a conventional, non-colored SCALAR mode like Starlight and a full-color RGB mode like SuperNova.

## Dependencies

- MixinBooter 11.18 or newer
- Cleanroom 0.7.14 or newer is recommended, but not required.

## Features

- RGB colored lighting: Calculates block light and sky light per RGB channel. It reflects the color of each light source and of light that has passed through blocks such as stained glass.
  - Seven RGB blend modes: additive, squared weight, linear weight, OkLab, vivid, MAXIMUM and LEGACY.
- SCALAR mode: Conventional, non-colored lighting, the same as Starlight.
- Dynamic lights: Held or dropped light-emitting blocks and lava buckets give off light, as do burning mobs and players. Walls and stained glass are taken into account, and there is no limit on the number of light sources. Choose between visual-only light and light that also affects gameplay such as mob spawning.
- Asynchronous and parallel processing: Runs server-side light propagation on separate worker threads. The number of threads is configurable.
- Batched updates: Groups the lighting updates caused by large numbers of block changes.
- Light data caching: Saves calculated light in chunk NBT to skip recalculation when chunks are loaded.
- Natural lighting for Thaumcraft crystals.
- RGB support for glass from mods such as Chisel and Xtones.
- An [API](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/src/main/java/com/sumirelabs/pulsar/api/package-info.java) for other mods (colors, translucency, face occlusion, dynamic light registration and more).
- Pulsar settings pages in Celeritas' video settings.
- RGB and dynamic light support for blocks from many mods.
- Various bug fixes and compatibility additions that are too many to list here.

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
- CBMultipart: Standard microblocks inherit their materials' light source colors. Custom parts retain neutral emission unless handled by a dedicated integration.
- Height extensions: Pulsar uses `World.getHeight()` for worlds starting at Y=0 with sections stored in ascending order. The height mod supplies extended chunk storage and client synchronization. Depths Update worlds use their own section mapping, including negative Y.
- Thaumcraft: Adds smooth lighting to crystals.
- Celeritas: Supports its rendering pipeline.
- Demonica Shader: Tested and confirmed working with Complementary Reimagined.
  - Compatibility with forks such as Pintonium, Actinium and Impetus is not guaranteed.
- OptiFine: Supported in SCALAR mode only.
- ArchitectureCraft (Renovated): Reflects opacity changes of its shapeable blocks in the lighting.
- Bedrock Ores: Updates the light emission of ore blocks to match the ore they contain.
- Chocolate Quest Repoured: Correctly recalculates light for blocks written directly during dungeon generation.
- Distant Horizons: Fixed chunks losing their contents or light when loaded from another thread.

### Incompatibilities

Pulsar completely replaces the lighting engine and is incompatible with other lighting engine mods.

- [Alfheim](https://www.curseforge.com/minecraft/mc-mods/alfheim-lighting-engine)
- Phosphor
- Hesperus
- Starlight-1.12
- The Aether II: Use [The Aether II: Phosphor Not Included](https://www.curseforge.com/minecraft/mc-mods/the-aether-ii-phosphor-not-included) instead.

### Mods with RGB presets

As of 0.7.7-beta, Pulsar includes presets for the following mods:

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

## License

[LGPL-3.0](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/LICENSE)
