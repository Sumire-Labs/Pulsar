/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import com.sumirelabs.pulsar.api.FaceLightOcclusion;
import com.sumirelabs.pulsar.light.LightCachedState;
import com.sumirelabs.pulsar.light.WorldLightManager;
import com.sumirelabs.pulsar.world.PulsarWorld;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

/**
 * Packed per-{@link IBlockState} light attributes, memoised on the state
 * object via {@link LightCachedState}. Everything the BFS hot loops need per
 * neighbour visit collapses to one {@code int}:
 *
 * <pre>
 *   bits  0..3  : opacity, clamped to [0, 15] (light levels cap at 15, so
 *                 clamping vanilla's 0-255 range preserves all light math)
 *   bits  4..7  : emission (getLightValue() &amp; 0xF, as the engines always did)
 *   bit   8     : REGISTRY — block is in FaceOcclusion's sided-transparency set
 *   bit   9     : DYNAMIC — block implements {@link FaceLightOcclusion}
 *   bit  10     : SIDED — explicit directional API or automatic faces with opacity &gt; 1
 *   bit  11     : CONTEXT_OPACITY — the block overrides Forge's
 *                 world/position-aware opacity method
 *   bit  12     : CONTEXT_EMISSION — the block overrides Forge's
 *                 world/position-aware emission method
 *   bits 16..21 : fully closed outgoing faces by AxisDirection ordinal
 *   bits 22..23 : directional top/bottom faces which attenuate direct sky
 *   bit  30     : COMPUTED — sentinel so 0 means "not yet computed"
 * </pre>
 *
 * <p>The scalar values remain cached for blocks that inherit Forge's default
 * context methods. If a block class overrides either context method, the
 * corresponding flag keeps only that value out of the cache; the engines
 * resolve it against the current world position. Server workers read values
 * sampled on the world thread; client/main-thread callers use a reusable
 * mutable {@link BlockPos} for direct callbacks.
 */
public final class LightInfo {

    public static final int OPACITY_MASK = 0xF;
    public static final int EMISSION_SHIFT = 4;
    public static final int REGISTRY = 1 << 8;
    public static final int DYNAMIC = 1 << 9;
    public static final int SIDED = 1 << 10;
    public static final int CONTEXT_OPACITY = 1 << 11;
    public static final int CONTEXT_EMISSION = 1 << 12;
    public static final int CONTEXT_MASK = CONTEXT_OPACITY | CONTEXT_EMISSION;
    public static final int FACE_SHIFT = 16;
    public static final int FACE_MASK = 0x3F;
    private static final int SKY_TOP_ATTENUATES = 1 << 22;
    private static final int SKY_BOTTOM_ATTENUATES = 1 << 23;
    public static final int COMPUTED = 1 << 30;
    private static final int LIGHT_CHANGE_MASK = OPACITY_MASK | (OPACITY_MASK << EMISSION_SHIFT)
        | REGISTRY | DYNAMIC | SIDED | CONTEXT_MASK | (FACE_MASK << FACE_SHIFT);

    /**
     * Method classification runs once per concrete block class, never per state lookup.
     * Forge-added method names are stable in both MCP and Searge jars. A
     * failed probe takes the conservative compatibility path for both values.
     */
    private static final ClassValue<Integer> CONTEXT_FLAGS = new ClassValue<Integer>() {

        @Override
        protected Integer computeValue(final Class<?> blockClass) {
            return ContextMethodOverrides.detect(
                blockClass, Block.class,
                "getLightOpacity", CONTEXT_OPACITY,
                "getLightValue", CONTEXT_EMISSION,
                IBlockState.class, IBlockAccess.class, BlockPos.class);
        }

    };

    private LightInfo() {}

    /**
     * Look up (or lazily compute) the packed info for a state.
     */
    public static int of(final IBlockState state) {
        if (state instanceof LightCachedState) {
            return ((LightCachedState) state).pulsar$lightInfo();
        }
        // Exotic IBlockState implementation that is not a
        // BlockStateContainer$StateImplementation subclass: compute uncached.
        return compute(state);
    }

    @SuppressWarnings("deprecation")
    public static int compute(final IBlockState state) {
        final Block block = state.getBlock();
        final int opacity = Math.min(15, Math.max(0, state.getLightOpacity()));
        final int emission = state.getLightValue() & 0xF;
        int info = COMPUTED | contextFlags(block) | opacity | (emission << EMISSION_SHIFT);

        if (block instanceof FaceLightOcclusion directional) {
            info |= DYNAMIC | REGISTRY | SIDED;
            for (final PulsarEngine.AxisDirection direction : PulsarEngine.AXIS_DIRECTIONS) {
                final int face = direction.ordinal();
                final int loss = FaceOcclusion.directionalOpacity(directional, state, face);
                if (loss >= 15)
                    info |= 1 << (FACE_SHIFT + face);
                if (loss > 0 && direction == PulsarEngine.AxisDirection.POSITIVE_Y)
                    info |= SKY_TOP_ATTENUATES;
                if (loss > 0 && direction == PulsarEngine.AxisDirection.NEGATIVE_Y)
                    info |= SKY_BOTTOM_ATTENUATES;
            }
            return info;
        }
        if (FaceOcclusion.hasSidedTransparency(block) && FaceOcclusion.usesAutomaticFaces(state)) {
            info |= REGISTRY;
            if (opacity > 1) {
                info |= SIDED;
            }
            final int meta = block.getMetaFromState(state);
            int faceBits = 0;
            for (int dir = 0; dir < 6; ++dir) {
                if (FaceOcclusion.isFaceSolid(block, meta, dir))
                    faceBits |= 1 << dir;
            }
            info |= faceBits << FACE_SHIFT;
        }
        return info;
    }

