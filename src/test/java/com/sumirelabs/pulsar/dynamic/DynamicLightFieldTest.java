package com.sumirelabs.pulsar.dynamic;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightFieldTest {

    private static int index(int r, int x, int y, int z) {
        int s = r * 2 + 1;
        return x + r + s * (z + r + s * (y + r));
    }
    private static short[] air(int r) {
        short[] costs = new short[DynamicLightField.cube(r) * 6];
        Arrays.fill(costs, (short) 0x1111);
        return costs;
    }
    @Test
    void sharedLossesPreserveExpandedWireValuesAndPublicInputIsolation() {
        int radius = 3, size = DynamicLightField.cube(radius);
        var compact = DynamicLightField.propagate(0, 0, 0, radius, 0xEFA8, air(radius), new byte[size]);
        short[] cells = new short[size], losses = new short[size * 4];
        for (int i = 0; i < size; i++) {
            cells[i] = (short) compact.cell(i);
            for (int lane = 0; lane < 4; lane++)
                losses[4 * i + lane] = (short) compact.visualLoss(i, lane);
        }
        var expanded = new DynamicLightField(0, 0, 0, radius, cells, losses);
        cells[0]++;
        losses[0]++;
        assertTrue(expanded.sameLight(compact));
        var packet = new DynamicLightPacket();
        packet.mode = DynamicLights.Mode.VISUAL;
        packet.field = expanded;
        var buffer = Unpooled.buffer();
        try {
            packet.toBytes(buffer);
            var received = new DynamicLightPacket();
            received.fromBytes(buffer);
            assertTrue(received.field.sameLight(expanded));
            assertTrue(received.field.sameLight(compact));
        } finally {
            buffer.release();
        }
        var pure = DynamicLightField.propagate(0, 0, 0, radius, 0xFF00, air(radius), new byte[size]);
        assertEquals(DynamicLightField.BLOCKED, pure.visualLoss(index(radius, 0, 0, 0), 0));
    }
    @Test
    void everyClientReceivesTheBytesTheWorkerPrepared() throws Exception {
        var field = DynamicLightField.propagate(4, 70, -9, 6, 0xEFA8, air(6), new byte[DynamicLightField.cube(6)]);
        byte[] prepared = field.compressed(), raw = field.packetData(), read = new byte[raw.length + 1];
        var inflater = new java.util.zip.Inflater();
        inflater.setInput(prepared);
        assertEquals(raw.length, inflater.inflate(read));
        assertTrue(inflater.finished());
        inflater.end();
        assertArrayEquals(raw, Arrays.copyOf(read, raw.length));
        for (int client = 0; client < 2; client++) {
            var packet = new DynamicLightPacket();
            packet.mode = DynamicLights.Mode.GAMEPLAY;
            packet.source = client;
            packet.field = field;
            var buffer = Unpooled.buffer();
            try {
                packet.toBytes(buffer);
                byte[] sent = new byte[prepared.length];
                buffer.skipBytes(buffer.readableBytes() - sent.length - Integer.BYTES);
                assertEquals(sent.length, buffer.readInt());
                buffer.readBytes(sent);
                assertArrayEquals(prepared, sent);
            } finally {
                buffer.release();
            }
        }
        assertSame(prepared, field.compressed());
    }
    @Test
    void bothHandsCombinePerChannelAndLightDecaysInAllDirections() {
        int emission = DynamicLightField.merge(0xEE40, 0x9009);
        assertEquals(0xEE49, emission);
        var field = DynamicLightField.propagate(-32, 64, 17, 13, emission, air(13),
            new byte[DynamicLightField.cube(13)]);
        assertEquals(0xCC37, field.get(-31, 64, 17));
        assertEquals(0xAA36, field.get(-33, 65, 18));
        assertEquals(0, field.get(-32, 64, 31));
        assertEquals(0, field.get(-45, 64, 17));
        assertEquals(emission, field.get(-32, 64, 17));
    }
    @Test
    void opaqueWallCannotLeakThroughOrAroundTheVolumeBoundary() {
        int r = 5;
        short[] costs = air(r);
        for (int y = -r; y <= r; y++)
            for (int z = -r; z <= r; z++)
                Arrays.fill(costs, index(r, 1, y, z) * 6, index(r, 1, y, z) * 6 + 6, (short) 0xFFFF);
        var field = DynamicLightField.propagate(0, 0, 0, r, 0x6666, costs, new byte[DynamicLightField.cube(r)]);
        assertEquals(0, field.get(2, 0, 0));
        assertEquals(0x5555, field.get(-1, 0, 0));
    }
    @Test
    void coloredFilterNeverRestoresAnAbsorbedChannelButVanillaChannelSurvives() {
        int r = 5;
        short[] costs = air(r);
        for (int y = -r; y <= r; y++)
            for (int z = -r; z <= r; z++)
                Arrays.fill(costs, index(r, 1, y, z) * 6, index(r, 1, y, z) * 6 + 6, (short) 0x11FF);
        var field = DynamicLightField.propagate(0, 0, 0, r, 0x6666, costs, new byte[DynamicLightField.cube(r)]);
        assertEquals(0x4400, field.get(2, 0, 0));
        assertEquals(0x2200, field.get(4, 0, 0));
        assertEquals(4, DynamicLightField.brightness(field.get(2, 0, 0), true));
        assertEquals(4, DynamicLightField.brightness(field.get(2, 0, 0), false));
    }
    @Test
    void closedOutgoingFaceBlocksLightEvenWhenTheDestinationIsAir() {
        short[] costs = new short[27 * 6];
        Arrays.fill(costs, (short) 0xFFFF);
        Arrays.fill(costs, index(1, 1, 0, 0) * 6, index(1, 1, 0, 0) * 6 + 6, (short) 0x1111);
        byte[] exits = new byte[27];
        exits[index(1, 0, 0, 0)] = 1;
        assertEquals(0, DynamicLightField.propagate(0, 0, 0, 1, 0xFFFF, costs, exits).get(1, 0, 0));
        exits[index(1, 0, 0, 0)] = 0;
        assertEquals(0xDDDD, DynamicLightField.propagate(0, 0, 0, 1, 0xFFFF, costs, exits).get(1, 0, 0));
    }
    @Test
    void equalEuclideanDistanceHasEqualBrightnessWithoutADiamondFalloff() {
        int r = 8;
        var field = DynamicLightField.propagate(0, 0, 0, r, 0xFFFF, air(r), new byte[DynamicLightField.cube(r)]);
        for (int[] p : new int[][]{{5, 0, 0}, {3, 4, 0}, {0, -3, 4}, {-4, 0, -3}})
            assertEquals(0x5555, field.get(p[0], p[1], p[2]));
        assertEquals(0, field.get(8, 0, 0));
        assertEquals(0x1111, field.get(7, 0, 0));
    }
    @Test
    void warmSourceKeepsItsHueAsItDimsInsteadOfLeavingAStrongRedRim() {
        int r = 8;
        var field = DynamicLightField.propagate(0, 0, 0, r, 0xFFA6, air(r), new byte[DynamicLightField.cube(r)]);
        assertEquals(0xFFA6, field.get(0, 0, 0));
        assertEquals(0x3321, field.get(6, 0, 0));
    }
    @Test
    void unobstructedVolumeMatchesTheAnalyticRadialProfileInEveryCellAndChannel() {
        int r = 8, source = 0xED96;
        var field = DynamicLightField.propagate(0, 0, 0, r, source, air(r), new byte[DynamicLightField.cube(r)]);
        for (int x = -r; x <= r; x++)
            for (int y = -r; y <= r; y++)
                for (int z = -r; z <= r; z++) {
                    double multiplier = Math.max(0, 1 - Math.sqrt(x * x + y * y + z * z) / 7.75);
                    int expected = 0;
                    for (int shift = 0; shift < 16; shift += 4)
                        expected |= (int) ((source >>> shift & 15) * multiplier) << shift;
                    assertEquals(expected, field.get(x, y, z), "Radial mismatch at " + x + "," + y + "," + z);
                }
    }
    @Test
    void goingAroundAnObstacleAddsLossInsteadOfLightingStraightThroughIt() {
        int r = 8;
        short[] costs = air(r);
        for (int y = -r; y <= r; y++)
            for (int z = -r; z <= r; z++)
                Arrays.fill(costs, index(r, 1, y, z) * 6, index(r, 1, y, z) * 6 + 6, (short) 0xFFFF);
        Arrays.fill(costs, index(r, 1, 1, 0) * 6, index(r, 1, 1, 0) * 6 + 6, (short) 0x1111);
        var field = DynamicLightField.propagate(0, 0, 0, r, 0xFFFF, costs, new byte[DynamicLightField.cube(r)]);
        assertEquals(0x7777, field.get(2, 0, 0));
        assertEquals(0xBBBB, field.get(-2, 0, 0));
    }
    @Test
    void partialColorAbsorptionDoesNotGetNormalizedBackToTheSourceHue() {
        int r = 8;
        short[] costs = air(r);
        for (int y = -r; y <= r; y++)
            for (int z = -r; z <= r; z++)
                Arrays.fill(costs, index(r, 1, y, z) * 6, index(r, 1, y, z) * 6 + 6, (short) 0x116F);
        var field = DynamicLightField.propagate(0, 0, 0, r, 0xFFA6, costs, new byte[DynamicLightField.cube(r)]);
        int value = field.get(2, 0, 0);
        assertEquals(0, value & 15);
        assertTrue((value >>> 4 & 15) <= 2, "Filter loss was restored by hue preservation");
        assertEquals(11, value >>> 8 & 15);
    }
    @Test
    void fieldsOwnTheirCellsAndOverlapsCanBeRemovedWithoutMutatingStaticLight() {
        short[] cells = {(short) 0xF007};
        var blue = new DynamicLightField(1, 2, 3, 0, cells);
        cells[0] = 0;
        var red = new DynamicLightField(1, 2, 3, 0, new short[]{(short) 0x8800});
        assertEquals(0xF807, DynamicLightField.merge(blue.get(1, 2, 3), red.get(1, 2, 3)));
        assertEquals(0x8800, red.get(1, 2, 3));
        assertEquals(0xF007, blue.get(1, 2, 3));
        assertEquals(15, DynamicLightField.brightness(blue.get(1, 2, 3), false));
        assertEquals(7, DynamicLightField.brightness(blue.get(1, 2, 3), true));
    }
    @Test
    void codecRoundTripsMaximumVolumeAndRejectsTrailingAndTruncatedData() {
        short[] cells = new short[DynamicLightField.cube(14)];
        var random = new java.util.Random(4);
        for (int i = 0; i < cells.length; i++)
            cells[i] = (short) random.nextInt(65536);
        var packet = new DynamicLightPacket();
        packet.mode = DynamicLights.Mode.GAMEPLAY;
        packet.session = 100;
        packet.revision = 123;
        packet.dimension = -1;
        packet.source = 7;
        packet.rgb = true;
        packet.projected = true;
        packet.field = new DynamicLightField(-8, 72, 15, 14, cells);
        var buffer = Unpooled.buffer();
        try {
            packet.toBytes(buffer);
            var decoded = new DynamicLightPacket();
            decoded.fromBytes(buffer.duplicate());
            assertTrue(packet.field.sameLight(decoded.field));
            assertEquals(100, decoded.session);
            assertEquals(123, decoded.revision);
            assertEquals(packet.mode, decoded.mode);
            assertEquals(-1, decoded.dimension);
            assertThrows(IllegalArgumentException.class,
                () -> new DynamicLightPacket().fromBytes(buffer.slice(0, buffer.readableBytes() - 1)));
            buffer.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> new DynamicLightPacket().fromBytes(buffer.duplicate()));
        } finally {
            buffer.release();
        }
    }
    @Test
    void tombstonesAndOffAcknowledgementRoundTripWithoutAllocatingAField() {
        var packet = new DynamicLightPacket();
        packet.mode = DynamicLights.Mode.OFF;
        packet.session = 77;
        var buffer = Unpooled.buffer();
        try {
            packet.toBytes(buffer);
            var decoded = new DynamicLightPacket();
            decoded.fromBytes(buffer);
            assertNull(decoded.field);
            assertEquals(DynamicLights.Mode.OFF, decoded.mode);
            assertEquals(77, decoded.session);
        } finally {
            buffer.release();
        }
    }
    @Test
    void visualTransportRetainsSubLevelLightAndAbsorptionOutsideTheIntegerGameplayField() {
        int r = 11;
        short[] costs = air(r);
        var field = DynamicLightField.propagate(0, 0, 0, r, 0xEEA6, costs, new byte[DynamicLightField.cube(r)]);
        assertEquals(0, field.get(8, 0, 0));
        assertEquals(0, field.visualLoss(index(r, 8, 0, 0), 2));
        for (int y = -r; y <= r; y++)
            for (int z = -r; z <= r; z++)
                Arrays.fill(costs, index(r, 1, y, z) * 6, index(r, 1, y, z) * 6 + 6, (short) 0x11FF);
        var filtered = DynamicLightField.propagate(0, 0, 0, r, 0xEEA6, costs, new byte[DynamicLightField.cube(r)]);
        assertEquals(DynamicLightField.BLOCKED, filtered.visualLoss(index(r, 2, 0, 0), 0));
        assertEquals(DynamicLightField.BLOCKED, filtered.visualLoss(index(r, 2, 0, 0), 1));
        var packet = new DynamicLightPacket();
        packet.mode = DynamicLights.Mode.GAMEPLAY;
        packet.field = filtered;
        var buffer = Unpooled.buffer();
        try {
            packet.toBytes(buffer);
            var copy = new DynamicLightPacket();
            copy.fromBytes(buffer);
            assertTrue(filtered.sameLight(copy.field));
            assertTrue(copy.field.hasVisualData());
        } finally {
            buffer.release();
        }
    }

}
