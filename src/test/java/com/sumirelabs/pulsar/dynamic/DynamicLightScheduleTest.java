package com.sumirelabs.pulsar.dynamic;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightScheduleTest {

    private final Map<DynamicLights.Source, String> names = new IdentityHashMap<>();

    private DynamicLights.Source source(String name, boolean dirty, boolean player, boolean near, long since,
        long sampled) {
        var source = new DynamicLights.Source();
        source.dirty = dirty;
        source.player = player;
        source.near = near;
        source.dirtySince = since;
        source.sampled = sampled;
        names.put(source, name);
        return source;
    }

    @Test
    void movingPlayerIsCapturedBeforeOlderStationaryRefreshes() {
        var player = source("player", true, true, false, 100, 100);
        var movingItem = source("item", true, false, false, 50, 50);
        var sources = new ArrayList<DynamicLights.Source>();
        for (int i = 0; i < 40; i++)
            sources.add(source("still" + i, false, false, false, 0, i));
        sources.add(movingItem);
        sources.add(player);
        sources.sort(DynamicLights.SCHEDULE);
        assertSame(player, sources.get(0));
        assertSame(movingItem, sources.get(1));
    }
    @Test
    void stationaryRefreshesStillRotateOldestFirst() {
        var newer = source("newer", false, false, false, 0, 20);
        var older = source("older", false, false, false, 0, 10);
        var sources = new ArrayList<>(List.of(newer, older));
        sources.sort(DynamicLights.SCHEDULE);
        assertSame(older, sources.get(0));
    }
    @Test
    void movedLightsGoFirstPlayersThenNearbyThenLongestWaiting() {
        var order = new ArrayList<>(List.of(
            source("still-old", false, false, true, 0, 1),
            source("far-old", true, false, false, 5, 0),
            source("near-new", true, false, true, 30, 0),
            source("near-old", true, false, true, 10, 0),
            source("player", true, true, false, 40, 0),
            source("still-new", false, false, true, 0, 9)));
        order.sort(DynamicLights.SCHEDULE);
        assertEquals(List.of("player", "near-old", "near-new", "far-old", "still-old", "still-new"),
            order.stream().map(names::get).toList());
    }

}
