/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.util.WorldHeightContext;

/**
 * Reads stand-ins shaped like Caves &amp; Cliffs API: a static
 * {@code getHeightInfo(World)} returning an interface, and a context class
 * with the packet order on {@code wireBit(int)}.
 */
public class CavesCliffsHeightReaderTest {

    @Test
    void legacyOrderKeepsVanillaIndicesAndPacketBits() throws Throwable {
        final WorldHeightContext context = read(new Context(-64, 320, false));

        assertEquals(-64, context.getMinBlockY());
        assertEquals(319, context.getMaxBlockY());
        for (int sectionY = -4; sectionY <= 19; ++sectionY) {
            final int expected = sectionY >= 0 ? sectionY : 19 - sectionY;
            assertEquals(expected, context.getStorageIndex(sectionY));
            assertEquals(expected, context.getPacketBit(sectionY));
        }
        assertEquals(0xFFFFFF, context.getFullChunkSectionMask());
    }

    @Test
    void modernOrderSortsStorageButKeepsLegacyPacketBits() throws Throwable {
        final WorldHeightContext context = read(new Context(-64, 320, true));

        for (int sectionY = -4; sectionY <= 19; ++sectionY) {
            assertEquals(sectionY + 4, context.getStorageIndex(sectionY));
            assertEquals(sectionY >= 0 ? sectionY : 19 - sectionY, context.getPacketBit(sectionY));
        }
        assertEquals(1 << 23, context.storageMaskToPacketMask(1));
        assertEquals(1, context.packetMaskToStorageMask(1 << 23));
    }

    @Test
    void contextWithoutAccessiblePacketOrderUsesStorageIndices() throws Throwable {
        final WorldHeightContext context = read(new HiddenContext(-16, 256));

        assertEquals(-1, context.getMinSection());
        assertEquals(15, context.getMaxSection());
        assertEquals(0, context.getStorageIndex(-1));
        assertEquals(0, context.getPacketBit(-1));
        assertEquals(16, context.getPacketBit(15));
    }

    @Test
    void vanillaHeightReturnsTheSharedVanillaContext() throws Throwable {
        assertSame(WorldHeightContext.VANILLA, read(new Context(0, 256, false)));
        assertSame(WorldHeightContext.VANILLA, read(new Context(0, 256, true)));
    }

    @Test
    void upwardOnlyHeightUsesAscendingStorage() throws Throwable {
        final WorldHeightContext context = read(new Context(0, 512, false));

        assertEquals(0, context.getMinSection());
        assertEquals(31, context.getMaxSection());
        assertEquals(31, context.getStorageIndex(31));
        assertEquals(31, context.getPacketBit(31));
    }

    @Test
    void heightBeyondPacketMasksIsRejected() {
        assertThrows(IllegalStateException.class, () -> read(new Context(-64, 512, false)));
    }

    private static WorldHeightContext read(final Object info) throws Throwable {
        Api.current = info;
        final CavesCliffsHeightBridge.Reader reader = CavesCliffsHeightBridge.Reader.resolve(Api.class, World.class);
        return reader.read(reader.heightInfo(new World()));
    }

    public static final class World {}

    public static final class Api {
        static Object current;

        public static Info getHeightInfo(final World world) {
            return (Info) current;
        }
    }

    public interface Info {
        int minY();

        boolean isInBounds(int y);

        /** Storage index of a block Y. */
        int sectionIndex(int y);
    }

    /** LEGACY or MODERN storage, packets always LEGACY. */
    public static final class Context implements Info {
        private final int minY;
        private final int topY;
        private final boolean modern;

        Context(final int minY, final int topY, final boolean modern) {
            this.minY = minY;
            this.topY = topY;
            this.modern = modern;
        }

        @Override
        public int minY() {
            return this.minY;
        }

        @Override
        public boolean isInBounds(final int y) {
            return y >= this.minY && y < this.topY;
        }

        @Override
        public int sectionIndex(final int y) {
            final int sectionY = y >> 4;
            return this.modern ? sectionY - (this.minY >> 4) : this.wireBit(sectionY);
        }

        public int wireBit(final int sectionY) {
            return sectionY >= 0 ? sectionY : ((this.topY - 1) >> 4) - sectionY;
        }
    }

    /** Ascending storage from the bottom, behind a class the API does not export. */
    static final class HiddenContext implements Info {
        private final int minY;
        private final int topY;

        HiddenContext(final int minY, final int topY) {
            this.minY = minY;
            this.topY = topY;
        }

        @Override
        public int minY() {
            return this.minY;
        }

        @Override
        public boolean isInBounds(final int y) {
            return y >= this.minY && y < this.topY;
        }

        @Override
        public int sectionIndex(final int y) {
            return (y >> 4) - (this.minY >> 4);
        }

        public int wireBit(final int sectionY) {
            throw new AssertionError("A package-private context is not reachable through public lookup");
        }
    }

}
