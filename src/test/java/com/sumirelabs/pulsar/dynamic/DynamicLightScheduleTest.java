package com.sumirelabs.pulsar.dynamic;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicLightScheduleTest {

    private static DynamicLights.Source source(boolean dirty, boolean player, long sampled) {
        var source = new DynamicLights.Source();
        source.dirty = dirty;
        source.player = player;
        source.sampled = sampled;
        return source;
    }
    @Test
    void movingPlayerIsCapturedBeforeOlderStationaryRefreshes() {
        var player = source(true, true, 100);
        var movingItem = source(true, false, 50);
        var sources = new ArrayList<DynamicLights.Source>();
        for (int i = 0; i < 40; i++)
            sources.add(source(false, false, i));
        sources.add(movingItem);
        sources.add(player);
        sources.sort(DynamicLights.SCHEDULE);
        assertSame(player, sources.get(0));
        assertSame(movingItem, sources.get(1));
    }
    @Test
    void stationaryRefreshesStillRotateOldestFirst() {
        var newer = source(false, false, 20);
        var older = source(false, false, 10);
        var sources = new ArrayList<>(List.of(newer, older));
        sources.sort(DynamicLights.SCHEDULE);
        assertSame(older, sources.get(0));
    }

}
