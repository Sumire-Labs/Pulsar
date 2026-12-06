/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sumirelabs.pulsar.light.*;
import com.sumirelabs.pulsar.util.WorldHeightContext;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.event.world.ChunkDataEvent;

/** Deliberate epoch changes at serialization boundaries, using the real transformed Chunk. */
public final class RgbPalettePersistenceProbe {

    private static final class ProbeWorld extends WorldServer implements PulsarWorld {

        ProbeWorld() {
            super(null, null, null, 0, null);
        }
        public WorldLightManager pulsar$getLightManager() {
            return null;
        }
        public void pulsar$shutdown() {}
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return null;
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return false;
        }
        public void pulsar$flushLightUpdates() {}

    }
    private static final class ProbeChunk extends Chunk {

        boolean changeOnSave;
        ProbeChunk(World world) {
            super(world, 0, 0);
        }
        public SWMRNibbleArray[] pulsar$getBlockNibbles() {
            if (changeOnSave) {
                changeOnSave = false;
                advance();
            }
            try {
                var field = Chunk.class.getDeclaredField("pulsar$blockNibbles");
                field.setAccessible(true);
                return (SWMRNibbleArray[]) field.get(this);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

    }
    private static final class ChangingRoot extends NBTTagCompound {

        boolean armed;
        @Override
        public int getInteger(String name) {
            if (armed && name.equals("version")) {
                armed = false;
                advance();
            }
            return super.getInteger(name);
        }

    }
    static void verify() throws Exception {
        new com.sumirelabs.pulsar.core.RgbMixinSelection().onLoad("com.sumirelabs.pulsar.mixin");
        var mods = net.minecraftforge.fml.common.Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        if (mods.get(net.minecraftforge.fml.common.Loader.instance()) == null)
            mods.set(net.minecraftforge.fml.common.Loader.instance(), new java.util.HashMap<>());
        var unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        World world = (World) unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null),
            ProbeWorld.class);
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProvider() {

            public DimensionType getDimensionType() {
                return DimensionType.OVERWORLD;
            }
            public boolean hasSkyLight() {
                return false;
            }

        });
        var info = World.class.getDeclaredField("worldInfo");
        info.setAccessible(true);
        info.set(world,
            new WorldInfo(new WorldSettings(1, GameType.CREATIVE, false, false, WorldType.FLAT), "palette-probe"));
        verifyLoadedPlanes();
        ProbeChunk source = new ProbeChunk(world);
        PulsarChunk light = (PulsarChunk) (Object) source;
        int count = WorldHeightContext.VANILLA.getTotalLightSections();
        ((RgbChunk) (Object) source).pulsar$setRgbSnapshot(new RgbSnapshot(
            WorldHeightContext.VANILLA.getMinLightSection(), 1, new byte[3][count][], new byte[count][]));
        light.pulsar$setLightReady(true);
        var serializer = new LightDataSerializer();
        var racedSave = new NBTTagCompound();
        source.changeOnSave = true;
        serializer.onChunkSave(new ChunkDataEvent.Save(source, racedSave));
        require(!source.changeOnSave, "Save race hook was not exercised");
        require(!racedSave.hasKey("PulsarLight"), "A save crossing palette epochs must not persist a valid light tag");
        var saved = new NBTTagCompound();
        serializer.onChunkSave(new ChunkDataEvent.Save(source, saved));
        require(saved.hasKey("PulsarLight"), "Stable save must retain its cache");
        ProbeChunk loaded = new ProbeChunk(world);
        serializer.onChunkLoad(new ChunkDataEvent.Load(loaded, saved));
        require(((PulsarChunk) (Object) loaded).pulsar$hasSavedLightValid(), "Stable cache load failed");
        advance();
        for (var method : Chunk.class.getDeclaredMethods())
            if (method.getName().contains("pulsar$onLoad") && !method.getName().startsWith("lambda$")
                && method.getParameterCount() == 1) {
                method.setAccessible(true);
                method.invoke(loaded, new CallbackInfo("onLoad", false));
            }
        require(!((PulsarChunk) (Object) loaded).pulsar$hasSavedLightValid(),
            "Delayed registration kept a stale saved-light epoch");
        var changing = new ChangingRoot();
        changing.merge(saved.getCompoundTag("PulsarLight"));
        changing.armed = true;
        var racedData = new NBTTagCompound();
        racedData.setTag("PulsarLight", changing);
        ProbeChunk racedLoad = new ProbeChunk(world);
        serializer.onChunkLoad(new ChunkDataEvent.Load(racedLoad, racedData));
        require(!changing.armed, "Load race hook was not exercised");
        require(!((PulsarChunk) (Object) racedLoad).pulsar$hasSavedLightValid(),
            "A load crossing palette epochs must be relit");
        System.out.println("RGB_PALETTE_PERSISTENCE_PASS");
    }
    private static void advance() {
        RgbPaletteOverrides.install(RgbPaletteOverrides.current().values);
    }
    private static void require(boolean value, String message) {
        if (!value)
            throw new AssertionError(message);
    }

    private static void verifyLoadedPlanes() {
        var height = WorldHeightContext.VANILLA;
        byte[][][] planes = new byte[3][height.getTotalLightSections()][];
        for (int c = 0; c < 3; c++) {
            planes[c][1] = new byte[2048];
            planes[c][1][0] = 0x34;
        }
        planes[0][2] = new byte[2048];
        java.util.Arrays.fill(planes[0][2], (byte) 0xFF);
        planes[2][2] = new byte[2048];
        java.util.Arrays.fill(planes[2][2], (byte) 0x55);
        var root = new NBTTagCompound();
        RgbPersistence.save(root, new RgbSnapshot(height.getMinLightSection(), 1, planes));
        var tags = root.getCompoundTag("rgb");
        require(tags.getByte("1:1") == -1 && tags.getByte("2:1") == -1, "Repeated planes were not elided");
        require(tags.getByte("0:2") == 15 && tags.getByte("2:2") == 5, "Uniform planes were not compacted");
        var loaded = RgbPersistence.load(root, height);
        var red = loaded.channels[0][1];
        var green = loaded.channels[1][1];
        require(loaded.channels[0][2].getVisible(4095) == 15 && loaded.channels[2][2].getVisible(4095) == 5,
            "Compact levels did not round-trip");
        require(loaded.channels[1][2].isNullNibbleVisible(), "Absent block RGB plane was materialized");
        if (red.getVisibleData() != green.getVisibleData())
            throw new AssertionError("Identical saved RGB channels were not shared");
        root.getCompoundTag("rgb").getByteArray("0:1")[0] = 7;
        if (red.getUpdating(0) != 4)
            throw new AssertionError("Modifying NBT changed restored light");
        red.set(0, 9);
        red.updateVisible();
        if (green.getUpdating(0) != 4 || green.getVisibleData()[0] != 0x34)
            throw new AssertionError("Changing red modified the shared green channel");

        root.setInteger("rgbVersion", 2);
        var legacy = new NBTTagCompound();
        for (int c = 0; c < 3; ++c)
            legacy.setByteArray(c + ":1", planes[c][1].clone());
        root.setTag("rgb", legacy);
        var previous = RgbPersistence.load(root, height);
        require(previous.channels[1][1].getVisible(0) == 4, "Legacy RGB arrays did not restore");
        root.setInteger("rgbVersion", 3);
        legacy.setByte("0:1", (byte) -1);
        try {
            RgbPersistence.load(root, height);
            throw new AssertionError("A forward plane reference passed validation");
        } catch (IllegalArgumentException expected) {
        }
    }

}
