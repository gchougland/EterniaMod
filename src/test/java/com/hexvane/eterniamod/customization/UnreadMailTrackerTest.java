package com.hexvane.eterniamod.customization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Mailbox flags read who has unread mail from memory and reload slowly, once at a time, without failing noisily. */
class UnreadMailTrackerTest {
    final UUID ann = UUID.randomUUID(), bo = UUID.randomUUID();
    final AtomicLong now = new AtomicLong(1_000);
    /** A worker that holds jobs until the test runs them: a database that is as slow as we like. */
    final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    final Executor worker = queued::add;
    final AtomicInteger loads = new AtomicInteger();
    final List<String> health = new ArrayList<>();
    Supplier<Map<UUID, Set<String>>> store = Map::of;

    UnreadMailTracker tracker() {
        return new UnreadMailTracker(() -> { loads.incrementAndGet(); return store.get(); }, worker, now::get, new UnreadMailTracker.Health() {
            @Override public void failing(Throwable cause) { health.add("failing"); }
            @Override public void recovered(int failedAttempts) { health.add("recovered " + failedAttempts); }
        });
    }

    void runQueued() { while (!queued.isEmpty()) queued.poll().run(); }

    @Test void aSentLetterRaisesTheFlagWithoutAnyDatabaseRead() {
        var t = tracker();
        t.unread(ann, "a1");
        assertEquals(Boolean.TRUE, t.view().hasUnread(ann));
        assertNull(t.view().hasUnread(bo), "before the first reload nobody else is known, so no flag is lowered");
        assertEquals(0, loads.get());
    }

    @Test void readingTheLastUnreadLetterLowersTheFlag() {
        var t = tracker();
        t.tick(); runQueued();
        t.unread(ann, "a1"); t.unread(ann, "a2");
        t.read(ann, "a1");
        assertEquals(Boolean.TRUE, t.view().hasUnread(ann));
        t.read(ann, "a2");
        assertEquals(Boolean.FALSE, t.view().hasUnread(ann));
        assertEquals(1, loads.get());
    }

    @Test void onlyOneReloadIsInFlightHoweverOftenItTicks() {
        var t = tracker();
        for (int i = 0; i < 50; i++) { t.tick(); now.addAndGet(UnreadMailTracker.REFRESH_MILLIS); }
        assertEquals(1, queued.size());
        assertTrue(t.reloading());
        runQueued();
        assertEquals(1, loads.get());
        assertFalse(t.reloading());
    }

    @Test void reloadsAreSlowOnceSeeded() {
        var t = tracker();
        t.tick(); runQueued();
        now.addAndGet(UnreadMailTracker.REFRESH_MILLIS - 1);
        t.tick();
        assertTrue(queued.isEmpty());
        now.addAndGet(1);
        t.tick();
        assertEquals(1, queued.size());
    }

    @Test void aReloadFillsInMailWeWereNotToldAbout() {
        store = () -> Map.of(bo, Set.of("b1"));
        var t = tracker();
        t.tick(); runQueued();
        assertEquals(Boolean.TRUE, t.view().hasUnread(bo));
        assertEquals(Boolean.FALSE, t.view().hasUnread(ann));
    }

    @Test void aFailedReloadKeepsTheLastStateAndBacksOff() {
        store = () -> Map.of(ann, Set.of("a1"));
        var t = tracker();
        t.tick(); runQueued();
        store = () -> { throw new IllegalStateException("every connection is busy"); };
        List<Long> delays = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            now.set(t.nextReloadAt());
            t.tick(); runQueued();
            delays.add(t.nextReloadAt() - now.get());
            assertEquals(Boolean.TRUE, t.view().hasUnread(ann), "a failure keeps what we knew");
        }
        assertEquals(List.of(10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L, 300_000L), delays);
        assertEquals(List.of("failing"), health, "one warning when failures start, not one per attempt");

