package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The runtime's step for one owner with two stations: leaving, a build finishing while away, the 3 day stop, coming back. */
class AwayAndBackTest {
    private static final long HOUR = IdleMath.HOUR, DAY = IdleMath.DAY;

    private static ProductionStore.StationRow mine(String owner, UUID plot, int level, double purse) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = plot;
        row.owner = owner;
        row.world = "housing";
        row.placed = true;
        row.progress.profession = "miner";
        row.progress.level = row.progress.peakLevel = level;
        row.progress.purse = purse;
        return row;
    }

    @Test void awaySummaryCoversTheWholeAbsenceAndTheBuildThatFinished() throws Exception {
        UUID player = UUID.randomUUID(), plot = UUID.randomUUID();
        String owner = Owner.player(player).key();
        var store = new ProductionStore(new InMemoryStore());
        double price = ProductionMath.levelCost(ProductionRules.DEFAULT, 12);
        store.save(mine(owner, plot, 12, price));
        store.save(mine(owner, plot, 12, 0));
        UUID builderId;
        int builtLevel;
        try (var runtime = new ProductionRuntime(null, store, null)) {
            var stations = runtime.stations();
            var builder = stations.get(0).row.progress.purse > 0 ? stations.get(0) : stations.get(1);
            var other = builder == stations.get(0) ? stations.get(1) : stations.get(0);
            long t = System.currentTimeMillis() + 1_000;

            runtime.advance(Set.of(player), Set.of(), t, 0.25, true);
            assertEquals(1, runtime.upgrade(builder, 1)[0], "the level is paid for and starts building");
            int startLevel = builder.row.progress.level;

            runtime.advance(Set.of(), Set.of(), t + 1_000, 0.25, true);
            double before = other.row.progress.lifetime;
            for (long at = t + HOUR; at <= t + 5 * HOUR; at += HOUR) runtime.advance(Set.of(), Set.of(), at, 0.25, true);
            assertEquals(startLevel + 1, builder.row.progress.level, "the build finished while the owner was away");

            var back = runtime.advance(Set.of(player), Set.of(), t + 6 * HOUR, 0.25, false);
            var summary = back.get(owner);
            assertNotNull(summary, "coming back reports what the stations made");
            assertEquals(2, summary.stations);
            assertEquals(1, summary.levels);
            double otherMade = other.row.progress.lifetime - before;
            assertEquals(runtime.perHour(other) * (6 * HOUR - 1_000) / HOUR, otherMade, otherMade * 1e-9, "away pays the plain average rate");
            assertTrue(summary.made > 1.9 * otherMade, "the summary covers both stations for the whole absence, not the last second");
            synchronized (runtime.owner(owner)) { assertEquals(t + 6 * HOUR, runtime.owner(owner).lastVisitAt); }
            builderId = builder.id();
            builtLevel = builder.row.progress.level;
        }
        // Shutdown saves every station, so the level that finished in the background survives a restart.
        assertEquals(builtLevel, store.stations().stream().filter(row -> row.id.equals(builderId)).findFirst().orElseThrow().progress.level);
    }

    @Test void bothStationsStopThreeDaysAfterTheLastVisit() throws Exception {
        UUID player = UUID.randomUUID(), plot = UUID.randomUUID();
        String owner = Owner.player(player).key();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(owner, plot, 12, 0));
        store.save(mine(owner, plot, 12, 0));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            long t = System.currentTimeMillis() + 120_000;
            runtime.advance(Set.of(player), Set.of(), t, 0.25, true);
            runtime.advance(Set.of(), Set.of(), t + 1_000, 0.25, true);
            double[] before = runtime.stations().stream().mapToDouble(s -> s.row.progress.lifetime).toArray();
            runtime.advance(Set.of(), Set.of(), t + 5 * DAY, 0.25, true);
            runtime.advance(Set.of(player), Set.of(), t + 5 * DAY + 1_000, 0.25, false);
            for (int i = 0; i < 2; i++) {
                var s = runtime.stations().get(i);
                double expected = runtime.perHour(s) * (3 * DAY - 1_000) / HOUR;
                assertEquals(expected, s.row.progress.lifetime - before[i], expected * 1e-9,
                    "station " + i + " earns until three days after the visit, and not past it");
            }
        }
    }
}
