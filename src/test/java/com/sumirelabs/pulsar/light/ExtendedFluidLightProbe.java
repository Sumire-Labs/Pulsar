/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.Map;

import com.sumirelabs.pulsar.api.BlockLightColors;
import com.sumirelabs.pulsar.api.ExtendedWorld;
import com.sumirelabs.pulsar.api.PositionalColoredLightSource;
import com.sumirelabs.pulsar.compat.FluidLightBridge;
import com.sumirelabs.pulsar.light.engine.LightInfo;
import com.sumirelabs.pulsar.light.engine.RgbBlockEngine;
import com.sumirelabs.pulsar.rgb.RgbChunk;
import com.sumirelabs.pulsar.rgb.RgbContextualLightManager;
import com.sumirelabs.pulsar.util.CoordinateUtils;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModMetadata;

import git.jbredwards.fluidlogged_api.api.capability.IFluidStateCapability;
import git.jbredwards.fluidlogged_api.api.util.FluidState;
import git.jbredwards.fluidlogged_api.mod.asm.iface.IHardcodedCapability;
import git.jbredwards.fluidlogged_api.mod.common.capability.FluidStateCapabilityVanilla;
import roidrole.expandedheight.fluidlogged.HeightOffsetFluidStateContainer;

/** Production Mixins, engines and sample managers on a chunk of sections -4..19 that holds stored fluids. */
public final class ExtendedFluidLightProbe {

    private static final WorldHeightContext HEIGHT = WorldHeightContext.contiguous(-4, 19);
    private static final int CHUNK_X = -2, CHUNK_Z = 3;

    private static final class ProbeWorld extends WorldServer implements ExtendedWorld {

        Chunk chunk;
        ProbeWorld() {
            super(null, null, null, 0, null);
        }
        public Chunk pulsar$getAnyChunkImmediately(int x, int z) {
            return x == CHUNK_X && z == CHUNK_Z ? chunk : null;
        }
        public boolean pulsar$hasChunkPendingLight(int x, int z) {
            return false;
        }
        public void pulsar$flushLightUpdates() {}

    }

    /** Strength and color depend on the position, as a block and as a stored fluid. */
    private static final class Lamp extends Block implements PositionalColoredLightSource {

        int calls;
        Lamp() {
            super(Material.ROCK);
        }
        @Override
        public int getLightValue(IBlockState state, IBlockAccess world, BlockPos pos) {
            calls++;
            return 1 + (pos.getY() & 7);
        }
        @Override
        public int getColoredLightEmission(IBlockAccess world, BlockPos pos, IBlockState state) {
            calls++;
            return 1 + (pos.getY() & 7);
        }

    }

    private static final class StoredFluid extends FluidState {

        StoredFluid(IBlockState state) {
            super(null, state);
        }

    }

    private static final class FluidChunk extends Chunk implements IHardcodedCapability {

