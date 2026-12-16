/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.rgb;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class RgbSnapshotCellTest {

    @Test
    void oneCellChangesAndEverythingElseIsShared() {
        byte[][][] data = new byte[3][2][];
        for (int c = 0; c < 3; c++)
            data[c][1] = new byte[2048];
        data[0][1][0] = 0x5A;
        RgbSnapshot before = new RgbSnapshot(0, 7L, data);

        RgbSnapshot after = before.withCell(3, 17, 5, 0xEC2, 14);

        assertEquals(0xEC2, after.get(3, 17, 5));
        assertEquals(14, after.canonical(3, 17, 5));
        assertEquals(before.get(0, 16, 0), after.get(0, 16, 0));
        assertEquals(before.get(1, 16, 0), after.get(1, 16, 0));
        assertEquals(0, after.get(4, 17, 5));
        assertEquals(0, after.get(2, 17, 5));
        // The source stays as published, and the server's next snapshot still replaces the copy.
        assertEquals(0, before.get(3, 17, 5));
        assertEquals(0, before.canonical(3, 17, 5));
        assertEquals(before.revision, after.revision);
        assertNotSame(before, after);
        assertSame(before, before.withCell(0, 999, 0, 0xFFF, 15));
        // A section that had no light gets its own planes.
        RgbSnapshot low = before.withCell(0, 2, 0, 0x00F, 15);
        assertEquals(0x00F, low.get(0, 2, 0));
        assertEquals(15, low.canonical(0, 2, 0));
        assertEquals(before.get(0, 16, 0), low.get(0, 16, 0));
    }

}
