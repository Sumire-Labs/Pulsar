# Dedicated-server lighting play test

Build the distributable and the optional Forge client observer with
`./gradlew -PpulsarPlayTest=true reobfPlayTestJar`. The observer is written to
`build/playtest/pulsar-play-test.jar`. The regular Pulsar JAR is in
`build/libs`.

1. Install both JARs in a Forge or Cleanroom 1.12.2 dedicated server with a **disposable
   flat world**. Set Pulsar to `RGB`, gameplay light to `RGB_MAX`, and add
   `-Dpulsar.preparePlayTestRoom=true` to the server JVM. On startup the fixture
   sets the spawn and builds a closed stone room with a glowstone lamp at
   (6, 102, 11), ready for the initial chunk send.
2. Install the matching Pulsar JAR and the observer in a separate test client.
   Select `SCALAR` in the client configuration and set the client JVM argument
   `-Dpulsar.playTest=SCALAR`. Use the default textures and renderer, first
   person, normal gamma, and no shader pack or dynamic lights.
3. Join over TCP. In the server console, run `gamemode spectator PLAYER` and
   `tp PLAYER 8.5 101 8.5 0 0`, substituting the test player's name. Keep the
   view still and the game menu closed.
4. Wait for `PULSAR_PLAYTEST_LIT` in the client log. Run
   `setblock 6 102 11 minecraft:air` on the server. A passing client prints
   `PULSAR_PLAYTEST_PASS` and exits. Each measurement uses the rendered stone
   wall and the light at the adjacent air block. The log includes both light
   levels, the measured wall luminance and its mean red, green and blue channels.
5. Restart the test server to restore the room and repeat with a fresh `RGB`
   client and `-Dpulsar.playTest=RGB`. After `PULSAR_PLAYTEST_LIT`, replace the
   glowstone using `setblock 6 102 11 minecraft:sea_lantern`. Both sources emit
   light level 15 and the air beside the wall must stay at level 12. Wait for
   `PULSAR_PLAYTEST_COOL`: the server's RGB light at the air block must change
   from `CA0` to `7CC`, and the blue/red ratio of the same wall pixels must rise
   by at least 0.10 and 15% for six stable ticks. Then replace the sea lantern
   with air and wait for `PULSAR_PLAYTEST_PASS`. With GregTech CEu 2.8.10-beta installed on both ends,
   `-Dpulsar.playTestGregTech=true` adds a check of the registered red and
   blue lamps and their lit/unlit states.

This checks one fixed view after the image settles. The headless packet tests,
GPU shader tests, and this play test exercise different parts of the lighting
path. The play test does not measure frame rate or the number of intermediate
frames before a mesh update.

## GregTech / CodeChickenLib tint check (single player)

Install the Pulsar JAR and `pulsar-play-test.jar` in a Cleanroom client with
GregTech CEu (any pack, e.g. Supersymmetry), set Pulsar to `RGB`, and add
`-Dpulsar.playTestCcl=true` to the client JVM. At the title screen the observer
creates the save `pulsar-ccl-tint` (replacing it), builds a closed room where
the player settles, and sets a row of GregTech blocks into the stone wall:
single machines, multiblock controllers and casings, a fluid pipe and a cable.
Each is measured against the stone directly above it under glowstone, then
under a sea lantern. Because a pixel is texture times light, the observer
compares how far each channel moves between the two lights rather than the
colors themselves, so orange bronze textures are judged fairly. It prints one
`PULSAR_CCL_RESULT` line per block and `PULSAR_CCL_PASS` when every block
follows the stone. Screenshots `pulsar-ccl-warm.png` and `pulsar-ccl-cool.png`
are saved.

Adding `-Dpulsar.playTestCclScene=true` instead builds a torch-lit sandstone
cellar of GregTech machines, two multiblocks, pipes and cables, and saves one
screenshot, `pulsar-ccl-scene.png`, for comparing builds by eye.
