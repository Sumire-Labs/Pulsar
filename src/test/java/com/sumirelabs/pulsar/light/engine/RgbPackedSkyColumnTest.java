/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.engine;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.rgb.PackedRgbLight;

import static org.junit.jupiter.api.Assertions.*;

class RgbPackedSkyColumnTest {

    // The processor reads a block state when its class loads; run alone, nothing else has registered blocks.
    @BeforeAll
    static void bootstrap() {
        net.minecraft.init.Bootstrap.register();
    }

    @Test
    void onlyFullComponentsAreDirectSkySources() {
        for (int r = 0; r < 16; r++)
            for (int g = 0; g < 16; g++)
                for (int b = 0; b < 16; b++) {
                    int expected = PackedRgbLight.pack(r == 15 ? 15 : 0, g == 15 ? 15 : 0, b == 15 ? 15 : 0);
                    assertEquals(expected, RgbPackedSkyColumnProcessor.fullMask(PackedRgbLight.pack(r, g, b)));
                }
    }

}
