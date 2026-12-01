package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ProductionConcurrencyTest {
    @Test void stalledWorldGetsOneRefreshAndDropsItAtShutdown() {
        var updates = new ProductionUpdates<String>();
        var queue = new ArrayDeque<Runnable>();
        var count = new AtomicInteger();
        var running = new AtomicBoolean(true);
        for (int i = 0; i < 1000; i++) updates.submit("housing", queue::add, running::get, count::incrementAndGet);
        assertEquals(1, queue.size());
        running.set(false);
        queue.remove().run();
        assertEquals(0, count.get());
        running.set(true);
        assertThrows(RejectedExecutionException.class, () -> updates.submit("housing",
            task -> { throw new RejectedExecutionException(); }, running::get, count::incrementAndGet));
        updates.submit("housing", Runnable::run, running::get, count::incrementAndGet);
        assertEquals(1, count.get());
    }

    @Test void personalVisitorsNeverQueueDatabaseWork() {
        var hud = new StationHudAccess();
        var owner = Owner.player(UUID.randomUUID());
        var plot = UUID.randomUUID();
        for (int i = 0; i < 1000; i++)
            assertFalse(hud.visible(new StationHudAccess.Visitor(owner, plot, UUID.randomUUID())));
        hud.refresh(null); // An empty refresh must not obtain a connection.
    }

    @Test void waitingForPostgresDoesNotBlockWorldReadsOrStationChanges() throws Exception {
        String url = System.getenv("ETERNIA_TEST_DATABASE_URL");
        assumeTrue(url != null && "true".equals(System.getenv("ETERNIA_TEST_DATABASE_ALLOW_WRITES")));
        var ds = new PGSimpleDataSource();
        ds.setUrl(url);
        ds.setUser(System.getenv("ETERNIA_TEST_DATABASE_USER"));
        ds.setPassword(System.getenv("ETERNIA_TEST_DATABASE_PASSWORD"));
        var db = new JdbcStore(ds);
        db.migrate();
        var services = new EterniaServices(db);
        var player = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(player, "StationTester");
        var guild = services.guilds().create(player, "Test" + player.toString().substring(0,8), player.toString());
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = UUID.randomUUID();
        row.owner = Owner.guild(guild.id()).key();
        var station = new ProductionRuntime.Station(row);
        station.dirty = true;
        var store = new ProductionStore(db);
        var hud = new StationHudAccess();
        var visitor = new StationHudAccess.Visitor(Owner.guild(guild.id()), row.plot, player);
        assertFalse(hud.visible(visitor));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var blocker = pool.submit(() -> db.transaction(tx -> {
                locked.countDown();
                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                catch (InterruptedException error) { throw new AssertionError(error); }
                return null;
            }));
            try {
                assertTrue(locked.await(5, TimeUnit.SECONDS));
                var refresh = pool.submit(() -> hud.refresh(services));
                var save = pool.submit(() -> store.saveDirty(station));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (station.dirty && System.nanoTime() < until) Thread.sleep(1);
                assertFalse(station.dirty);
                assertFalse(save.isDone());
                assertFalse(refresh.isDone());
                pool.submit(() -> {
                    assertFalse(hud.visible(visitor));
                    synchronized (station) { row.progress.level = 7; station.dirty = true; }
                }).get(2, TimeUnit.SECONDS);
                release.countDown();
                save.get(5, TimeUnit.SECONDS);
                refresh.get(5, TimeUnit.SECONDS);
                assertTrue(hud.visible(visitor));
                services.journal().prepare(UUID.randomUUID(), "MOVE", Owner.guild(guild.id()), row.plot.toString());
                assertFalse(services.batch(() -> com.hexvane.eterniamod.housing.HousingAccess.canManageStations(
                    services, Owner.guild(guild.id()), row.plot, player)));
                hud.refresh(services);
                assertFalse(hud.visible(visitor));
                store.saveDirty(station);
                assertEquals(7, new ProductionStore(db).stations().stream()
                    .filter(s -> s.id.equals(row.id)).findFirst().orElseThrow().progress.level);
            } finally { release.countDown(); }
            blocker.get(5, TimeUnit.SECONDS);
        }
    }
}
