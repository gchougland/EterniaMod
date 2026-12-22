package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.persistence.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ProductionConcurrencyTest {
    @Test void queuedMenusDoNotFollowPlayersBetweenWorldsOrOutliveShutdown() {
        var menus = new ProductionMenus();
        var queue = new ArrayDeque<Runnable>();
        var sent = new ArrayList<String>();
        var player = UUID.randomUUID();
        var stillHere = new AtomicBoolean(true);
        Object journal = new Object(), station = new Object();
        menus.register(player, journal, queue::add, stillHere::get, () -> sent.add("journal"));
        menus.tick();
        menus.tick();
        assertEquals(1, queue.size());
        stillHere.set(false);
        queue.remove().run();
        stillHere.set(true);
        menus.tick();
        assertTrue(queue.isEmpty());
        menus.register(player, journal, queue::add, stillHere::get, () -> sent.add("journal"));
        menus.tick();
        menus.register(player, station, queue::add, stillHere::get, () -> sent.add("station"));
        menus.dismiss(player, journal);
        menus.tick();
        queue.remove().run();
        queue.remove().run();
        assertEquals(List.of("station"), sent);
        menus.tick();
        menus.close();
        queue.remove().run();
        menus.register(player, journal, queue::add, stillHere::get, () -> sent.add("late"));
        menus.tick();
        assertTrue(queue.isEmpty());
        assertEquals(List.of("station"), sent);
    }

    @Test void movedAndPackedStationsLeaveTheOldPlotTracker() {
        var plots = new PlotStations();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var mine = new ProductionRuntime.Station(new ProductionStore.StationRow());
        var farm = new ProductionRuntime.Station(new ProductionStore.StationRow());
        plots.assign(mine, first);
        plots.assign(farm, first);
        var previous = plots.stationsOf(first);
        plots.assign(mine, second);
        plots.assign(mine, second);
        assertEquals(List.of(mine, farm), previous);
        assertEquals(List.of(farm), plots.stationsOf(first));
        assertEquals(List.of(mine), plots.stationsOf(second));
        plots.assign(mine, null);
        assertTrue(plots.stationsOf(second).isEmpty());
    }

    @Test void visualsAndJournalReuseOnlyTheRequestedStationsAcrossMovesAndPacks() {
        var index = new PlotStations();
        UUID plot = UUID.randomUUID();
        var local = new ProductionRuntime.Station(new ProductionStore.StationRow());
        local.row.world="housingA"; local.row.owner="alice"; index.assign(local,plot);
        var alice = index.forOwner("alice");
        var housingA = index.inWorld("housingA");
        for (int i=0;i<1000;i++) {
            var other = new ProductionRuntime.Station(new ProductionStore.StationRow());
            other.row.world="housingB"; other.row.owner="bob"; index.assign(other,UUID.randomUUID());
        }
        assertEquals(List.of(local), housingA);
        assertSame(housingA,index.inWorld("housingA"));
        assertSame(alice,index.forOwner("alice"));
        assertEquals(1000,index.inWorld("housingB").size());
        local.row.world="housingB"; local.row.owner="guild"; index.assign(local,plot);
        assertTrue(index.inWorld("housingA").isEmpty());
        assertTrue(index.forOwner("alice").isEmpty());
        assertEquals(List.of(local),index.forOwner("guild"));
        assertEquals(1001,index.inWorld("housingB").size());
        assertEquals(List.of(local),housingA);
        index.assign(local,null);
        assertTrue(index.forOwner("guild").isEmpty());
        assertEquals(1000,index.inWorld("housingB").size());
    }

    @Test void plotTrackerRestoresOnlyPlacedStationsAndClearsAResetOwner() throws Exception {
        var store = new ProductionStore(new InMemoryStore());
        UUID owner = UUID.randomUUID(), plot = UUID.randomUUID();
        for (boolean placed : List.of(true, false)) {
            var row = new ProductionStore.StationRow();
            row.id = UUID.randomUUID();
            row.plot = plot;
            row.owner = Owner.player(owner).key();
            row.world = "housing";
            row.placed = placed;
            store.save(row);
        }
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertEquals(1, runtime.stationsOf(plot).size());
            assertTrue(runtime.stationsOf(plot).getFirst().row.placed);
            assertEquals(runtime.stationsOf(plot),runtime.stationsInWorld("housing"));
            assertEquals(runtime.stationsOf(plot),runtime.stationsForOwner(Owner.player(owner).key()));
            runtime.forgetPlayer(owner, Set.of(plot)).get(5, TimeUnit.SECONDS);
            assertTrue(runtime.stationsOf(plot).isEmpty());
            assertTrue(runtime.stationsInWorld("housing").isEmpty());
            assertTrue(runtime.stationsForOwner(Owner.player(owner).key()).isEmpty());
        }
    }

    @Test void interactionsFollowStationBoundsThroughMovesAndPacking() {
        var locations = new StationLocations();
        var layout = new Professions(getClass().getClassLoader()).get("farmer").layout();
        var station = new ProductionRuntime.Station(new ProductionStore.StationRow());
        station.row.world = "housing";
        station.x = -32;
        station.y = 10;
        station.z = 32;
        locations.place(station, layout);
        for (int dx : new int[] {-layout.radius(), layout.radius()}) {
            for (int dz : new int[] {-layout.radius(), layout.radius()}) {
                assertSame(station, locations.at("housing", -32 + dx, 10 - layout.depth() - 2, 32 + dz));
                assertSame(station, locations.at("housing", -32 + dx, 10 + layout.height(), 32 + dz));
            }
        }
        assertNull(locations.at("housing", -32 + layout.radius() + 1, 10, 32));
        assertNull(locations.at("housing", -32, 10 + layout.height() + 1, 32));
        station.row.world = "another";
        station.x = 80;
        locations.place(station, layout);
        assertNull(locations.at("housing", -32, 10, 32));
        assertSame(station, locations.at("another", 80, 10, 32));
        locations.remove(station);
        assertNull(locations.at("another", 80, 10, 32));
    }

    @Test void milestoneUpgradeLeavesStationAvailableWhileItWaitsForThePlot() throws Exception {
        var store = new ProductionStore(new InMemoryStore());
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = UUID.randomUUID();
        row.owner = Owner.player(UUID.randomUUID()).key();
        row.placed = true;
        int milestone = ProductionRules.DEFAULT.milestones()[0];
        row.progress.level = row.progress.peakLevel = milestone - 1;
        row.progress.purse = ProductionMath.levelCost(ProductionRules.DEFAULT, row.progress.level);
        store.save(row);

        try (var runtime = new ProductionRuntime(null, store, null)) {
            var station = runtime.stations().getFirst();
            var plot = runtime.plot(row.plot);
            var upgrade = new FutureTask<>(() -> runtime.upgrade(station, 1));
            var buyer = Thread.ofPlatform().daemon().unstarted(upgrade);
            var threads = java.lang.management.ManagementFactory.getThreadMXBean();
            synchronized (plot) {
                buyer.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (true) {
                    var info = threads.getThreadInfo(buyer.threadId());
                    if (info != null && info.getThreadState() == Thread.State.BLOCKED
                            && info.getLockOwnerId() == Thread.currentThread().threadId()) break;
                    assertTrue(buyer.isAlive() && System.nanoTime() < deadline, "Upgrade did not wait for the plot");
                    Thread.sleep(1);
                }
                // If the buyer still owns the station, a collector holding the plot would deadlock here.
                var reader = new FutureTask<>(() -> { synchronized (station) { return station.progress().level; } });
                Thread.ofPlatform().daemon().start(reader);
                assertEquals(milestone - 1, reader.get(2, TimeUnit.SECONDS));
            }
            // The level is paid for and starts building; the milestone is crossed when the build finishes.
            assertArrayEquals(new int[] {1, 0}, upgrade.get(5, TimeUnit.SECONDS));
            assertEquals(3, plot.plot().orders.size());
        }
        assertEquals(milestone - 1, store.stations().getFirst().progress.level);
        assertTrue(store.stations().getFirst().progress.upgradeEndsAt > 0);
        assertEquals(3, store.plots().getFirst().plot.orders.size());
    }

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

    @Test void guildTrackerRefreshSeesHousingLocksWithoutOpeningStorage() {
        var offline = new AtomicBoolean();
        var memory = new InMemoryStore();
        var services = new EterniaServices(new TransactionalStore() {
            public <T> T transaction(java.util.function.Function<Transaction, T> work) {
                assertFalse(offline.get(), "The production tracker opened storage");
                return memory.transaction(work);
            }
        });
        var player = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(player, "StationTester");
        var guild = services.guilds().create(player, "Station Guild", "tracker-regression");
        var visitor = new StationHudAccess.Visitor(Owner.guild(guild.id()), UUID.randomUUID(), player);
        var hud = new StationHudAccess();
        offline.set(true);
        assertFalse(hud.visible(visitor));
        hud.refresh(services);
        assertTrue(hud.visible(visitor));
        offline.set(false);
        services.journal().prepare(UUID.randomUUID(), "MOVE", visitor.owner(), visitor.plot().toString());
        offline.set(true);
        hud.refresh(services);
        assertFalse(hud.visible(visitor));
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
                refresh.get(2, TimeUnit.SECONDS);
                pool.submit(() -> {
                    assertTrue(hud.visible(visitor));
                    assertTrue(HousingAccess.canUseStationNow(services, visitor.owner(), visitor.plot(), player, GuildService.BOOST_STATIONS));
                    synchronized (station) { row.progress.level = 7; station.dirty = true; }
                }).get(2, TimeUnit.SECONDS);
                release.countDown();
                save.get(5, TimeUnit.SECONDS);
                refresh.get(5, TimeUnit.SECONDS);
                assertTrue(hud.visible(visitor));
                services.journal().prepare(UUID.randomUUID(), "MOVE", Owner.guild(guild.id()), row.plot.toString());
                assertFalse(HousingAccess.canUseStationNow(services, visitor.owner(), visitor.plot(), player, GuildService.BOOST_STATIONS));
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
