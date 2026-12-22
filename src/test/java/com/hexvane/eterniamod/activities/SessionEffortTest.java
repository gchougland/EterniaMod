package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.activities.SessionEffort.*;
import com.hexvane.eterniamod.domain.ActivitySourceService.Counted;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.SeasonService.ActivityKind;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import com.hypixel.hytale.protocol.MovementStates;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SessionEffortTest {
    private static final long SECOND = 1_000_000_000L;
    private final UUID player = UUID.randomUUID();
    private final SessionEffort effort = new SessionEffort();
    private long now = 5 * SECOND;
    private double x, yaw;

    private enum Doing { WALKING, LOOKING, NOTHING, PUSHED, RIDDEN }
    private List<Earned> live(int seconds, Doing doing, long blocksEach) {
        var out = new ArrayList<Earned>();
        for (int i = 0; i < seconds; i++) {
            now += SECOND;
            if (doing != Doing.NOTHING && doing != Doing.LOOKING) x += 2;
            if (doing == Doing.LOOKING || doing == Doing.RIDDEN) yaw += 0.2;
            out.addAll(effort.sample(player, now, new Pose(x, 0, 0, yaw, 0, doing == Doing.WALKING, doing == Doing.RIDDEN), blocksEach));
        }
        return out;
    }
    private static long total(List<Earned> all, ActivityKind kind) { return all.stream().filter(e -> e.kind() == kind).mapToLong(Earned::quantity).sum(); }

    @Test void walkingPaysWholeUnitsAtMostOnceAMinuteAndLosesNothing() {
        var paid = live(3600, Doing.WALKING, 7);
        assertTrue(paid.stream().allMatch(e -> e.quantity() % (e.kind() == ActivityKind.TRAVEL ? 100 : 10) == 0));
        assertTrue(paid.stream().filter(e -> e.kind() == ActivityKind.TRAVEL).count() <= 61);
        long before = total(paid, ActivityKind.TRAVEL);
        paid.addAll(effort.leave(player));
        assertTrue(total(paid, ActivityKind.TRAVEL) >= before);
        assertEquals(3600 * 7 / 100 * 100, total(paid, ActivityKind.TRAVEL));
        assertEquals(50, total(paid, ActivityKind.PLAYTIME)); // The first sample only starts the clock.
        paid.addAll(live(2, Doing.WALKING, 0));
        assertEquals(60, total(paid, ActivityKind.PLAYTIME) + total(effort.leave(player), ActivityKind.PLAYTIME));
    }
    @Test void beingStillPushedOrCarriedStopsTheClockAfterThreeMinutes() {
        for (var idle : List.of(Doing.NOTHING, Doing.PUSHED, Doing.RIDDEN)) {
            live(2, Doing.WALKING, 0);
            var paid = live(6 * 3600, idle, 0);
            assertTrue(total(paid, ActivityKind.PLAYTIME) <= 10, idle.toString());
        }
    }
    @Test void lookingAroundOrWorkingInPlaceKeepsTheClockRunning() {
        assertEquals(20, total(live(1202, Doing.LOOKING, 0), ActivityKind.PLAYTIME));
        long paid = 0;
        for (int i = 0; i < 20; i++) { effort.acted(player, now); paid += total(live(60, Doing.NOTHING, 0), ActivityKind.PLAYTIME); }
        assertEquals(20, paid);
    }
    @Test void remaindersSurviveARejoinButTimeAwayDoesNotCount() {
        assertTrue(live(400, Doing.WALKING, 0).isEmpty());
        live(1, Doing.WALKING, 60);
        assertTrue(effort.leave(player).isEmpty());
        now += 100_000 * SECOND;
        assertEquals(100, total(live(1, Doing.WALKING, 40), ActivityKind.TRAVEL));
        assertEquals(0, total(live(190, Doing.WALKING, 0), ActivityKind.PLAYTIME));
        assertEquals(10, total(live(15, Doing.WALKING, 0), ActivityKind.PLAYTIME));
    }
    @Test void creativeIsAPauseAndAStallIsNotPlayedTime() {
        live(300, Doing.WALKING, 0); effort.pause(player); now += 5 * SECOND;
        live(200, Doing.WALKING, 0); now += 3600 * SECOND;
        assertTrue(live(50, Doing.WALKING, 0).isEmpty());
        assertEquals(10, total(live(60, Doing.WALKING, 0), ActivityKind.PLAYTIME));
    }
    @Test void aRefusedEventIsKeptAndClosingPaysWholeUnitsOnly() {
        var first = live(1, Doing.WALKING, 250);
        assertEquals(200, total(first, ActivityKind.TRAVEL));
        first.forEach(effort::giveBack);
        assertTrue(live(30, Doing.WALKING, 0).isEmpty());
        assertEquals(200, total(effort.close(), ActivityKind.TRAVEL));
        assertTrue(live(5, Doing.WALKING, 500).isEmpty());
    }
    @Test void movementTheClientDoesNotStartIsNotThePlayersOwn() {
        var s = new MovementStates(); assertFalse(ActivityBootstrap.ownMovement(null));
        s.onGround = true; assertFalse(ActivityBootstrap.ownMovement(s));
        s.inFluid = s.swimming = s.horizontalIdle = true; assertFalse(ActivityBootstrap.ownMovement(s));
        s.horizontalIdle = false; assertTrue(ActivityBootstrap.ownMovement(s));
        s.swimming = false; s.falling = true; assertFalse(ActivityBootstrap.ownMovement(s));
        s.walking = true; assertTrue(ActivityBootstrap.ownMovement(s));
    }

    @Test void slowStorageNeverHoldsAPlayerAndClosingSavesEverything(@TempDir Path directory) throws Exception {
        try (var store = new LocalFileStore(directory.resolve("counted.data")); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var services = new EterniaServices(store);
            var players = new ArrayList<UUID>();
            for (int i = 0; i < 4; i++) { var id = UUID.randomUUID(); players.add(id); services.accounts().recordAuthenticatedLogin(id, "Player" + i); }
            var inbox = ActivityBootstrap.countedInbox(40);
            var entered = new CountDownLatch(1); var release = new CompletableFuture<Void>();
            var holding = threads.submit(() -> store.transaction(tx -> { entered.countDown(); release.orTimeout(20, TimeUnit.SECONDS).join(); return null; }));
            Future<Integer> writer;
            var taken = new java.util.concurrent.atomic.AtomicInteger();
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                var same = new Counted(players.getFirst(), ActivityKind.DISCOVER, "Cow", 1, players.getFirst() + ":Cow", Instant.now());
                assertTrue(inbox.offer(same)); assertTrue(inbox.offer(same)); taken.addAndGet(2);
                writer = threads.submit(() -> inbox.persistBatch(services, 64));
                var worlds = new ArrayList<Future<?>>();
                for (var id : players) worlds.add(threads.submit(() -> {
                    for (int i = 0; i < 25; i++)
                        if (inbox.offer(new Counted(id, ActivityKind.TRAVEL, "travel", 100, UUID.randomUUID().toString(), Instant.now()))) taken.incrementAndGet();
                }));
                for (var world : worlds) world.get(2, TimeUnit.SECONDS);
                assertFalse(writer.isDone());
                assertEquals(40, taken.get());
                assertEquals(62, inbox.takeOverflow());
            } finally { release.complete(null); holding.get(5, TimeUnit.SECONDS); }
            int saved = writer.get(5, TimeUnit.SECONDS);
            inbox.stopAccepting();
            assertFalse(inbox.offer(new Counted(players.getFirst(), ActivityKind.TAME, "Cow", 1, "late", Instant.now())));
            for (int batch; (batch = inbox.persistBatch(services, 8)) > 0; ) saved += batch;
            assertEquals(40, saved);
            // Forty accepted, one of them the same discovery twice: it is stored once.
            assertEquals(39, services.activitySources().drain(500));
            var restarted = new EterniaServices(store).activitySources();
            assertFalse(restarted.verifiedCount(new Counted(players.getFirst(), ActivityKind.DISCOVER, "Cow", 1, players.getFirst() + ":Cow", Instant.now())));
        }
    }

    @Test void oneDeathPaysEachPlayerOnce() {
        UUID world = UUID.randomUUID(), boss = UUID.randomUUID(), other = UUID.randomUUID();
        assertEquals(ActivityBootstrap.death(world, boss, player), ActivityBootstrap.death(world, boss, player));
        assertEquals(3, Set.of(ActivityBootstrap.death(world, boss, player), ActivityBootstrap.death(world, boss, other),
            ActivityBootstrap.death(world, UUID.randomUUID(), player)).size());
        assertTrue(ActivityBootstrap.death(world, boss, player).length() <= 200);
    }
}
