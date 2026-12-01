/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.Set;

import org.junit.jupiter.api.Test;

import com.sumirelabs.pulsar.util.CoordinateUtils;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPacketGroupsTest {

    private record Packet(long since, boolean waiting) {
    }

    private static long key(int x, int z) {
        return CoordinateUtils.getChunkKey(x, z);
    }

    private static Set<Long> held(DeferredChunkUpdates<Packet> queue, long now, int maxTicks) {
        return Set.copyOf(ChunkPacketGroups.held(queue, (key, packet) -> packet.waiting, Packet::since, now, maxTicks));
    }

    @Test
    void readyChunksWaitForTouchingChunksIncludingDiagonals() {
        var queue = new DeferredChunkUpdates<Packet>();
        queue.defer(key(0, 0), new Packet(10, true));
        queue.defer(key(1, 1), new Packet(10, false));
        queue.defer(key(2, 2), new Packet(10, false));
        queue.defer(key(5, 0), new Packet(10, false)); // Separate group: nothing to wait for.
        assertEquals(Set.of(key(0, 0), key(1, 1), key(2, 2)), held(queue, 11, 4));
    }

    @Test
    void groupsWithoutWaitingMembersSendTogether() {
        var queue = new DeferredChunkUpdates<Packet>();
        queue.defer(key(0, 0), new Packet(10, false));
        queue.defer(key(1, 0), new Packet(10, false));
        assertTrue(held(queue, 10, 4).isEmpty());
    }

    @Test
    void waitIsCappedFromTheOldestMember() {
        var queue = new DeferredChunkUpdates<Packet>();
        queue.defer(key(0, 0), new Packet(10, true));
        queue.defer(key(0, 1), new Packet(13, false));
        assertFalse(held(queue, 13, 4).isEmpty());
        assertTrue(held(queue, 14, 4).isEmpty());
    }

    @Test
    void zeroDisablesGrouping() {
        var queue = new DeferredChunkUpdates<Packet>();
        queue.defer(key(0, 0), new Packet(10, true));
        queue.defer(key(0, 1), new Packet(10, false));
        assertTrue(held(queue, 10, 0).isEmpty());
    }

    @Test
    void negativeCoordinatesConnect() {
        var queue = new DeferredChunkUpdates<Packet>();
        queue.defer(key(-1, -1), new Packet(0, true));
        queue.defer(key(0, 0), new Packet(0, false));
        queue.defer(key(-2, 0), new Packet(0, false));
        assertEquals(3, held(queue, 0, 4).size());
    }

}
