/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.rgb;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RgbSnapshotCellTest {

    @Test
    void predictedCellsChangeAndEverythingElseIsShared() {
        byte[][][] data = new byte[3][2][];
        for (int c = 0; c < 3; c++)
            data[c][1] = new byte[2048];
        data[0][1][0] = 0x5A;
        RgbSnapshot before = new RgbSnapshot(0, 7L, data);

        RgbSnapshot after = predict(before, 3, 17, 5, 0x0E0E0C02);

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
        assertSame(before, predict(before, 0, 999, 0, 0x0F0F0F0F));
        // A section that had no light gets its own planes.
        RgbSnapshot low = predict(before, 0, 2, 0, 0x0F00000F);
        assertEquals(0x00F, low.get(0, 2, 0));
        assertEquals(15, low.canonical(0, 2, 0));
        assertEquals(before.get(0, 16, 0), low.get(0, 16, 0));
    }
    @Test
    void everyPredictionStartsFromWhatTheServerSent() {
        RgbSnapshot sent = new RgbSnapshot(0, 7L, new byte[3][2][]);
        RgbSnapshot first = predict(sent, 1, 1, 1, 0x05010203);
        assertEquals(0x05010203, first.levels(1, 1, 1));
        assertSame(sent, first.fromServer());
        assertSame(sent, sent.fromServer());

        RgbSnapshot second = predict(first, 2, 1, 1, 0x04040404);
        assertEquals(0, second.levels(1, 1, 1), "A cell of an earlier prediction stayed");
        assertEquals(0x04040404, second.levels(2, 1, 1));
        assertSame(sent, second.fromServer());
        assertSame(sent, RgbSnapshot.Prediction.of(second).snapshot(), "Nothing predicted, nothing copied");
        assertNull(RgbSnapshot.Prediction.of(null));
    }
    @Test
    void cellsOfOneSectionShareItsNewPlanes() {
        RgbSnapshot sent = new RgbSnapshot(0, 7L, new byte[3][2][]);
        var prediction = RgbSnapshot.Prediction.of(sent);
        for (int x = 0; x < 16; x++)
            prediction.set(x, 20, 3, 0x01010101 * x);
        prediction.set(4, 20, 3, 0x0A0B0C0D);
        RgbSnapshot drawn = prediction.snapshot();
        for (int x = 0; x < 16; x++)
            assertEquals(x == 4 ? 0x0A0B0C0D : 0x01010101 * x, drawn.levels(x, 20, 3));
        assertEquals(-1L, drawn.changedBounds(sent, 0));
        assertTrue(drawn.changedBounds(sent, 1) >= 0);
        assertEquals(0, sent.levels(4, 20, 3));
    }
    private static RgbSnapshot predict(RgbSnapshot drawn, int x, int y, int z, int levels) {
        var prediction = RgbSnapshot.Prediction.of(drawn);
        prediction.set(x, y, z, levels);
        return prediction.snapshot();
    }

}