    static int contextFlags(final Block block) {
        return CONTEXT_FLAGS.get(block.getClass());
    }

    public static boolean hasContextualValues(final int info) {
        return (info & CONTEXT_MASK) != 0;
    }

    /**
     * Whether replacing a state can change any light-engine input. Dynamic or
     * contextual implementations may depend on the new state even when their
     * packed static values compare equal.
     */
    public static boolean requiresBlockChange(final IBlockState previous, final IBlockState next) {
        if (previous == next)
            return false;
        final int previousInfo = of(previous);
        final int nextInfo = of(next);
        if (((previousInfo | nextInfo) & (DYNAMIC | CONTEXT_MASK)) != 0)
            return true;
        return ((previousInfo ^ nextInfo) & LIGHT_CHANGE_MASK) != 0;
    }

    /**
     * Replace only the position-dependent scalar values in a packed entry.
     * The mutable position is reset before each callback, so a misbehaving
     * implementation cannot corrupt the coordinates seen by the next one.
     */
    public static int resolveContextual(final int info, final IBlockState state,
        final IBlockAccess access, final BlockPos.MutableBlockPos pos,
        final int x, final int y, final int z) {
        final int flags = info & CONTEXT_MASK;
        if (flags == 0) {
            return info;
        }

        // Forge callbacks may create a TileEntity through World.getTileEntity.
        // Never invoke them from a lighting worker (including fluid callbacks).
        if (access instanceof World && !((World) access).isRemote && access instanceof PulsarWorld) {
            final WorldLightManager manager = ((PulsarWorld) access).pulsar$getLightManager();
            if (manager != null && !manager.contextualLight().isOwnerThread()) {
                return manager.contextualLight().read(info, state, x, y, z);
            }
        }

        try {
            return sampleContextual(info, state, access, pos, x, y, z);
        } catch (RuntimeException | LinkageError failure) {
            com.sumirelabs.pulsar.light.LightCallbackFailures.report(state.getBlock(), failure);
            return info;
        }
    }

    /** Owner-thread capture uses the throwing form so it can retain its previous
     * snapshot and retry; direct client queries use the guarded static fallback. */
    public static int sampleContextual(int info, IBlockState state, IBlockAccess access,
        BlockPos.MutableBlockPos pos, int x, int y, int z) {
        int flags = info & CONTEXT_MASK;
        int opacity = opacity(info);
        int emission = emission(info);
        if ((flags & CONTEXT_OPACITY) != 0) {
            pos.setPos(x, y, z);
            opacity = clampLight(state.getLightOpacity(access, pos));
        }
        if ((flags & CONTEXT_EMISSION) != 0) {
            pos.setPos(x, y, z);
            emission = clampLight(state.getLightValue(access, pos));
        }
        return withLightValues(info, opacity, emission);
    }

    private static int withLightValues(final int info, final int opacity, final int emission) {
        int resolved = info & ~(OPACITY_MASK | (OPACITY_MASK << EMISSION_SHIFT) | SIDED);
        resolved |= clampLight(opacity) | (clampLight(emission) << EMISSION_SHIFT);
        if ((resolved & DYNAMIC) != 0 || (resolved & REGISTRY) != 0 && (resolved & OPACITY_MASK) > 1) {
            resolved |= SIDED;
        }
        return resolved;
    }

    private static int clampLight(final int value) {
        return Math.min(15, Math.max(0, value));
    }

    public static int opacity(final int info) {
        return info & OPACITY_MASK;
    }

    /** A full-strength sky column crosses both the upper cell's bottom face and the lower cell's top face. */
    public static boolean canExtrudeDirectSky(final int level, final int above, final int below) {
        final int exitLoss = above & ((above & DYNAMIC) != 0 ? SKY_BOTTOM_ATTENUATES : OPACITY_MASK);
        final int entryLoss = below & ((below & DYNAMIC) != 0 ? SKY_TOP_ATTENUATES : OPACITY_MASK);
        return LightAttenuation.canExtrudeDirectSky(level, exitLoss, entryLoss);
    }

    public static int emission(final int info) {
        return (info >>> EMISSION_SHIFT) & 0xF;
    }

    public static boolean isFaceSolid(final int info, final int dirOrdinal) {
        return (info & (1 << (FACE_SHIFT + dirOrdinal))) != 0;
    }

    /**
     * Face-solid bitmask by AxisDirection ordinal; 0 when not REGISTRY.
     */
    public static int faceBits(final int info) {
        return (info >>> FACE_SHIFT) & FACE_MASK;
    }

    /**
     * Scalar absorption (1-15) for light entering {@code state} through the
     * face given by {@code dirOrdinal}. Identical semantics to
     * {@link FaceOcclusion#resolveScalarAbsorption} but sourced from the
     * packed info; only DYNAMIC blocks still dispatch to the interface.
     */
    public static int absorption(final int info, final IBlockState state, final int dirOrdinal) {
        if ((info & DYNAMIC) != 0) {
            return FaceOcclusion.resolveScalarAbsorption(state, dirOrdinal);
        }
        if ((info & SIDED) != 0 && !isFaceSolid(info, dirOrdinal))
            return 1;
        // Packed opacity is already 0..15; ordinary blocks need no face-bit read.
        return Math.max(1, info & OPACITY_MASK);
    }

}
