package com.hexvane.eterniamod.perf;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PerfTest {
    @AfterEach void clear() { PerfLog.reset(); }

    private static BandwidthReport.Totals t(long sc, long sb, long rc, long rb) { return new BandwidthReport.Totals(sc, sb, rc, rb); }

    @Test void storageOnAWorldThreadIsCountedAndOtherThreadsAreNot() throws Exception {
        var services = new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore());
        services.batch(() -> null);
        assertTrue(PerfLog.tickThreadCallers().isEmpty(), "the test thread is not a world thread");
        var world = new Thread(() -> { services.batch(() -> null); services.batch(() -> null); }, "WorldThread - test");
        world.start(); world.join();
        var callers = PerfLog.tickThreadCallers();
        assertEquals(1, callers.size());
        assertEquals(2L, callers.getFirst().getValue(), "both batches on the world thread are counted");
        PerfLog.reset();
        assertTrue(PerfLog.tickThreadCallers().isEmpty());
    }

    @Test void bandwidthIsTheChangeBetweenTwoReadings() {
        var before = List.of(
            new BandwidthReport.Reading("Mira", "housing", Map.of("EntityUpdates", t(100, 50_000, 0, 0), "ChatMessage", t(5, 500, 2, 100))),
            new BandwidthReport.Reading("Leaver", "hub", Map.of("EntityUpdates", t(10, 1_000, 0, 0))));
        var after = List.of(
            new BandwidthReport.Reading("Mira", "housing", Map.of("EntityUpdates", t(200, 150_000, 0, 0), "ChatMessage", t(5, 500, 4, 300))),
            new BandwidthReport.Reading("Joiner", "hub", Map.of("SetChunk", t(40, 400_000, 0, 0))));
        var r = BandwidthReport.between(before, after, 10);
        assertEquals(t(140, 500_000, 2, 200), r.all(), "Mira's change plus everything the new player received; the leaver is gone");
        assertEquals("SetChunk", r.packets().getFirst().name(), "largest first");
        assertEquals(t(100, 100_000, 0, 0), r.packets().stream().filter(l -> l.name().equals("EntityUpdates")).findFirst().orElseThrow().totals());
        assertEquals("Joiner", r.players().getFirst().name());
        assertEquals(50_000, r.sentPerSecond(), 0.001);
        assertEquals(List.of("hub", "housing"), r.worlds().stream().map(BandwidthReport.Line::name).toList());
        assertFalse(r.packets().stream().anyMatch(l -> l.name().equals("Unchanged")), "unchanged packets are skipped");
    }

    @Test void bytesReadNicely() {
        assertEquals("512 B", BandwidthReport.bytes(512));
        assertEquals("1.5 KB", BandwidthReport.bytes(1536));
        assertEquals("2.00 MB", BandwidthReport.bytes(2 * 1024 * 1024));
    }

    @Test void slowTasksAreKeptSlowestFirstAndBounded() {
        for (int i = 0; i < PerfLog.KEEP + 50; i++) PerfLog.task("step " + i, i);
        var slowest = PerfLog.slowestTasks(3);
        assertEquals(List.of(PerfLog.KEEP + 49L, PerfLog.KEEP + 48L, PerfLog.KEEP + 47L), slowest.stream().map(PerfLog.Task::millis).toList());
        assertTrue(PerfLog.slowestTasks(10_000).size() <= PerfLog.KEEP);
    }

    @Test void transactionsOnAWorldThreadAreCounted() throws Exception {
        long start = System.nanoTime();
        PerfLog.transactionStarted();
        assertEquals(1, PerfLog.inFlight());
        PerfLog.transactionEnded(start, start, start, false);
        assertEquals(0, PerfLog.inFlight());
        var worker = Thread.ofPlatform().name("WorldThread - housing").start(() -> { PerfLog.transactionStarted(); PerfLog.transactionEnded(System.nanoTime(), 0, 0, true); });
        worker.join();
        assertEquals(2, PerfLog.total());
        assertEquals(1, PerfLog.onTickThreadTotal());
        assertTrue(PerfLog.transactions().stream().anyMatch(t -> t.onTickThread() && t.failed()));
        assertFalse(PerfLog.isTickThread("Eternia-services-menu"));
    }
}
