# CHANGELOG

All notable changes to Pulsar are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.8.6-beta] - 2026-12-30

### Bug Fixes

- **compat**: Light Caves & Cliffs Backport worlds below Y=0 again ([`da938f0`](https://github.com/Sumire-Labs/Pulsar/commit/da938f08526d7d03fd4da3d5b9953e843f2148f7))
- **compat**: Correct client light with Expanded World Height ([`0b4cc57`](https://github.com/Sumire-Labs/Pulsar/commit/0b4cc5736e93be880ddf74c835e019a9f349bcc5))
- **light**: Correct block light around large changes on SCALAR clients ([`02d5ace`](https://github.com/Sumire-Labs/Pulsar/commit/02d5ace9e0248aff37e5e4e01c42615326c5789d))

### Performance

- **dynamic**: Reuse light colors between frames ([`c712272`](https://github.com/Sumire-Labs/Pulsar/commit/c71227232663ace9fb3e5c825948161424f4e323))
- **dynamic**: Read the surroundings of XP orbs less often ([`50827ae`](https://github.com/Sumire-Labs/Pulsar/commit/50827ae51bf1ee2c2e7986f5775190fc56b51598))
- **compat**: Load chunks faster with Expanded World Height and Fluidlogged API ([`fdd9455`](https://github.com/Sumire-Labs/Pulsar/commit/fdd94550dfc69ee2cdaabe0dff78c6ad2f3d4710))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.5-beta...0.8.6-beta


## [0.8.5-beta] - 2026-12-28

### Bug Fixes

- **light**: Clear light behind freshly placed stairs and slabs ([`5b1785f`](https://github.com/Sumire-Labs/Pulsar/commit/5b1785fcf8119e654e5b8d6d8c9bff5fd3d5614d))
- **light**: Darken weak lamps side by side only once ([`5c8264b`](https://github.com/Sumire-Labs/Pulsar/commit/5c8264b9c99274c76c02290d9d4da3436700adeb))
- **light**: Fill dark cells at chunk borders ([`2100bed`](https://github.com/Sumire-Labs/Pulsar/commit/2100bede44693ef21032328f0d54a4a3e56ed004))
- **rgb**: Let green and blue light into new chunks ([`d4a785b`](https://github.com/Sumire-Labs/Pulsar/commit/d4a785b97569d56a52cd4cdd50d2c3f54c00b01e))
- **light**: Clear dark spots left where large builds were removed ([`d45b057`](https://github.com/Sumire-Labs/Pulsar/commit/d45b0570f43a915e5251dbb726eab2de7f21bc56))
- **light**: Update sky light around large block changes ([`a1b7372`](https://github.com/Sumire-Labs/Pulsar/commit/a1b7372e4ffdd44e098b154d8d561df678c6a191))
- **rgb**: Clear wrong light left by large builds near stained glass ([`f3f844d`](https://github.com/Sumire-Labs/Pulsar/commit/f3f844dba47a13bf789848b5e853d5e5a0ab8aaf))
- **light**: Correct rare wrong sky light near large builds ([`f7ccce4`](https://github.com/Sumire-Labs/Pulsar/commit/f7ccce4a68b6926576b94d359c7dc07baf1118d1))

### Performance

- **compat**: Speed up chunk loading with Fluidlogged in tall worlds ([`bce0570`](https://github.com/Sumire-Labs/Pulsar/commit/bce05701be565360d0e23ae1c1d8be3bace6445e))
- **light**: Only sample blocks that need it on chunk load ([`7833d6a`](https://github.com/Sumire-Labs/Pulsar/commit/7833d6afca23adbce644948f49150584ea1eebb4))
- **light**: Send light back only where it went dark ([`9f2ce49`](https://github.com/Sumire-Labs/Pulsar/commit/9f2ce497ef170477e837e28c465c66af52bf86b5))
- **light**: Skip sky light checks that cannot brighten anything ([`cd77fc0`](https://github.com/Sumire-Labs/Pulsar/commit/cd77fc0979fc48bd313dc99ae65a0d11dc789716))
- **rgb**: Make block writes cheaper ([`b20deab`](https://github.com/Sumire-Labs/Pulsar/commit/b20deab1bd54c2de3315ac45cda6da2895499ad1))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.4-release...0.8.5-beta


## [0.8.4-release] - 2026-12-26

### Bug Fixes

- **dynamic**: Stop lights from holding chunks and loading them again ([`faf82af`](https://github.com/Sumire-Labs/Pulsar/commit/faf82afff449fe280dd2b39a29080e10fda53a34))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.3-release...0.8.4-release


## [0.8.3-release] - 2026-12-26

### Refactor

- Replace AtomicReferenceArray, which some virus scanners flag ([`9cd3532`](https://github.com/Sumire-Labs/Pulsar/commit/9cd3532f0e0fb35a430d502657077d57c92abff2))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.2-release...0.8.3-release


## [0.8.2-release] - 2026-12-24

### Bug Fixes

- **light**: Send block events after the block changes they follow ([`742231f`](https://github.com/Sumire-Labs/Pulsar/commit/742231f648ea0749c33fa2e8ca136ccbe0617670))
- **rgb**: Stop opened blocks and new multiblocks from flashing black ([`f6a6890`](https://github.com/Sumire-Labs/Pulsar/commit/f6a68901e6365dea1bf8795f1399c00a10c5532f))

### Performance

- **dynamic**: Halve the server tick of moving lights ([`655f253`](https://github.com/Sumire-Labs/Pulsar/commit/655f25318c391c7f4a451953c6cd5023e1cd7932))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.1-release...0.8.2-release


## [0.8.1-release] - 2026-12-22

### Features

- **rgb**: Add presets for Wild Caves 4's glowing mushrooms ([`d442449`](https://github.com/Sumire-Labs/Pulsar/commit/d4424493d5ae99dea6e80d70d687d11fd27db568))
- **rgb**: Fill preset gaps found by auditing a 244-mod pack ([`c342bfc`](https://github.com/Sumire-Labs/Pulsar/commit/c342bfc297ea8f91be85c54a3c2a8fb02a0ccccf))

### Bug Fixes

- **rgb**: Keep empty sky sections NULL when installing the RGB maximum ([`f5603f8`](https://github.com/Sumire-Labs/Pulsar/commit/f5603f84c8cc7b33d5dfd584764828958bd5744a))
- **compat**: Read world height from Caves & Cliffs API ([`e5fc5a6`](https://github.com/Sumire-Labs/Pulsar/commit/e5fc5a6e4b629e3f164ce11f94079642e60c9fb2))
- **compat**: Keep Pulsar's chunk light hooks ahead of height mods ([`ba693f9`](https://github.com/Sumire-Labs/Pulsar/commit/ba693f93fea4f1b6f31270779025aa6c9fd21f98))
- **light**: Keep brighter light when a decrease re-seeds an emitter ([`6be0987`](https://github.com/Sumire-Labs/Pulsar/commit/6be09878e85bd9e393f4da2545488c77a965d878))
- **rgb**: Stop packed decreases from writing cleared light back ([`76e9917`](https://github.com/Sumire-Labs/Pulsar/commit/76e99171fce386fc9dddf704346fd3e8e439e0b4))
- **compat**: Load the spawn filter beside SpongeForge's spawner ([`34c7e6f`](https://github.com/Sumire-Labs/Pulsar/commit/34c7e6f46ba123b43cf39287007d3c1998e6bc95))
- **rgb**: Stop the vertex tint from reading past finished buffers ([`14ee921`](https://github.com/Sumire-Labs/Pulsar/commit/14ee921012ae8550cfcdc4302a8f0f65707ad7f4))

### Performance

- **light**: Skip the decrease when a block change cannot darken ([`99a5df2`](https://github.com/Sumire-Labs/Pulsar/commit/99a5df2cbdd4f5a345e54786957395db8a65fd96))
- **rgb**: Cut client-thread tint cost for particles and block entities ([`2fbd700`](https://github.com/Sumire-Labs/Pulsar/commit/2fbd70004f81d61a491d01c8cf47559a32a75bcc))
- **rgb**: Read particle draw state once per batch ([`61030f5`](https://github.com/Sumire-Labs/Pulsar/commit/61030f54b45365e6a196114c074c608ae8d39a87))

**Full Changelog**: https://github.com/Sumire-Labs/Pulsar/compare/0.8.0-beta...0.8.1-release


## [0.8.0-beta] - 2026-12-21

### Added

- Dynamic light for more entities: held items, item frames, projectiles, XP orbs, burning mobs and more.
- Dynamic light for beacon beams and item-display pedestals (`blockEntityLightSources`).
- `entityLightLevels` / `blockEntityLightLevels`: set or disable any entity's light, optionally tinted.
- `DynamicLightSources` API for other mods.
- Lighting and Dynamic Lights pages in Celeritas' video settings.
- CeleritasDynamicLights-style presets for Quality Mode and TNT/creeper light (OFF/SIMPLE/FANCY).
- RGB colors on servers without Pulsar, computed by the client.

### Changed

- Runs on Forge 1.12.2 (Java 8) as well as Cleanroom, from one jar; requires MixinBooter.
- Dynamic lights are on by default and no longer experimental.
- Dynamic light defaults match CeleritasDynamicLights at its highest quality.
- The local player's own dynamic light is computed on the client and follows without delay.
- Much faster terrain meshing with many dynamic lights (about 100 to 290 FPS with 240 lights).
- Moving dynamic lights keep up when many lights are loaded.
- About 45% less lighting worker time while generating chunks.
- The server always uses the shared lighting pool; `experimentalServerLightThreads=0` now means two.
- RGB: world generation skips relighting blocks whose color did not change (about a third less work).
- RGB: several lighting worker speedups for block changes and new chunks.
- World light queries no longer allocate objects.
- Appearance fixes for JSON Paintings, Fancier Block Particles and Celeritas can no longer block startup.
- Load test: ticks are timed from their start, and a new `dynamic` scenario has moving light sources.

### Removed

- `dedicatedServerBatchBudgetMs`.
- `tntFlashIntervalTicks` and `creeperFlashIntervalTicks`, replaced by the TNT and creeper light presets.
- The undocumented `-Dpulsar.rgb.packed=false` switch.

### Fixed

- Breaking a block while carrying a light no longer leaves the spot black for a moment.
- RGB: a broken block's spot and particles no longer stay black until the server's light arrives.
- A player without a network connection logging out no longer crashes a dedicated server.
- Another mod loading a block entity or entity no longer crashes the dynamic light tick.
- Light no longer leaks into solid blocks when a section gains a new kind of block.
- RGB: a block placed under open sky no longer keeps full skylight in and below it.
- RGB: colored light no longer washes out to white under the night sky.
- Position-dependent colored lights (e.g. ProjectRed lamps) light up a tick sooner, without a white flash.
- RGB: tile entities in mixed colored light blend smoothly instead of taking one color per block.
- RGB: sky light updates no longer reach into chunks that other lighting workers own.

## [0.7.7-beta] - 2026-12-08 - Fixes for Distant Horizons, Fluidlogged API and moving dynamic lights

### Changed

- Reduce lock contention between the server thread and lighting workers by using
  nonfair lighting locks.
- Check each chunk at most once when deciding whether a ready chunk should wait
  for its neighbours before being sent (`chunkPacketGroupWaitTicks`).

### Fixed

- Fix chunks left without tile entities, entities or light when another mod's
  thread loads them, for example Distant Horizons reading Immersive Engineering
  blocks next to an unloaded chunk. Pulsar threw `Light samples require the world
  thread` and aborted the chunk load; it now finishes its part on the world thread.
- Fix lighting workers failing on Fluidlogged API chunks during world generation.
  Its fluid data is not thread-safe and could be read halfway through a change;
  worker reads now retry briefly and otherwise treat the block as having no fluid,
  and the change that raced them still updates the light.
- Stop dynamic lights from blinking while their source moves, most visible when
  flying with a torch. With many dropped items or other light sources loaded, a
  moving player's light was refreshed only about once a second and its old light
  was removed before the new one arrived. Moving sources, players first, are now
  refreshed before stationary ones, the previous light stays until its replacement
  is ready, and a light that outruns its area stops at the edge instead of jumping
  back.

## [0.7.6-beta] - 2026-12-06 - It’s five days late, but happy birthday! Patches for various performance improvements and bug fixes

### Changed

- Reduce server tick time in modpacks with many machines and loaded dimensions.
  Fallback polling of TileEntity light sources backs off for sources whose light
  does not change, and `tileEntityLightSamplesPerTick` and `tileEntityLightBudgetMicros`
  now apply per server tick, shared by all dimensions, instead of per dimension.
  Light changes that mods announce are still applied immediately; silent changes
  may take up to about a second to appear.
- Send block updates that span several chunks to players in the same tick.
  Previously chunks were sent one by one as their light finished, so machines
  switching together (for example GregTech coils) could briefly look out of sync
  across chunk borders. Ready chunks now wait up to `chunkPacketGroupWaitTicks`
  (default 4) for touching chunks.
- Reduce RGB chunk-edge checks by stopping as soon as a mismatch is certain and
  reading block light filters once per block instead of once per face.
- Reduce terrain mesh rebuild cost in Forge's `VertexLighterSmoothAo` by reusing
  sampled opacity and sharing corner occlusion checks between sky and block light.
  Partial-block face checks now run once per face instead of once per vertex.
- Reduce allocation when reading chunk light. `Chunk.getLightFor` and
  `getLightSubtracted` no longer create a callback object on every call.
- Skip dynamic light lookups during rendering until the world receives its first
  dynamic light source, reducing terrain rebuild cost when Dynamic Lights are off.
- Spread initial gameplay-light synchronization for SCALAR clients on RGB_MAX
  servers across ticks using the same budget as RGB clients.

### Fixed

- Recover chunks whose lighting failed, for example when a mod block throws on a
  lighting worker. Such a chunk and its neighbours were never sent to players until
  the area unloaded. Pulsar now relights it after 1, 2 and 4 seconds and, if it still
  fails, sends its best available light without saving it, like SuperNova.
- RGB mode: keep skylight under stained glass at the filtered color all the way
  down, as SuperNova does. Filtered channels used to fade by one level per block
  below the glass, so rooms under colored glass roofs looked darker and more
  saturated with depth. Water and other blocks that weaken sky still attenuate it.
- Preserve sky and block light in empty sections when gameplay queries combine
  the two light levels and when the server sends a chunk to a client.
- Send lit chunks at the edge of a player's view and refresh affected sections
  when a neighbouring chunk later changes their light.
- Prevent stale sky light across chunk borders on the client after a section
  update. Sky light received in a section packet now also checks the borders with
  neighbouring chunks, as restored server chunks already did.
- Preserve light updates from block edits made during initial lighting, and
  filter the current tick's mob spawn candidates for pending lighting.
- Respect the open and closed faces of blocks implementing `FaceLightOcclusion`
  in SCALAR and RGB. Existing chunks rebuild older cached lighting when loaded.
- Include empty columns when computing a chunk's minimum height.

## [0.7.5-beta]

### Added

- Filter RGB light through all 16 colors of Chisel stained glass and panes,
  and all 16 Xtones Glaxx variants.

### Changed

- Spread the initial RGB lighting sync across server ticks when a player joins.
- Reduce server tick time in builds with many ArchitectureCraft: Renovated shapes
  by refreshing their cached light opacity when it changes. This includes version 0.9.1.
- Reduce redundant checks for position-dependent light values during bulk block placement.

### Fixed

- Use the base material's emission color for glowing ArchitectureCraft: Renovated
  0.9.1 shapes held in either hand or dropped as items, matching their placed appearance.
- Report lighting worker failures to callers waiting for a batch, including failures
  that occur while creating its lighting engine.

## [0.7.4-beta] - 2026-11-26

### Fixed

- Reduce frame stalls and direct-buffer exhaustion when rebuilding detailed terrain
  such as dense ArchitectureCraft shapes in the vanilla renderer.
- Fix a conflict with Expanded World Height when sending multi-block updates.

### Changed

- Support zero-based worlds with an extended height reported by `World.getHeight()`.
- Reduce allocations when retrying deferred chunk sends and skip unnecessary light
  reads during initial RGB block-light scans.

## [0.7.3-beta] - 2026-11-24

### Fixed

- Fix a startup crash when Celeritas replaces the vanilla terrain renderer.
  Verified with Celeritas 2.5.0-dev and 2.6.0-dev ([#32](https://github.com/Sumire-Labs/Pulsar/issues/32)).

### Changed

- Reduce temporary allocations during Forge and Celeritas lighting calculations.
  RGB terrain rendering now reuses nearby chunk lighting data while building each mesh.
- Reduce Dynamic Lights memory use by sharing identical occlusion data across color
  channels and avoiding redundant copies when building and transferring light data.
- Reduce memory use when loading saved RGB lighting by sharing identical light arrays
  until a channel changes. Speed up detection of all-zero light arrays when saving chunks.
- Speed up initial block lighting with Fluidlogged API 3.3.3 by skipping sections
  whose block palette and stored fluid data rule out light sources.

## [0.7.2] - 2026-11-23

### Added

- Add Dynamic Lights settings for movement update frequency, player and entity sources,
  light from blocks carried by pistons, water-sensitive items, and primed TNT and creeper flashes.

### Changed

- Reduce stuttering when walking with a light source by scheduling light-only updates to
  existing vanilla terrain meshes on the background chunk dispatcher.
- Reduce repeated light sampling during terrain rendering and limit RGB terrain updates
  to the area affected by changed light values.

### Fixed

- Apply handheld light to Fancier and Fanciest Block Particles in visual-only mode.

## [0.7.1-beta] - 2026-11-23

### Changed

- Default Dynamic Lights to `GAMEPLAY` in new configurations, so moving light sources
  affect server light checks such as mob spawning. Existing mode settings are preserved.

## [0.7.0-beta] - 2026-11-23

### Added

- Add experimental Dynamic Lights for both SCALAR and RGB. Held and dropped light sources, such as
  torches and lava buckets, illuminate their surroundings, as do burning mobs and players.
  In RGB mode, stained glass filters the color of that light.
- Dynamic Lights default to `VISUAL` for a purely visual effect like Celeritas Dynamic Lights.
  Set `dynamicLights.mode` in the server config to `GAMEPLAY` to include dynamic light
  in checks such as mob spawning, or `OFF` to disable it. Restart to apply the setting.
  Both enabled modes require compatible Pulsar clients.

### Fixed

- Smooth the color transitions between nearby RGB light sources when using shader packs.
  This fixes sharp bands across flat surfaces seen with Demonica 0.9.0 and Complementary Reimagined.

## [0.6.7-beta] - 2026-11-19

### Added

- Expand RGB presets across 20 mods to cover more crystals, luminous plants,
  candles, lanterns, working machines and glowing fluids, including sources from
  Actually Additions, Botania, Thaumcraft, Quark and Thermal Foundation.
  Presets preserve native light levels, contextual on/off behavior and custom color APIs.

### Fixed

- Register Thaumic Augmentation's Ancient Light using the actual stone block
  state, and add its glowing crusted stone variant.
- Apply Quark crystal-pane colors to the nine separately registered pane blocks.
- Prevent failed lighting tasks and exhausted retries from marking chunks ready
  or allowing incomplete light to be sent or saved as a valid cache.
- Stop RGB edge retries at their configured limit and report failed relights to
  waiting callers. Failures from older relight requests no longer affect newer ones.
- Publish RGB color data before announcing completed lighting in VANILLA gameplay
  light mode.

## [0.6.6-beta] - 2026-11-16

### Added

- Add industrial RGB presets for Mekanism's glowing plastic, refined blocks,
  energized smelters, superheating elements and heat/gas/bio generators.
- Sample Mekanism Glow Panel dye colors and GTCEu cable temperature on the
  world thread, including color changes without block-state changes.
- Add all 32 GTCEu normal/borderless lamp presets, preserving power, inversion,
  bloom and light-emission settings.
- Add Ender IO electric lights, light nodes, Cold Fire, painted glowstone,
  Liquid Sunshine and dye-specific enlightened glass/quartz presets.
- Add Actually Additions colored lamps, tiny torches and double-furnace presets.
  All presets retain native brightness and existing API/user overrides.

## [0.6.5-beta] - 2026-11-14

### Changed

- Update DevEnv.

### Removed

- Remove Actinium-specific renderer integration. Actinium targets Cleanroom 0.6.x;
  Pulsar requires Cleanroom 0.7.14-alpha or newer within the 0.7.x series.

### Fixed

- Respect closed outgoing block faces during SCALAR and RGB light recalculation,
  avoiding false mismatches and unnecessary relighting at chunk boundaries near
  slabs and other sided blocks.
- Release completed tasks and their chunk references from stale priority indexes
  when a lighting queue drains.
- Clear partially initialized engine caches after setup failures, so reused
  engines do not retain stale chunk data.
- Reject invalid saved light-nibble states on load, allowing corrupt caches to
  relight before they can cause errors on later saves.

## [0.6.4-beta] - 2026-11-08

### Changed

- Update DevEnv.

### Fixed

- Block light crossing the sealed horizontal boundary between adjacent upper
  and lower opaque slabs in SCALAR and RGB lighting (issue #29).
- Avoid dark bands on exposed wall faces next to slabs by sampling their visible
  cavity instead of the opaque wall's interior at covered vertices (issue #29).
- Rebuild older saved lighting with cache version 15 to remove leaked slab light.

## [0.6.3-beta] - 2026-11-06

### Added

- Add RGB source-color presets identified through ColoredLux's 1.12.2 Lux Packs:
  Quark candles, crystals and lanterns; Inspirations lights; Embers and Embers Construct;
  Immersive Engineering lanterns and balloons; Charm lamps; NetherEx and TAIGA sources;
  Deep Mob Learning; HarvestCraft candles; Coloured Sea Lanterns; Advanced Chimneys;
  Exotic Birds; Tinker I/O; and Tinkers' Construct's glowing block.
- Add an end-portal-colored preset for end gateways. All new presets retain the
  original contextual brightness and lit/unlit behavior, without creating new light sources.

### Changed

- Update DevEnv.
- Require Java 25 and Cleanroom Loader 0.7.14-alpha or newer within the 0.7.x series.

### Fixed

- Preserve the runtime name of Forge's five-argument `BufferBuilder.putColorRGBA`
  method when building production Mixins.
- Use the LWJGL texture-environment query supported by the new Cleanroom environment.

## [0.6.2]

### Added

- Add RGB lighting for Fancier Block Particles and Fanciest Block Particles,
  including their custom batched particle renderers.

## [0.6.1] - 2026-10-31

### Added

- Add RGB source-color presets for end rods and magma blocks.
- Add Future MC lantern, soul lantern and campfire colors, preserving their
  original light levels and lit/unlit behavior.
- Add source-color presets for Thermal Foundation, Thermal Expansion,
  BuildCraft, Railcraft, Forestry, BiblioCraft, OpenComputers and Galacticraft.
- Add a glowstone-colored preset for Extra Utilities 2's glowing glass variant.
  Other decorative glass variants retain their existing behavior.

### Changed

- Align vanilla and supported mod source hues with SuperNova, including
  glowstone, jack o'lanterns, portals, lanterns and Botania's blaze block.
  Preserve contextual brightness, mod-provided color APIs and user overrides.
- Match SuperNova's dim dye palette rounding for Botania buried petals and
  mushrooms without changing their contextual light levels.
- Soften dim RGB hues while retaining absorbed color channels at zero.
  Genuine skylight and other light sources can still mix with filtered light.

### Fixed

- Prevent Celeritas from borrowing sky or block light through closed stair and slab faces,
  fixing light leaks around carpets and flowers underneath them (#20).
- Prevent non-legacy RGB tinting from adding white components back to light
  filtered through colored glass. Apply the same correction to the generic
  shader lightmap bridge.
- Correct the OkLab forward transform to match its inverse, preventing hue
  shifts in isolated primary colors.

## [0.6.0] - 2026-10-30 - The Dawn of a World in Color

### Added

- Add optional RGB block and sky lighting for terrain, fluids, entities,
  particles, held items and tile entities in Vanilla/Forge and Celeritas.
- Add a one-time SCALAR/RGB selection screen with English and Japanese text.
  Save the choice per instance and request a restart when changing the active mode.
- Add RGB_MAX gameplay brightness and an independent VANILLA lighting policy.
  Compatible SCALAR clients can receive authoritative gameplay light from RGB servers.
- Add additive, squared-weight, linear-weight, OkLab, vivid and MAXIMUM RGB blends.
  MAXIMUM preserves neutral full daylight; LEGACY retains the earlier appearance.
- Add source-color presets for Botania, Twilight Forest, Thaumcraft 6,
  Tinkers' Construct, Biomes O' Plenty, Natura, Natura Legacy, Chisel,
  Applied Energistics 2 and Ars Magica 2: Rekindled.
- Add CBMultipart lighting integration and RGB support for ProjectRed lamps,
  fixtures, buttons and light microblocks, preserving brightness and power state.
- Add configurable source colors and per-channel filters in `pulsar-colors.cfg`
  and `pulsar-filters.cfg`. `/pulsar reload` validates changes, rolls back failures
  and relights loaded chunks automatically.
- Add optional RGB shader lighting, tested with Demonica and Complementary Reimagined.
- Add public static/positional lighting APIs, a Forge registration event,
  API/source artifacts and conversion helpers for SuperNova light values.
- Add opt-in lighting/render tracing and Celeritas rebuild diagnostics.

### Changed

- Default to SCALAR. RGB uses squared-weight blending and RGB_MAX gameplay light
  by default; existing explicit mode choices are preserved.
- Upgrade the config schema to version 3, preserving existing settings and filling
  missing options with current defaults.
- Reduce lighting memory use and allocation through shared immutable data,
  lazy buffers and worker reuse.
- Reduce redundant skylight work during chunk generation and updates.
- Batch contextual light notifications and avoid unnecessary polling of constant
  Multipart light sources.
- Align vanilla source hues and stained-glass/pane filtering with SuperNova's
  lighting palette while retaining contextual brightness and explicit overrides.
- Deprecate the legacy no-op light flush API and clarify lighting readiness queries.
- Require compatible Pulsar clients for RGB_MAX servers. SCALAR servers retain
  ordinary client compatibility.

### Fixed

- Save light-only changes on otherwise untouched chunks, including neighbouring chunks.
- Keep lighting usable when mod callbacks fail, retaining previous/static samples
  without blocking chunk visibility or saving degraded light as a valid cache.
- Prevent stale light caches and missed dynamic-source updates around palette reloads
  and cached chunk loading.
- Correct night-time sky attenuation, mixed-hue brightness and signed lightmap
  coordinate handling in RGB rendering.
- Center manual relights correctly at negative fractional coordinates.
- Avoid the OptiFine G5 startup crash (#26). Full OptiFine rendering/RGB compatibility
  remains unsupported.
- Prevent premature lighting-completion reports and missing chunk updates after
  large edits or during initial chunk loading.
- Fix intermittent login packet encoding errors and RGB disconnection handling.

## [0.5.3]

### Fixed

- Prevent skylight from brightening wall faces partly hidden by adjacent stairs
  or slabs (issue #20).
- Sample the exposed surfaces of slab and stair models, including inset treads
  and risers, in Vanilla, Forge and Celeritas lighting paths (issue #20).
- Exclude hidden edge and diagonal light from smooth-lighting corners, including
  slab halves and stair shapes, in Vanilla, Forge and Celeritas (MC-12558,
  issue #20).
- Prevent light leaks through carpets below stairs (issue #20).
- Fix the chunk-packet redirect conflict with SpongeForge's asynchronous
  lighting by preserving its captured section arrays (issue #24).

### Changed

- Reduce redundant TileEntity light sampling and spread background checks
  across ticks with configurable sample and time budgets. Explicit lighting
  update requests remain prioritized (issue #24).
- Improve parallel lighting concurrency by allowing read-only chunk halos
  to overlap while preserving exclusion around writes.

## [0.5.2]

### Fixed

- Prevent initial chunk packets from waiting indefinitely with Fluidlogged API.
  Skip vanilla's redundant random player lighting repair request, which otherwise
  creates new pending samples before every send attempt. Block/fluid updates and
  the contextual-light gate used by Thaumcraft crystals remain active.

## [0.5.1]

### Fixed

- Wait for pending contextual samples and nearby lighting before initial chunk
  transmission, including players joining an already-sent chunk. Preserve
  initial-packet, entity-tracking and Forge chunk-watch event ordering, and
  cancel deferred sends when players leave.
- Rebuild Pulsar lighting after Chocolate Quest Repoured bulk dungeon writes,
  including the affected neighboring chunks. Delay relight refresh packets
  until neighboring work has finished.
- Include requested absent sections in partial light refreshes even when their
  light is now default, so stale client light arrays are reset.
- Invalidate older lighting caches (version 13); previously saved incorrect CQR
  lighting is recalculated when its chunks next load.

### Changed

- Collect pending contextual light positions in primitive, atomically detached
  batches, avoiding boxed requests and per-tick set copying/removal. Iterate
  those batches without boxing and keep callbacks outside the producer monitor.

## [0.5.0]

### Changed

- Resolve sky source-face exclusions once per queue entry, retaining the encoded
  direction order and all sided/contextual/fluid behavior.
- Specialize block propagation through verified plain air, avoiding generic
  absorption, emission and sided-flag work after the existing level guards.
- Keep a just-active shared worker available for a bounded 5 microseconds for
  rapid follow-up work, without holding dispatcher or queue monitors.
- Claim paired same-chunk light work after the first lane finishes, so later
  notifications can join the queued partner batch while the existing 5x5
  reservation remains held.
- Introduce managed Pulsar Config Version 2. Missing or mismatched versions
  regenerate the whole config with current defaults before settings are loaded;
  matching versions retain custom settings.
- Default server lighting configs to automatic shared-pool sizing (-1),
  including migration from older configs, and document restart requirements.
- Expose dedicated-worker batch time, unload lighting wait time, idle engine
  cache size and statistics log interval with bounded values and config comments.

- Optimize light propagation, source scanning, skylight updates and chunk-map
  lookups to reduce allocation and redundant work.
- Track contextual TileEntity light changes each tick, keeping Mod callbacks on
  the world thread.
- Coalesce client render updates (`features.coalesceClientRenderUpdates`) and
  alternate sky/block tasks within a shared soft budget
  (`features.clientLightBudgetMs`, default 2 ms).
- Add a configurable shared server lighting pool
  (`features.experimentalServerLightThreads`, default `-1` selects
  CPU/3 workers), with nearby-task exclusion and paired sky/block scheduling.
- Add opt-in shared-pool range relighting (`experimentalRangeRelight`, default
  off), with world-wide job exclusion and generation-safe publication.
- Update lighting statistics once per world tick, with dimension IDs and more
  detailed task, client and contextual-sampling timings.
- Share a 10 ms lighting wait allowance across chunk unloads per world tick;
  unfinished lighting is invalidated for the next load.

### Fixed

- Fix stale or incorrect skylight after dense edits and changes to opaque or
  shaped blocks, including across chunk boundaries.
- Preserve block light in absent sections when sending full or partial chunks.
- Recheck light-relevant block changes and include the center chunk's Fluidlogged
  capability during initial lighting.
- Prevent light-array publication after chunk unload and exclude unfinished
  lighting from cache saves. Lighting cache version is now 12; older caches
  are relit when their chunks next load.

### Removed

- Remove the Pulsar Colored Lighting Addon backend API and integration hooks.
  Pulsar now uses its built-in scalar engines.

## [0.4.0]

### Fixed

- Fixed Nature's Compass teleport packets loading chunks on a network thread,
  causing a contextual-light sampling exception and disconnect. Its existing
  teleport handler now runs on the server world thread ([#17](https://github.com/Sumire-Labs/Pulsar/issues/17)).
- Applied server lighting and chunk-send hooks to integrated servers as well as
  dedicated servers.
- Deferred bulk section updates until queued lighting work completes, preventing
  stale scalar light from being sent to clients.
- Preserved existing client entities when refreshing chunks after relighting.

## [0.3.2]

### Fixed

- Prevented server lighting workers from invoking world-aware emission and
  opacity callbacks that can create or access TileEntities during multiblock
  construction. This addresses a suspected cause of Immersive Engineering
  multiblock duplication ([#14](https://github.com/Sumire-Labs/Pulsar/issues/14));
  confirmation in-game is still pending.
- Included pending contextual-light samples in light-save validity checks,
  preventing unfinished updates from being saved as a valid lighting cache.

### Changed

- Sample position-dependent block and Fluidlogged API fluid light values on
  the world thread and cache them per chunk. Refresh requests are coalesced
  at the end of the world tick, while ordinary blocks retain their existing
  state-only lighting path.
- Lighting workers use static values temporarily when a sample is unavailable
  and request a corrective update without waiting for the world thread.

### Notes

- Initial chunk loading and explicit relighting perform additional sampling
  work and require cache memory. Dynamic server light values may wait until
  the end of the tick before asynchronous propagation; gameplay performance
  impact has not yet been measured.

## [0.3.1]

### Changed

- Added Natural Lighting for Thaumcraft 6 Crystal

## [0.3.0]

### Changed

- Reduced unnecessary lighting work by queuing light checks only for the
  requested light type (sky light or block light).
- Kept batches of updates within a single vertical block column on the
  incremental skylight update path, avoiding unnecessary full skylight rebuilds.

### Fixed

- Fixed water and other liquids losing their configured light attenuation
  through automatic face-transparency handling. Water now uses its vanilla
  attenuation of 3 instead of 1.
- Fixed weakened skylight propagating downward without further attenuation,
  including through empty sections.
- Fixed swapped block-light and sky-light channels in smooth painting rendering,
  which could make paintings appear dark near torches at night. The correction
  applies to both vanilla paintings and JSON Paintings
  ([#12](https://github.com/Sumire-Labs/Pulsar/issues/12)).

## [0.2.9]

### Fixed

- [#11](https://github.com/Sumire-Labs/Pulsar/pull/11)

## [0.2.8]

### Fixed

- [#10](https://github.com/Sumire-Labs/Pulsar/issues/10)

## [0.2.7]

### Changed

- The minimum system requirements have been updated to CleanroomLoader 0.6.10 Alpha.
- Migrated from Mixinbooter to CleanMix (Mixinbooter 11.x).

## [0.2.6]

### Changed

- Update DevEnv.

### Fixed

- Fixed a crash with JSON Paintings 1.5.0 after its renderer method signature
  changed. Pulsar now targets both the legacy renderer and the 1.5.0 MCP/SRG
  variants while preserving smooth per-vertex painting lighting
  ([#9](https://github.com/Sumire-Labs/Pulsar/issues/9)).

## [0.2.5]

### Changed

- Reduced redundant lighting-worker wake-ups by signalling a worker only when
  its queue transitions from fully idle to active. Work added while that lane
  is already queued or in flight is drained without accumulating unnecessary
  semaphore permits.

## [0.2.4]

### Changed

- Reduced redundant chunk-border lighting work by batching edge checks from all
  queued vertical sections into a single propagation pass
  [#7](https://github.com/Sumire-Labs/Pulsar/pull/7).

## [0.2.3]

### Fixed

- Fixed Celeritas chunk meshes bypassing Pulsar's face-aware neighbouring
  brightness, which caused light to leak through stairs and slabs
  ([#6](https://github.com/Sumire-Labs/Pulsar/issues/6)).

## [0.2.2]

### Fixed

- Fixed large vanilla and JSON Paintings canvases rendering with abrupt,
  block-sized lighting bands. When smooth lighting is enabled, paintings now
  interpolate light across tile boundaries
  ([MC-1531](https://bugs.mojang.com/browse/MC-1531),
  [#5](https://github.com/Sumire-Labs/Pulsar/issues/5)).
- Fixed dense skylight edits, such as large roofs and leaf canopies, leaving
  stale light behind or reintroducing light across chunk borders
  ([MC-117067](https://bugs.mojang.com/browse/MC-117067),
  [MC-117094](https://bugs.mojang.com/browse/MC-117094)). Dense batches now
  rebuild only the skylight lane, preserving simultaneous block-light updates.
- Fixed block light failing to enter or clear from block-empty sections across
  chunk borders ([MC-116690](https://bugs.mojang.com/browse/MC-116690)).
- Fixed full chunk packets omitting block-empty sections that still contain
  non-default sky or block light
  ([MC-80966](https://bugs.mojang.com/browse/MC-80966)).
- Fixed vanilla and Forge liquids not using neighbouring brightness values
  ([MC-104532](https://bugs.mojang.com/browse/MC-104532)).
- Fixed the level-one emitter case of
  [MC-50734](https://bugs.mojang.com/browse/MC-50734), and fixed self-shadowing
  on stronger emitters
  ([MC-249343](https://bugs.mojang.com/browse/MC-249343)).

## [0.2.1]

No user-facing changes.

## [0.2.0]

### Changed

- Removed the optional Celeritas-specific directional mesh-light and
  clone-cache hooks.

### Fixed

- Fixed vanilla `Chunk#getLightFor` queries returning stale or zero light for
  empty chunk sections after Pulsar's light state became usable. Public sky- and
  block-light lookups now read Pulsar's visible SWMR data while preserving the
  vanilla path during initial-light bootstrap.
- Added compatibility with Depths Update's per-dimension height bounds and
  chunk-section layout, allowing block and sky light to propagate, sync, and
  persist below Y=0 and above Y=255 ([#4](https://github.com/Sumire-Labs/Pulsar/issues/4)).
  Existing Pulsar light caches are invalidated once so affected chunks relight
  across the corrected height range.
- Fixed the Depths Update a12 bridge falling back to vanilla height because the
  released jar exposes storage-index mapping on `HeightContext`, rather than
  the newer `HeightManager` forwarding method. Light caches written while the
  bridge was disabled are invalidated once so affected chunks relight.
- Fixed `/pulsar relight` resending only the vanilla sixteen chunk sections in
  Depths Update worlds, leaving corrected light below Y=0 or above Y=255
  invisible to connected players until the chunk was reloaded.
- Fixed chunks briefly appearing to have no pending light work after a worker
  started processing them, which could race chunk saves/unloads and preserve
  stale or partially updated lighting.
- Fixed the global pending-update status reporting idle while a worker was
  still processing a dequeued task, which could let diagnostics and completion
  waiters return before light propagation finished.
- Fixed overlapping relights and BFS-overflow retries marking chunks as lit
  from stale or duplicate worker completions. Relight generations are now
  isolated, and readiness waits for the final retry of every active light
  engine.
- Fixed newly lit chunks becoming ready before their deferred sky- and
  block-light border checks finished, which could send or save visible seams
  between neighbouring chunks. Border checks now finish for the same relight
  generation before the chunk is published as ready.
- Fixed Mod blocks with world- or position-dependent Forge light values being
  treated as if their opacity and emission were constant per block state.
  Ordinary blocks retain the cached fast path; only overriding block classes
  use context-aware lookups, with no per-lookup `BlockPos` allocation. Existing
  Pulsar light caches are invalidated once so affected chunks relight.

## [0.1.0]

### Changed

- Made Celeritas chunk mesh light lookups and clone section cache invalidation for MC-92 fixes optional (toggable), and temporarily disabled them by default due to performance degradation.

### Added

- Added compatibility with Fluidlogged API

## [0.1.0-dev.15]

### Fixed
- The icon is not displaying correctly because mcmod.info is being modified.

## [0.1.0-dev.14]

### Changed

- Sky-light block changes are processed as ONE batch per chunk (upstream
  Starlight's set-based `propagateBlockChanges`): caches prepared once, one
  skylight column walk per changed COLUMN (highest changed Y), every
  `checkBlock` seeded into the same queues and a single BFS drain at the
  end — instead of the full pipeline per position. Bulk edits converge
  dramatically faster (64×64 platform at y=254: light settle 1.64s → 0.07s;
  single-edit convergence p50 1.4ms → 0.14ms, p99 outliers gone), and
  worldgen light CPU drops ~13%

### Known issues

- Sections created above the previous highest non-empty section (skybase
  platforms in open air) can keep their moment-of-creation vanilla light —
  the area under such a platform may render fully bright. Pre-existing
  (not from the batching change); the engine-side sky nibble for that
  section stays NULL instead of being initialised and re-darkened

### Added

- `/pulsarc` client-side diagnosis command: prints client vanilla, client
  engine (SWMR + state) and integrated-server light values side by side for
  the player's surroundings — one glance shows which layer diverges
- Facing-aware neighbour brightness for slabs and stairs (MC-92 family),
  ported from Alfheim (MIT, Red Studio): the render-side lookups in
  `World`/`ChunkCache`/Celeritas's `WorldSlice` now take light only through
  the faces a block declares open instead of vanilla's max over all five
  neighbours, and light-emitting blocks are no longer darkened by ambient
  occlusion (MC-50734, MC-249343)

### Fixed

- Lighting inside tight enclosures going stale — bright floors in sealed
  boxes, rooms staying dark after breaking open a window (even through
  F3+A): Celeritas meshes chunks from cached section clones and its rebuild
  path never invalidates them, so whether a rebuild saw fresh light was a
  race against the end-of-tick BFS. Pulsar now invalidates the affected
  cloned sections (reflection bridge, soft dependency) whenever the client
  engine publishes light changes

## [0.1.0-dev.12] - 2026-07-26

### Fixed

- Phantom light sources on the ocean floor (and anywhere water converts lava
  to stone): when a chunk unloaded with light updates still queued, the
  pending removal was dropped and the stale "light of the removed source" was
  persisted as valid — fossilising glowing patches into the save. Chunks are
  no longer persisted as lit while value-changing light work is pending; they
  relight on next load instead. Existing fossils can be cleaned with
  `/pulsar relight <radius>`

## [0.1.0-dev.11] - 2026-07-26

### Added

- Light data is now cached in chunk NBT and restored on load (no more relight
  on every load; existing worlds relight once)
- Per-block-state light cache (faster light propagation)

### Changed

- The client no longer relights received chunks; it uses the server's results
  directly
- Slimmed down the client light pipeline (no worker threads, no duplicate
  light storage — everything runs on the main thread)
- Chunks are sent only after their own and their 4 neighbours' initial light
  is done
- `sendChunksWithoutLight` now defaults to `false`
- Light queue priority lookups are now O(1)

### Fixed

- Whole chunks (surface included) rendering pitch black around where the
  player stops during fast worldgen: sections created by decoration AFTER a
  chunk's initial light completed were sent to clients with all-zero light.
  New sections are now filled from the engine's data the moment they are
  created (server and client)
- `/pulsar relight` now resends the relit chunks to watching clients (1.12.2
  has no light packet, so relights were invisible without a rejoin)
- Deferred edge checks could be silently dropped when one engine finished a
  chunk before the other; they are now queued only once both engines are done
- Caves, mineshafts and ocean/lake floors rendering fully bright
- Opening an enclosed space leaving it pitch black
- Stale brightness lingering under newly placed blocks or water
- Black holes and dark bands at chunk borders
- Ghost light remaining behind a dimmer light source after breaking a
  brighter one
- Light not updating correctly when placing or breaking slabs and stairs
- Sky light of a whole chunk breaking when a block is placed in empty air
- Heightmap being computed one block too low (top blocks were ignored)
- Chunks being sent before decoration (trees/ores), flooding clients with
  block-update packets
- Block updates not being delivered for chunks still waiting on light
- A race between chunk saving and in-flight light work
- `debug.enableDebugStats` writing a log file even when disabled
- Removed wasteful recomputation and writes in the BFS (restored upstream
  Starlight optimizations)
- Light data from older builds is now relit automatically on load

### Removed

- The non-functional `performance` config category
- The `trackPlayerAction` config and the synchronous light path (no longer
  needed)

## [0.1.0-dev.10]

### Changed

- Update DevEnv.

### Removed

- The Alfheim-style BFS queue deduplication layer

## [0.1.0-dev.9] - 2026-04-27

### Fixed

- Underwater sky light not rendering correctly

## [0.1.0-dev.8] - 2026-04-27

### Fixed

- `OutOfMemoryError` during JEI plugin registration

### Changed

- Initial BFS queue size lowered from 32768 to 4096 (less memory)
- Engine pool is no longer pre-allocated at world creation
- BFS dedup sets are only allocated when `enableBfsDedup` is on

## [0.1.0-dev.7] - 2026-04-14

### Changed

- `enableBfsDedup` now defaults to `false` (saves ~1.5 MB per engine)

- Reduce memory use by 8 bytes per light array.

## [0.1.0-dev.5] - 2026-04-10

### Changed

- Config migrated to Forge's `@Config` system (editable in-game via Mod
  Options)

## [0.1.0-dev.4] - 2026-04-10

### Fixed

- Crash (`ArrayIndexOutOfBoundsException`) during chunk generation bursts
- Dark spots lingering near unloaded chunk borders

## [0.1.0-dev.3] - 2026-04-10

### Added

- Right-click placement (torches etc.) now also gets instant light updates

## [0.1.0-dev.2] - 2026-04-10

### Added

- Alfheim-style BFS queue deduplication (`enableBfsDedup`)

## [0.1.0-dev.1] - 2026-04-10

First working build

[Unreleased]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.7-beta...HEAD
[0.7.7-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.6-beta...0.7.7-beta
[0.7.6-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.5-beta...0.7.6-beta
[0.7.5-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.4-beta...0.7.5-beta
[0.7.4-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.3-beta...0.7.4-beta
[0.7.3-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.2...0.7.3-beta
[0.7.2]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.1-beta...0.7.2
[0.7.1-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.7.0-beta...0.7.1-beta
[0.7.0-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.6.7-beta...0.7.0-beta
[0.6.7-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.6.6-beta...0.6.7-beta
[0.6.6-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.6.5-beta...0.6.6-beta
[0.6.5-beta]: https://github.com/Sumire-Labs/Pulsar/compare/0.6.4-beta...0.6.5-beta
