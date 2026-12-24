/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HeldBlockEventsTest {

    private final HeldBlockEvents<String> events = new HeldBlockEvents<>();

    private List<String> release(Long... waiting) {
        List<String> sent = new ArrayList<>();
        events.release(Set.of(waiting)::contains, sent::add);
        return sent;
    }

    @Test
    void eventsFollowTheBlocksOfTheirOwnChunkInOrder() {
        events.hold(1L, "open");
        events.hold(2L, "note");
        events.hold(1L, "close");
        events.hold(1L, "open");

        assertEquals(List.of(), release(1L, 2L));
        assertEquals(List.of("open", "close", "open"), release(2L));
        assertEquals(List.of("note"), release());
        assertEquals(List.of(), release());
    }

    @Test
    void anUnloadedChunkTakesItsEventsWithIt() {
        events.hold(1L, "open");
        events.hold(2L, "note");
        events.remove(1L);
        assertEquals(List.of("note"), release());

        events.hold(3L, "open");
        events.clear();
        assertEquals(List.of(), release());
    }

}