        store = () -> Map.of();
        now.set(t.nextReloadAt());
        t.tick(); runQueued();
        assertEquals(Boolean.FALSE, t.view().hasUnread(ann));
        assertEquals(List.of("failing", "recovered 8"), health);
        assertEquals(UnreadMailTracker.REFRESH_MILLIS, t.nextReloadAt() - now.get(), "success resets the backoff");
    }

    @Test void aFailedFirstReloadNeverLowersAFlag() {
        store = () -> { throw new IllegalStateException("busy"); };
        var t = tracker();
        t.tick(); runQueued();
        assertNull(t.view().hasUnread(ann));
    }

    @Test void lettersSentOrReadDuringAReloadSurviveIt() {
        var t = tracker();
        t.unread(bo, "b1");
        // The reload reads the mail before Ann's letter is sent and before Bo reads his, then lands afterwards.
        Map<UUID, Set<String>> before = new HashMap<>(Map.of(bo, Set.of("b1")));
        store = () -> before;
        t.tick();
        t.unread(ann, "a1");
        t.read(bo, "b1");
        runQueued();
        assertEquals(Boolean.TRUE, t.view().hasUnread(ann), "a stale reload must not lower a new letter's flag");
        assertEquals(Boolean.FALSE, t.view().hasUnread(bo), "a stale reload must not raise a read letter's flag");
    }

    @Test void changesAlreadySeenByTheReloadAreNotDoubled() {
        var t = tracker();
        store = () -> Map.of();
        t.tick();
        t.unread(ann, "a1");
        t.read(ann, "a1");
        runQueued();
        assertEquals(Boolean.FALSE, t.view().hasUnread(ann));
    }

    @Test void closingDuringAReloadAppliesNothing() {
        store = () -> Map.of(ann, Set.of("a1"));
        var t = tracker();
        t.tick();
        t.close();
        runQueued();
        assertNull(t.view().hasUnread(ann));
        t.unread(bo, "b1");
        t.tick();
        assertTrue(queued.isEmpty());
        assertTrue(health.isEmpty());
    }

    @Test void aSlowDatabaseNeverBlocksThePassOrTheMailService() throws Exception {
        var parked = new java.util.concurrent.CountDownLatch(1);
        var started = new java.util.concurrent.CountDownLatch(1);
        var thread = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var t = new UnreadMailTracker(() -> {
                loads.incrementAndGet(); started.countDown();
                try { parked.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return Map.of(bo, Set.of("b1"));
            }, thread, now::get, new UnreadMailTracker.Health() {
                @Override public void failing(Throwable cause) {}
                @Override public void recovered(int failedAttempts) {}
            });
            t.tick();
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            // While the reload is stuck waiting on the database, every other caller carries on at once.
            var others = java.util.concurrent.CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 100; i++) { t.tick(); t.unread(ann, "a" + i); t.view(); now.addAndGet(UnreadMailTracker.REFRESH_MILLIS); }
                for (int i = 0; i < 99; i++) t.read(ann, "a" + i);
            });
            others.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(Boolean.TRUE, t.view().hasUnread(ann));
            parked.countDown();
            thread.shutdown();
            assertTrue(thread.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, loads.get(), "one reload in flight however many passes ran");
            assertEquals(Boolean.TRUE, t.view().hasUnread(ann), "Ann still has letter a99");
            assertEquals(Boolean.TRUE, t.view().hasUnread(bo));
        } finally { parked.countDown(); thread.shutdownNow(); }
    }

    @Test void anErrorInTheLoaderStillAllowsALaterReload() {
        store = () -> { throw new StackOverflowError(); };
        var t = tracker();
        t.tick(); runQueued();
        assertFalse(t.reloading());
        store = Map::of;
        now.set(t.nextReloadAt());
        t.tick(); runQueued();
        assertEquals(Boolean.FALSE, t.view().hasUnread(ann));
    }

    @Test void aWorkerThatIsShuttingDownDoesNotWedgeTheTracker() {
        var t = new UnreadMailTracker(Map::of, job -> { throw new RejectedExecutionException(); }, now::get, new UnreadMailTracker.Health() {
            @Override public void failing(Throwable cause) {}
            @Override public void recovered(int failedAttempts) {}
        });
        t.tick();
        assertFalse(t.reloading());
    }
}