        final ExtendedBlockStorage[] sections = new ExtendedBlockStorage[HEIGHT.getTotalSections()];
        final IFluidStateCapability fluids;
        int lookups;
        FluidChunk(boolean stacked) {
            super(null, CHUNK_X, CHUNK_Z);
            fluids = stacked
                ? HeightOffsetFluidStateContainer.stack(CHUNK_X, CHUNK_Z, -256, 3)
                : new FluidStateCapabilityVanilla(CHUNK_X, CHUNK_Z);
        }
        @Override
        public ExtendedBlockStorage[] getBlockStorageArray() {
            return sections;
        }
        @Override
        public IBlockState getBlockState(int x, int y, int z) {
            lookups++;
            return block(x, y, z);
        }
        IBlockState block(int x, int y, int z) {
            var section = sections[HEIGHT.getStorageIndex(y >> 4)];
            return section == null ? Blocks.AIR.getDefaultState() : section.get(x, y & 15, z);
        }
        FluidState fluid(int x, int y, int z) {
            return fluids.getContainer(y).getFluidState((CHUNK_X << 4) + x, y, (CHUNK_Z << 4) + z, FluidState.EMPTY);
        }
        void store(int x, int y, int z, IBlockState fluid) {
            fluids.getContainer(y).setFluidState((CHUNK_X << 4) + x, y, (CHUNK_Z << 4) + z, new StoredFluid(fluid));
        }
        /** The lowest {@code cells} of the section become stone. */
        ExtendedBlockStorage stone(int sectionY, int cells) {
            var section = sections[HEIGHT.getStorageIndex(sectionY)] = new ExtendedBlockStorage(sectionY << 4, true);
            for (int i = 0; i < cells; i++)
                section.set(i & 15, i >> 8, i >> 4 & 15, Blocks.STONE.getDefaultState());
            return section;
        }
        @Override
        public IFluidStateCapability getFluidStateCapability() {
            return fluids;
        }
        @Override
        public void setFluidStateCapability(IFluidStateCapability capability) {
            throw new UnsupportedOperationException();
        }

    }

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        var metadata = new ModMetadata();
        metadata.modId = "fluidlogged_api";
        metadata.version = "3.3.3";
        set("namedMods", Map.of(metadata.modId, new DummyModContainer(metadata)));
        set("modController", new LoadController(Loader.instance()));
        check(FluidLightBridge.LOADED, "Fluidlogged API is not present");
        BlockLightColors.defaults();
        BlockLightColors.freeze();
        for (boolean stacked : new boolean[]{false, true}) {
            enginesFindStoredFluids(stacked);
            loadsSampleOnlyPositionalCells(stacked);
        }
        System.out.println("EXTENDED_FLUID_PASS");
    }

    /** Every palette is dark, so an engine searches a section only because it may hold a stored fluid. */
    private static void enginesFindStoredFluids(boolean stacked) throws Exception {
        var chunk = new FluidChunk(stacked);
        for (int sectionY = HEIGHT.getMinSection(); sectionY <= HEIGHT.getMaxSection(); sectionY++)
            chunk.stone(sectionY, 4096);
        var state = Blocks.GLOWSTONE.getDefaultState();
        for (int y : new int[]{-60, -1, 40, 270})
            chunk.store(y & 15, y, 5, state);
        int sections = FluidLightBridge.sourceScanSections(chunk.fluids, HEIGHT.getMinSection(),
            HEIGHT.getMaxSection());
        check(sections == (1 << 12 | 1 << 15 | 1 << 2 | 1), "Section hint: " + Integer.toHexString(sections));

        var world = inert(ProbeWorld.class);
        world.chunk = chunk;
        Map<Long, Chunk> chunks = Map.of(CoordinateUtils.getChunkKey(CHUNK_X, CHUNK_Z), chunk);
        var engine = new RgbBlockEngine(world, HEIGHT);
        engine.relightChunks(chunks, chunks, key -> true);
        var scalar = ((PulsarChunk) world.chunk).pulsar$getBlockNibbles();
        checkLight("Scalar", chunk, 15, (x, y, z) -> ChunkLightHelper.getBlockLight(HEIGHT, scalar, x, y, z));
        engine.relightColors(chunks, chunks, key -> true);
        var colors = ((RgbChunk) world.chunk).pulsar$getRgbStorage().maximumSnapshot(1, false, null);
        checkLight("RGB", chunk, BlockLightColors.emission(state, 15), colors::get);
    }

    private static void checkLight(String name, FluidChunk chunk, int level, Sample light) {
        int sources = 0;
        for (int y = HEIGHT.getMinBlockY(); y <= HEIGHT.getMaxBlockY(); y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    boolean source = !chunk.fluid(x, y, z).isEmpty();
                    sources += source ? 1 : 0;
                    int actual = light.read(x, y, z);
                    check(actual == (source ? level : 0), name + " light " + actual + " at " + x + "," + y + "," + z);
                }
        check(sources >= 4, "Fixture lost its sources");
    }

    private static void loadsSampleOnlyPositionalCells(boolean stacked) throws Exception {
        var lamp = new Lamp();
        var state = lamp.getDefaultState();
        Block.BLOCK_STATE_IDS.put(state, 100000);
        var chunk = new FluidChunk(stacked);
        for (int sectionY : new int[]{-4, 4, 19}) {
            var section = chunk.stone(sectionY, 2048);
            section.set(3, 5, 4, state);
            section.set(9, 12, 1, state);
        }
        chunk.store(3, 69, 4, state); // inside a positional block
        chunk.store(7, 66, 8, state); // inside a static one, in a scanned section
        for (int y : new int[]{-50, 100, 300})
            chunk.store(11, y, y & 15, state); // in sections without blocks
        chunk.store(13, 20, 14, Blocks.WATER.getDefaultState());

        int info = LightInfo.of(state);
        var scalar = new ContextualLightManager(null, HEIGHT);
        verify("scalar", lamp, chunk, () -> scalar.load(chunk),
            (x, y, z) -> LightInfo.emission(scalar.read(info, state, (CHUNK_X << 4) + x, y, (CHUNK_Z << 4) + z)));
        check(!scalar.hasPending(CHUNK_X, CHUNK_Z), "Scalar load missed a positional cell");
        var rgb = new RgbContextualLightManager(null, HEIGHT);
        var queue = inert(WorldLightManager.class);
        verify("rgb", lamp, chunk, () -> rgb.load(chunk, queue),
            (x, y, z) -> rgb.read(state, (CHUNK_X << 4) + x, y, (CHUNK_Z << 4) + z, 0xF00) & 0xFFF);
        check(!rgb.hasPending(CHUNK_X, CHUNK_Z), "RGB load missed a positional cell");
    }

    private interface Sample {

        int read(int x, int y, int z);

    }

    private static void verify(String name, Lamp lamp, FluidChunk chunk, Runnable load, Sample sample) {
        lamp.calls = chunk.lookups = 0;
        load.run();
        int calls = lamp.calls, lookups = chunk.lookups, sources = 0, cells = 0;
        for (int y = HEIGHT.getMinBlockY(); y <= HEIGHT.getMaxBlockY(); y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    var fluid = chunk.fluid(x, y, z);
                    boolean block = chunk.block(x, y, z).getBlock() == lamp;
                    boolean stored = !fluid.isEmpty() && fluid.getState().getBlock() == lamp;
                    sources += (block ? 1 : 0) + (stored ? 1 : 0);
                    if (block || !fluid.isEmpty())
                        cells++;
                    if (block || stored)
                        check(sample.read(x, y, z) == 1 + (y & 7), name + " sample at " + x + "," + y + "," + z);
                }
        check(sources > 10, "Fixture lost its sources");
        check(calls == sources, name + " load sampled " + calls + " sources instead of " + sources);
        check(lookups == cells, name + " load visited " + lookups + " cells instead of " + cells);
    }

    private static void set(String field, Object value) throws ReflectiveOperationException {
        var target = Loader.class.getDeclaredField(field);
        target.setAccessible(true);
        target.set(Loader.instance(), value);
    }
    private static <T> T inert(Class<T> type) throws ReflectiveOperationException {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        var singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }
    private static void check(boolean ok, String message) {
        if (!ok)
            throw new AssertionError(message);
    }

}
