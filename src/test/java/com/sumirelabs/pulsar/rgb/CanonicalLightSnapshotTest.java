/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.sumirelabs.pulsar.rgb;

import java.lang.reflect.Proxy;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.light.PulsarChunk;
import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.WorldHeightContext;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalLightSnapshotTest {

    private static PulsarChunk chunk(SWMRNibbleArray[] block, SWMRNibbleArray[] sky) {
        return (PulsarChunk) Proxy.newProxyInstance(PulsarChunk.class.getClassLoader(),
            new Class<?>[]{PulsarChunk.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "pulsar$getBlockNibbles" -> block;
                case "pulsar$getSkyNibbles" -> sky;
                default -> throw new AssertionError(method);
            });
    }

    @Test
    void onlyBottomFaceChangesPropagateThroughMissingSections() {
        var height = WorldHeightContext.contiguous(-2, 2);
        var sky = new SWMRNibbleArray[height.getTotalLightSections()];
        var chunk = chunk(new SWMRNibbleArray[sky.length], sky);
        byte[] top = new byte[SWMRNibbleArray.ARRAY_SIZE];
        for (int i = 0; i < 128; i++)
            top[i] = (byte) i;
        sky[height.getLightSectionIndex(3)] = new SWMRNibbleArray(top);
        // The upper padding supplies all five sections even though it has no packet slot.
        var sent = new CanonicalLightSnapshot(chunk, true);
        top[128] = 99;
        assertEquals(0, sent.changedSectionMask(chunk, height, -1));
        top[7]++;
        assertEquals(0b11111, sent.changedSectionMask(chunk, height, -1));
        assertEquals(0b00101, sent.changedSectionMask(chunk, height, 0b00101));
        top[7]--;

        byte[] direct = new byte[SWMRNibbleArray.ARRAY_SIZE];
        for (int offset = 0; offset < direct.length; offset += 128)
            System.arraycopy(top, 0, direct, offset, 128);
        sky[height.getLightSectionIndex(0)] = new SWMRNibbleArray(direct);
        assertEquals(0, sent.changedSectionMask(chunk, height, -1));
        direct[128 + 27]++;
        assertEquals(0b00100, sent.changedSectionMask(chunk, height, -1));
        var sentDirect = new CanonicalLightSnapshot(chunk, true);
        sky[height.getLightSectionIndex(0)] = new SWMRNibbleArray(null, true);
        assertEquals(0b00100, sentDirect.changedSectionMask(chunk, height, -1));

        sky[height.getLightSectionIndex(0)] = new SWMRNibbleArray(direct);
        direct[27]++;
        assertEquals(0b00111, sent.changedSectionMask(chunk, height, -1));
    }

    @Test
    void openSkyExplicitDarknessAndAbsentBlockLightMatchTheirPacketValues() {
        var height = WorldHeightContext.contiguous(0, 2);
        var sky = new SWMRNibbleArray[height.getTotalLightSections()];
        var block = new SWMRNibbleArray[sky.length];
        var chunk = chunk(block, sky);
        var sent = new CanonicalLightSnapshot(chunk, true);
        sky[height.getLightSectionIndex(1)] = new SWMRNibbleArray();
        block[height.getLightSectionIndex(2)] = new SWMRNibbleArray(new byte[SWMRNibbleArray.ARRAY_SIZE]);
        assertEquals(0b011, sent.changedSectionMask(chunk, height, -1));
        var dark = new CanonicalLightSnapshot(chunk, true);
        sky[height.getLightSectionIndex(1)] = new SWMRNibbleArray(new byte[SWMRNibbleArray.ARRAY_SIZE]);
        assertEquals(0, dark.changedSectionMask(chunk, height, -1));
        sky[height.getLightSectionIndex(1)].setFull();
        sky[height.getLightSectionIndex(1)].updateVisible();
        assertEquals(0, sent.changedSectionMask(chunk, height, -1));
        assertEquals(0b011, dark.changedSectionMask(chunk, height, -1));
    }

}
