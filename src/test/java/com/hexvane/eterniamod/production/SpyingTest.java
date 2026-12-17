package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Spying on other players' stations: the boost, the 3 a day and once a week limits, and the owner being told. */
class SpyingTest {
    private static ProductionStore.StationRow mine(UUID player, UUID plot) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = plot;
        row.owner = Owner.player(player).key();
        row.world = "housing";
        row.placed = true;
        row.progress.profession = "miner";
        row.progress.level = row.progress.peakLevel = 12;
        return row;
    }

    private static ProductionRuntime.Station of(ProductionRuntime runtime, UUID player) {
        return runtime.stations().stream().filter(s -> s.row.owner.equals(Owner.player(player).key())).findFirst().orElseThrow();
    }

    @Test void spyingBoostsTheSpyAndTellsTheOwner() throws Exception {
        UUID spy = UUID.randomUUID(), target = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(spy, UUID.randomUUID()));
        store.save(mine(target, UUID.randomUUID()));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            long t = System.currentTimeMillis();
            runtime.advance(Set.of(spy, target), Set.of(), t, 0.25, true);
            runtime.seen(target, "Brimble");
            var own = of(runtime, spy);
            double before = runtime.view(own).rate().perHour();
            assertEquals("Brimble", runtime.spyQuote(spy, of(runtime, target)).targetName());
            assertNull(runtime.spy(spy, "Prowl", of(runtime, target)));
            var rate = runtime.view(own).rate();
            assertEquals(1, rate.spies());
            assertEquals(before + rate.base() * 0.02, rate.perHour(), before * 1e-9, "+2% of the base on the spy's own station, added to its other bonuses");
            assertEquals(1.0, runtime.view(of(runtime, target)).rate().perHour() / before, 1e-9, "the owner loses nothing");
            assertEquals(List.of("Prowl"), runtime.takeVisitors(target));
            assertEquals(List.of(), runtime.takeVisitors(target), "told once");
        }
        // The boost and the limits survive a restart.
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertNotNull(runtime.spyQuote(spy, of(runtime, target)).refusal(), "still once a week");
            assertEquals(1, runtime.spyQuote(spy, of(runtime, target)).boosts());
        }
    }

    @Test void threeADayAndEachPlayerOnceAWeek() throws Exception {
        UUID spy = UUID.randomUUID();
        UUID[] targets = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(spy, UUID.randomUUID()));
        for (UUID target : targets) store.save(mine(target, UUID.randomUUID()));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertNull(runtime.spy(spy, "Prowl", of(runtime, targets[0])));
            assertNotNull(runtime.spy(spy, "Prowl", of(runtime, targets[0])), "two quick visits to one player count once");
            assertNull(runtime.spy(spy, "Prowl", of(runtime, targets[1])));
            assertNull(runtime.spy(spy, "Prowl", of(runtime, targets[2])));
            assertEquals("You have spied 3 times today. More tomorrow.", runtime.spy(spy, "Prowl", of(runtime, targets[3])));
            assertEquals(0, runtime.spyQuote(spy, of(runtime, targets[3])).left());
            assertEquals(3, runtime.spyQuote(spy, of(runtime, targets[3])).boosts());
            assertEquals(List.of("Prowl"), runtime.takeVisitors(targets[0]));
            assertEquals(List.of(), runtime.takeVisitors(targets[3]));
        }
    }

    @Test void ownerNamesAndWaitingSpiesSurviveAReload() {
        var memory = new InMemoryStore();
        var store = new ProductionStore(memory);
        UUID seen = UUID.randomUUID(), unseen = UUID.randomUUID();
        var o = new ProductionStore.OwnerRow();
        o.key = Owner.player(seen).key();
        o.name = "Brimble";
        o.visitors.addAll(List.of("Prowl", "Hexvane"));
        store.save(o);
        var other = new ProductionStore.OwnerRow();
        other.key = Owner.player(unseen).key();
        store.save(other);
        memory.transaction(tx -> tx.save("account", unseen.toString(), 0, java.util.Map.of("name", "Mossy")));
        var loaded = store.owners().stream().collect(java.util.stream.Collectors.toMap(r -> r.key, r -> r));
        assertEquals("Brimble", loaded.get(o.key).name);
        assertEquals(List.of("Prowl", "Hexvane"), loaded.get(o.key).visitors);
        assertEquals("Mossy", loaded.get(other.key).name, "an owner not yet seen online is named from their account");
        assertTrue(loaded.get(other.key).visitors.isEmpty());
    }

    @Test void noSpyingOnYourselfOrWithoutAStation() throws Exception {
        UUID spy = UUID.randomUUID(), target = UUID.randomUUID(), stranger = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(spy, UUID.randomUUID()));
        store.save(mine(target, UUID.randomUUID()));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertEquals("Only stations of other players can be spied on.", runtime.spy(spy, "Prowl", of(runtime, spy)));
            assertEquals("Place a station of your own first.", runtime.spy(stranger, "Someone", of(runtime, target)));
            assertTrue(runtime.takeVisitors(target).isEmpty());
        }
    }
}
