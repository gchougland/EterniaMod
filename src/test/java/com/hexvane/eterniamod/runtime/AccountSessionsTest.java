package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.domain.AccountService.Account;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AccountSessionsTest {
    @Test void busyStorageKeepsDepartureAndReconnectInOrderAndDrainsAtShutdown() throws Exception {
        UUID first = UUID.randomUUID(), other = UUID.randomUUID();
        var departed = Instant.parse("2026-12-01T20:00:00Z");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var departures = new ConcurrentHashMap<UUID, Instant>();
        var writes = new AtomicInteger();
        var sessions = new AccountSessions((id, name) -> {
            if (id.equals(other)) {
                entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
            }
            return new Account(id, name, departed, departures.get(id), false);
        }, (id, time) -> { departures.put(id, time); writes.incrementAndGet(); },
            (id, failure) -> fail(failure), Clock.fixed(departed, ZoneOffset.UTC));
        try (sessions) {
            Object old = new Object(), fresh = new Object();
            sessions.connect(first, "Mira", old).get(2, TimeUnit.SECONDS);
            sessions.connect(other, "Rowan", new Object());
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                sessions.disconnect(first, old);
                var rejoin = sessions.connect(first, "Mira", fresh);
                sessions.disconnect(first, old);
                assertFalse(rejoin.isDone());
                assertEquals(0, writes.get());
                for (int i = 2; i < AccountSessions.MAX_BACKLOG; i++)
                    sessions.connect(UUID.randomUUID(), "Tester", new Object());
                assertTrue(sessions.connect(UUID.randomUUID(), "Overflow", new Object()).isCompletedExceptionally());
                release.countDown();
                assertEquals(departed, rejoin.get(2, TimeUnit.SECONDS).lastDisconnect());
            } finally { release.countDown(); }
        }
        assertEquals(AccountSessions.MAX_BACKLOG + 1, writes.get());
    }

    @Test void failedDepartureIsRetriedBeforeTheNextSessionStarts() {
        var attempts = new AtomicInteger();
        var failures = new AtomicInteger();
        var times = new HashMap<UUID, Instant>();
        Instant now = Instant.parse("2026-12-01T23:00:00Z");
        try (var sessions = new AccountSessions((id, name) -> new Account(id, name, now, times.get(id), false),
                (id, at) -> {
                    if (attempts.incrementAndGet() == 1) throw new IllegalStateException("Store unavailable");
                    times.put(id, at);
                }, (id, failure) -> failures.incrementAndGet(), Clock.fixed(now, ZoneOffset.UTC))) {
            UUID id = UUID.randomUUID();
            Object connection = new Object();
            sessions.connect(id, "Mira", connection).join();
            sessions.disconnect(id, connection);
            assertEquals(now, sessions.connect(id, "Mira", new Object()).join().lastDisconnect());
            assertEquals(1, failures.get());
        }
    }
}
