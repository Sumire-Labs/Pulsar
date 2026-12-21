/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.light.ChunkLightHelper;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import static org.junit.jupiter.api.Assertions.*;

class RgbLazySkyProjectionTest {

    // Light sections -1..4.
    private static final WorldHeightContext HEIGHT = WorldHeightContext.contiguous(0, 3);

    private static SWMRNibbleArray none() {
        return new SWMRNibbleArray(null, true);
    }
    private static SWMRNibbleArray dark() {
        return new SWMRNibbleArray();
    }
    private static SWMRNibbleArray full() {
        SWMRNibbleArray nibble = new SWMRNibbleArray();
        nibble.setFull();
        nibble.updateVisible();
        return nibble;
    }
    /** Every cell differs, so a wrong extrusion source shows up somewhere. */
    private static SWMRNibbleArray lit(int seed) {
        byte[] bytes = new byte[2048];
        for (int i = 0; i < 4096; i++) {
            int value = (i * 7 + (i >> 8) * 3 + seed) % 16;
            bytes[i >> 1] |= (byte) (value << ((i & 1) << 2));
        }
        return new SWMRNibbleArray(bytes);
    }
    private static RgbStorage storage(SWMRNibbleArray[][] channels) {
        RgbStorage storage = new RgbStorage(HEIGHT.getMinLightSection(), HEIGHT.getTotalLightSections());
        for (int c = 0; c < 3; c++)
            for (int s = 0; s < channels[c].length; s++)
                storage.channels[c][s] = channels[c][s];
        return storage;
    }
    /** Projects every section over the given previous canonical array and checks every cell. */
    private static SWMRNibbleArray[] projectAndCompare(RgbStorage storage, SWMRNibbleArray[] previous) {
        RgbSnapshot snapshot = storage.maximumSnapshot(1, true, null);
        boolean[] lazy = storage.lazySkySections();
        SWMRNibbleArray[] canonical = previous.clone();
        for (int s = 0; s < canonical.length; s++) {
            SWMRNibbleArray value = RgbCanonicalLight.project(snapshot, s, previous[s], lazy != null && lazy[s]);
            if (value != null)
                canonical[s] = value;
            assertEquals(lazy != null && lazy[s], canonical[s].isNullNibbleVisible(), "NULL state of section " + s);
        }
        for (int y = -16; y < 80; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++)
                    assertEquals(snapshot.canonical(x, y, z), ChunkLightHelper.getSkyLight(HEIGHT, canonical, x, y, z),
                        "light at " + x + "," + y + "," + z);
        return canonical;
    }

    @Test
    void sectionsWithOnlyNullChannelsStayNullAndReadTheRgbMaximum() {
        // Index 0 is section -1. Index 4 extrudes red from index 5 while green has its own data.
        SWMRNibbleArray[][] channels = {
            {none(), lit(1), none(), none(), none(), lit(2)},
            {none(), none(), none(), none(), lit(3), lit(4)},
            {none(), none(), none(), none(), none(), dark()},
        };
        SWMRNibbleArray[] previous = {none(), none(), full(), none(), full(), none()};
        SWMRNibbleArray keptNull = previous[3];
        SWMRNibbleArray[] canonical = projectAndCompare(storage(channels), previous);
        // An existing NULL section is kept as is; a non-null one under NULL channels goes back to NULL.
        assertSame(keptNull, canonical[3]);
        assertNotSame(previous[2], canonical[2]);
    }

    @Test
    void aDarkSectionUnderLightStaysZeroInsteadOfExtrudingFromAbove() {
        // Index 4 (section 3) is dark in every channel under a full section; NULL would read 15 there.
        SWMRNibbleArray[][] channels = {
            {none(), none(), none(), none(), dark(), full()},
            {none(), none(), none(), none(), dark(), dark()},
            {none(), none(), none(), none(), dark(), dark()},
        };
        SWMRNibbleArray[] canonical = projectAndCompare(storage(channels),
            new SWMRNibbleArray[]{none(), none(), none(), none(), none(), none()});
        assertFalse(canonical[4].isNullNibbleVisible());
        assertEquals(15, ChunkLightHelper.getSkyLight(HEIGHT, canonical, 0, 70, 0));
        assertEquals(0, ChunkLightHelper.getSkyLight(HEIGHT, canonical, 0, 50, 0));
        assertEquals(0, ChunkLightHelper.getSkyLight(HEIGHT, canonical, 0, 20, 0));
    }

    @Test
    void noLazySectionsMeansNoMarks() {
        SWMRNibbleArray[][] channels = new SWMRNibbleArray[3][6];
        for (SWMRNibbleArray[] channel : channels)
            for (int s = 0; s < channel.length; s++)
                channel[s] = full();
        assertNull(storage(channels).lazySkySections());
    }

}
