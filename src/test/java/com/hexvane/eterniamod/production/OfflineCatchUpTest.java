package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Stations catch up the time their owner was away in one go: a little slower than online, and only until full. */
class OfflineCatchUpTest {
    private static final ProductionRules R = ProductionRules.DEFAULT;

    private static Profession profession(String id) { return new Professions(OfflineCatchUpTest.class.getClassLoader()).get(id); }

    private static StationProgress station(Profession p, int level) {
        var s = new StationProgress();
        s.profession = p.id();
        s.level = level;
        s.peakLevel = level;
        return s;
    }

    @Test void awayTimeFillsAtNinetyFivePercentOfTheOnlineRate() {
        for (String id : new String[] {"miner", "farmer", "lumberjack", "fisher"}) {
            var p = profession(id);
            var s = station(p, 12);
            var m = new Mods();
            double tenMinutes = 600;
            double expected = ProductionMath.perMinute(R, p, s, m) * 10 * ProductionMath.OFFLINE_RATE;
            var tick = ProductionMath.catchUp(R, p, s, m, tenMinutes);
            assertEquals(expected, tick.made(), 1e-6, id);
            assertEquals(expected, s.stockpile, 1e-6, id);
            assertTrue(tick.made() < ProductionMath.perMinute(R, p, s, m) * 10, id + " makes less than online");
            assertTrue(tick.finds().isEmpty() && !tick.veinStruck(), id + " has no finds or veins while away");
        }
    }

    @Test void stopsAtTheFullMarkAndSaysItBecameFull() {
        var p = profession("miner");
        var s = station(p, 30);
        var m = new Mods();
        double cap = ProductionMath.cap(R, p, s, m);
        var tick = ProductionMath.catchUp(R, p, s, m, 7 * 24 * 3600);
        assertEquals(cap, s.stockpile, 1e-6);
        assertTrue(s.full);
        assertTrue(tick.becameFull());
        double ores = 0;
        for (double v : s.oreValue) ores += v;
        assertEquals(s.stockpile, ores, 1e-6, "the mine's ore split adds up to the stockpile");
        var again = ProductionMath.catchUp(R, p, s, m, 3600);
        assertEquals(0, again.made(), "a full station makes nothing more while away");
        assertFalse(again.becameFull());
        assertEquals(cap, s.stockpile, 1e-6);
    }

    @Test void onlineOverflowIsKeptButNotAddedTo() {
        var p = profession("miner");
        var s = station(p, 5);
        var m = new Mods();
        double cap = ProductionMath.cap(R, p, s, m);
        ProductionMath.advance(R, p, s, m, R.stockpileMinutes() * 60 * 1.5, new Random(1));
        double over = s.stockpile;
        assertTrue(over > cap);
        assertEquals(0, ProductionMath.catchUp(R, p, s, m, 3600).made());
        assertEquals(over, s.stockpile, 1e-6);
    }

    @Test void rushAndFrenzyRunOutWhileAway() {
        var p = profession("miner");
        var s = station(p, 5);
        s.rush = 1;
        s.frenzySeconds = 30;
        ProductionMath.catchUp(R, p, s, new Mods(), 3600);
        assertEquals(0, s.rush);
        assertEquals(0, s.frenzySeconds);
    }

    @Test void noTimeMeansNothingHappens() {
        var p = profession("miner");
        var s = station(p, 5);
        assertEquals(0, ProductionMath.catchUp(R, p, s, new Mods(), 0).made());
        assertEquals(0, ProductionMath.catchUp(R, p, s, new Mods(), -50).made());
        assertEquals(0, ProductionMath.catchUp(R, p, s, new Mods(), Double.NaN).made());
        assertEquals(0, s.stockpile);
    }

