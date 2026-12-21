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
- Height extensions: Follows the section layout of Depths Update (including forks such as Depths Update Lite), Caves & Cliffs API (bundled with Depths Update 0.1.13 and required by 0.2.0 and later, in either section order) and CaveBiomesAPI, including negative Y. Other height mods, such as Expanded World Height, work when the world starts at Y=0 with sections stored upward: Pulsar reads `World.getHeight()` there. The height mod supplies extended chunk storage and client synchronization.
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
- Astral Sorcery
- BetterNether
- BiblioCraft
- Biomes O' Plenty
- Blood Magic
- Botania
- BuildCraft
- Charm
- Chisel
- Coloured Sea Lanterns
- Construct's Armory / Antique Armory
- Cyclic
- Dark Utilities
- Deep Mob Learning
- Embers / Embers Construct
- End Reborn
- Ender IO
- Exotic Birds
- Extra Utilities 2
- ExtraBotany
- Forestry
- Future MC
- Galacticraft
- GregTech CE Unofficial (GTCEu)
- Hyxcate
- Ice and Fire
- Immersive Engineering
- IndustrialCraft 2
- Inspirations
- Integrated Dynamics
- Journey Into The Light
- KAMI: Reborn
- Lazy AE2
- LegendGear Returns
- Mekanism / Mekanism Generators
- MIA
- More Mystcraft
- More Planets
- Mystcraft
- Natura / Natura Legacy
- Natural Pledge
- NetherEx
- New Crimson Revelations
- NuclearCraft
- Oceanic Expanse
- OpenBlocks
- OpenComputers
- Pam's HarvestCraft
- Planar Artifice
- ProjectRed
- Quark
- Railcraft
- Random Things
- Rustic
- Sakura
- Simply Light
- TAIGA
- Techguns
- Thaumcraft
- Thaumic Additions
- Thaumic Augmentation
- Thaumic Fracture
- Thaumic Tinkerer
- Thaumic Wonders
- The Aether (Aether Legacy)
- The Aurorian
- Thermal Expansion
- Thermal Foundation
- Tinker I/O
- Tinkers' Construct
- TofuCraft
- TorchMaster
- Twilight Forest
- Unseen's Dungeon Additions (BOMD/DA)
- Unseen's Nether Backport
- Valkyrien Skies
- Wild Caves 4
- Xtones

Luminous Forge fluids without a preset take their fluid's tint, such as Tinkers' Construct molten metals.

## Benchmarks

How long the server took to finish lighting after placing or breaking a glowstone block on the ground, under open sky:

![Block light update times](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-12-21/block-updates.png)

How long it took after removing or replacing the center block of a 64×64 stone roof at y = 254, which lets sky light fall about 250 blocks to the ground or shades it again:

![Sky light update times](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-12-21/sky-updates.png)

- Tested on 2026-12-21 via [Lightbench 2.0.1](https://github.com/Sumire-Labs/lightbench/releases/tag/2.0.1) on a Minecraft 1.12.2 dedicated server
- Compared vanilla, Alfheim 1.7, and Pulsar `0.8.0-beta` in SCALAR and RGB (`RGB_MAX`) modes
- Cleanroom 0.7.20-alpha and Java 25 with a 4 GiB heap, on a Ryzen AI MAX+ 395
- Each bar is the median of five runs; whiskers show the fastest and slowest run

Each update is a single block change, awaited before the next, so these numbers do not show FPS, chunk generation, many updates at once, or sending light to clients.

[Full results](https://github.com/Sumire-Labs/Pulsar/blob/main/assets/benchmarks/2026-12-21/results.md) · [Raw measurement data](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/assets/benchmarks/2026-12-21/measurement-evidence.zip)

## Credits

- [Starlight](https://github.com/PaperMC/Starlight): The foundation for the lighting engine's architecture and core algorithms.
- [SuperNova](https://github.com/GTNewHorizons/SuperNova): The source of the ported lighting engine, per-world task management, and packed RGB propagation code.
- [Alfheim](https://github.com/Red-Studio-Ragnarok/Alfheim): A reference for various lighting bug fixes.

## License

[LGPL-3.0](https://raw.githubusercontent.com/Sumire-Labs/Pulsar/main/LICENSE)
