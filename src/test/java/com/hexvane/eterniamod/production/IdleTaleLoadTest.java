package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * The checks the Idle-Tale Lite plan asks for under load: slow storage with many players, two people collecting one
 * station at the same moment, and two spy visits landing together.
 */
class IdleTaleLoadTest {
    /** Storage that takes {@code delayMillis} for every transaction once switched on, and counts what it was asked. */
    private static final class SlowStore implements TransactionalStore {
        final InMemoryStore inner = new InMemoryStore();
        final AtomicBoolean slow = new AtomicBoolean();
        final AtomicInteger transactions = new AtomicInteger(), inFlight = new AtomicInteger(), mostAtOnce = new AtomicInteger();
        final long delayMillis;

        SlowStore(long delayMillis) { this.delayMillis = delayMillis; }

        @Override public <T> T transaction(Function<Transaction, T> work) {
            if (!slow.get()) return inner.transaction(work);
            transactions.incrementAndGet();
            mostAtOnce.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                Thread.sleep(delayMillis);
                return inner.transaction(work);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } finally { inFlight.decrementAndGet(); }
        }
    }

    private static ProductionStore.StationRow mine(String owner, UUID plot, double purse, double bucket) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = plot;
        row.owner = owner;
        row.world = "housing";
        row.placed = true;
        row.progress.profession = "miner";
        row.progress.level = row.progress.peakLevel = 12;
        row.progress.purse = purse;
        row.progress.bucket = bucket;
        row.progress.bankedAt = System.currentTimeMillis();
        return row;
    }

    private static ProductionStore.OwnerRow visited(String key) {
        var o = new ProductionStore.OwnerRow();
        o.key = key;
        o.lastVisitAt = System.currentTimeMillis();
        return o;
    }

    private record Saved(int level, long upgradeEndsAt, int queued, double purse, double bucket, double lifetime) {
        static Saved of(StationProgress p) { return new Saved(p.level, p.upgradeEndsAt, p.queuedLevels, p.purse, p.bucket, p.lifetime); }
    }

    @Test void slowStorageNeverHoldsUpPlayersAndEverythingSurvivesARestart() throws Exception {
        final int players = 20, rounds = 5;
        final long delay = 100;
        var slowStore = new SlowStore(delay);
        var store = new ProductionStore(slowStore);
        double price = ProductionMath.levelCost(ProductionRules.DEFAULT, 12);
        for (int i = 0; i < players; i++) {
            String owner = Owner.player(UUID.randomUUID()).key();
            store.save(visited(owner));
            store.save(mine(owner, UUID.randomUUID(), price * 10, 200));
        }
        var saved = new HashMap<UUID, Saved>();
        long slowest = 0;
        int actions = 0;
        var runtime = new ProductionRuntime(null, store, null);
        try {
            slowStore.slow.set(true);
            var stations = runtime.stations();
            assertEquals(players, stations.size());
            // What the world thread does when 20 players collect, press and buy levels at once, again and again.
            for (int round = 0; round < rounds; round++) {
                for (var s : stations) {
                    long start = System.nanoTime();
                    runtime.collect(s);
                    runtime.work(s);
                    runtime.upgrade(s, 1);
                    slowest = Math.max(slowest, System.nanoTime() - start);
                    actions += 3;
                }
            }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(slowest) < delay / 2,
                "no player action waits for storage (slowest " + TimeUnit.NANOSECONDS.toMillis(slowest) + " ms, storage takes " + delay + " ms)");
            int duringBurst = slowStore.transactions.get();
            assertTrue(duringBurst <= 2, "the burst itself made " + duringBurst + " storage calls; they belong on the worker");
            for (var s : stations) {
                synchronized (s) { assertTrue(s.progress().level > 12 || s.progress().queuedLevels > 0 || s.progress().upgradeEndsAt > 0); }
            }
        } finally {
            long closing = System.nanoTime();
            runtime.close();
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - closing) < 30, "shutdown drained in time");
        }
        for (var s : runtime.stations()) synchronized (s) { saved.put(s.id(), Saved.of(s.progress())); }

        int total = slowStore.transactions.get();
        // One station and one plot per player. Saves are coalesced, so each is written at most a couple of times however
        // many clicks queued it.
        assertTrue(total <= 4 * players + 4, actions + " actions made " + total + " storage calls; the queue must not grow per click");
        assertEquals(1, slowStore.mostAtOnce.get(), "one storage call at a time");

        slowStore.slow.set(false);
        var reloaded = new ProductionStore(slowStore).stations();
        assertEquals(players, reloaded.size());
        for (var row : reloaded) {
            var before = saved.get(row.id);
            assertNotNull(before);
            assertEquals(before, Saved.of(row.progress), "station " + row.id + " came back as it was at shutdown");
        }
    }

    @Test void twoGuildMembersCollectingTogetherPayTheBonusOnce() throws Exception {
        String guild = Owner.guild(UUID.randomUUID()).key();
        for (int attempt = 0; attempt < 50; attempt++) {
            var memory = new InMemoryStore();
            var store = new ProductionStore(memory);
            store.save(visited(guild));
            store.save(mine(guild, UUID.randomUUID(), 0, 500));
            try (var runtime = new ProductionRuntime(null, store, null);
                 var pool = Executors.newFixedThreadPool(2)) {
                var station = runtime.stations().getFirst();
                double purseBefore;
                synchronized (station) { purseBefore = station.progress().purse; }
                var gate = new CyclicBarrier(2);
                List<Future<ProductionRuntime.Collected>> hands = new ArrayList<>();
                for (int member = 0; member < 2; member++) hands.add(pool.submit(() -> { gate.await(); return runtime.collect(station); }));
                var results = new ArrayList<ProductionRuntime.Collected>();
                for (var hand : hands) results.add(hand.get(5, TimeUnit.SECONDS));
                long paid = results.stream().filter(r -> r != null).count();
                assertEquals(1, paid, "exactly one of the two collects pays");
                var haul = results.stream().filter(r -> r != null).findFirst().orElseThrow().haul();
                double gained, bucket;
                synchronized (station) { gained = station.progress().purse - purseBefore; bucket = station.progress().bucket; }
                assertTrue(bucket < 1, "the cart is empty afterwards");
                // The purse also gains the few milliseconds of earning banked by each collect.
                double slack = runtime.perHour(station) / 3600.0;
                assertEquals(haul.amount(), gained, slack, "the bonus is added once");
            }
        }
    }

    @Test void twoSpyVisitsLandingTogetherCountOnce() throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            UUID spy = UUID.randomUUID(), target = UUID.randomUUID();
            var store = new ProductionStore(new InMemoryStore());
            var spyPlot = UUID.randomUUID();
            store.save(mine(Owner.player(spy).key(), spyPlot, 0, 0));
            store.save(mine(Owner.player(target).key(), UUID.randomUUID(), 0, 0));
            try (var runtime = new ProductionRuntime(null, store, null);
                 var pool = Executors.newFixedThreadPool(2)) {
                var theirs = runtime.stations().stream().filter(s -> s.row.owner.equals(Owner.player(target).key())).findFirst().orElseThrow();
                var gate = new CyclicBarrier(2);
                var visits = new ArrayList<Future<String>>();
                for (int i = 0; i < 2; i++) visits.add(pool.submit(() -> { gate.await(); return runtime.spy(spy, "Prowl", theirs); }));
                int worked = 0;
                for (var visit : visits) if (visit.get(5, TimeUnit.SECONDS) == null) worked++;
                assertEquals(1, worked, "one visit spies, the other is refused");
                var plot = runtime.plot(spyPlot);
                synchronized (plot) {
                    assertEquals(1, plot.row.plot.spiesToday, "one spy used today");
                    assertEquals(1, plot.row.plot.spyBoosts.size(), "one boost");
                }
                assertEquals(1, runtime.spyQuote(spy, theirs).boosts());
                assertEquals(List.of("Prowl"), runtime.takeVisitors(target), "the owner is told once");
            }
        }
    }
}
