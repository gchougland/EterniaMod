package com.hexvane.eterniamod.perf;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldStallMonitorTest {
    @Test void stalledWorldDoesNotAccumulateProbesAndCanRecover() {
        var stalled = new WorldStallMonitor.Probe();
        var healthy = new WorldStallMonitor.Probe();
        var queue = new ArrayList<Runnable>();
        var reports = new ArrayList<Long>();
        for (int seconds = 0; seconds <= 75; seconds += 5) {
            stalled.check(SECONDS.toNanos(seconds), queue::add, reports::add);
            healthy.check(SECONDS.toNanos(seconds), Runnable::run, reports::add);
        }
        assertEquals(1, queue.size());
        assertEquals(List.of(15L, 75L), reports);
        queue.removeFirst().run();
        stalled.check(SECONDS.toNanos(80), queue::add, reports::add);
        assertEquals(1, queue.size());
        assertEquals(List.of(15L, 75L), reports);
    }
}