    private static ProductionStore.StationRow placedMine(int level) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = UUID.randomUUID();
        row.owner = com.hexvane.eterniamod.domain.Owner.player(UUID.randomUUID()).key();
        row.world = "housing";
        row.placed = true;
        row.progress.profession = "miner";
        row.progress.level = row.progress.peakLevel = level;
        return row;
    }

    @Test void ownerComingBackCatchesUpTheTimeAwayOnce() throws Exception {
        var store = new ProductionStore(new com.hexvane.eterniamod.persistence.InMemoryStore());
        store.save(placedMine(12));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            var s = runtime.stations().getFirst();
            long t = 1_765_000_000_000L;
            synchronized (s) {
                assertEquals(null, runtime.track(s, true, t, 0.25), "nothing is known about the time before the first run");
                assertEquals(t, s.row.progress.ranAt);
                s.dirty = false;
                assertEquals(null, runtime.track(s, false, t + 1_000, 0.25));
                assertTrue(s.dirty, "stopping is saved so a restart knows when it stopped");
                double perMinute = ProductionMath.perMinute(R, runtime.profession(s), s.row.progress, runtime.mods(s));
                var caught = runtime.track(s, true, t + 1_000 + 600_000, 0.25);
                assertEquals(perMinute / 60 * ProductionMath.OFFLINE_RATE * (600 - 0.25), caught.made(), 1e-6);
                assertEquals(caught.made(), s.row.progress.stockpile, 1e-6);
                assertEquals(null, runtime.track(s, true, t + 1_000 + 600_250, 0.25), "a station already running catches nothing up");
            }
        }
    }

    @Test void downtimeIsCaughtUpAfterARestartAndPackedTimeIsNot() throws Exception {
        var store = new ProductionStore(new com.hexvane.eterniamod.persistence.InMemoryStore());
        var row = placedMine(12);
        long t = 1_765_000_000_000L;
        try (var runtime = new ProductionRuntime(null, store, null)) {
            store.save(row);
        }
        try (var before = new ProductionRuntime(null, store, null)) {
            var s = before.stations().getFirst();
            synchronized (s) { before.track(s, true, t, 0.25); }
            before.markStopped(t + 1_000);
            assertEquals(t + 1_000, s.row.progress.ranAt);
            assertTrue(s.dirty);
            store.save(s.row);
        }
        try (var after = new ProductionRuntime(null, store, null)) {
            var s = after.stations().getFirst();
            assertEquals(t + 1_000, s.row.progress.ranAt, "the stop time survives the restart");
            synchronized (s) {
                var caught = after.track(s, true, t + 1_000 + 3_600_000, 0.25);
                assertTrue(caught.made() > 0, "an hour of downtime is caught up when the owner is next online");
            }
        }
        var packed = placedMine(12);
        packed.placed = false;
        packed.progress.ranAt = 0;
        var other = new ProductionStore(new com.hexvane.eterniamod.persistence.InMemoryStore());
        packed.placed = true;
        other.save(packed);
        try (var runtime = new ProductionRuntime(null, other, null)) {
            var s = runtime.stations().getFirst();
            synchronized (s) { assertEquals(null, runtime.track(s, true, t, 0.25), "a station with no known last run catches nothing up"); }
        }
    }

    @Test void lastRunTimeIsSavedAndRestored() {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.progress.ranAt = 1_765_000_000_000L;
        var loaded = ProductionStore.station(new TransactionalStore.Row(ProductionStore.STATIONS, row.id.toString(), 1, ProductionStore.fields(row)));
        assertEquals(1_765_000_000_000L, loaded.progress.ranAt);
        assertEquals(1_765_000_000_000L, row.progress.copy().ranAt);
        var old = new java.util.HashMap<>(ProductionStore.fields(row));
        old.remove("ranAt");
        assertEquals(0, ProductionStore.station(new TransactionalStore.Row(ProductionStore.STATIONS, row.id.toString(), 1, old)).progress.ranAt,
            "a station saved before this change has no known last run, so nothing is caught up");
    }
}
