package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.domain.AccountService.Account;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/** One ordered storage worker. At most one departure per admitted session can be added
 * beyond the login backlog. Existing players can always disconnect when storage is busy. */
final class AccountSessions implements AutoCloseable {
    static final int MAX_BACKLOG = 64;
    private record Session(Object connection, CompletableFuture<Account> account) {}
    private final Map<UUID, Session> online = new HashMap<>();
    // Only the storage worker touches failed writes. Retry before opening that account again.
    private final Map<UUID, Instant> unsaved = new HashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("eternia-account-sessions").factory());
    private final BiFunction<UUID, String, Account> welcome;
    private final BiConsumer<UUID, Instant> depart;
    private final BiConsumer<UUID, RuntimeException> failed;
    private final Clock clock;

    AccountSessions(BiFunction<UUID, String, Account> welcome, BiConsumer<UUID, Instant> depart,
                    BiConsumer<UUID, RuntimeException> failed, Clock clock) {
        this.welcome = welcome;
        this.depart = depart;
        this.failed = failed;
        this.clock = clock;
    }

    synchronized CompletableFuture<Account> connect(UUID id, String name, Object connection) {
        var previous = online.get(id);
        if (previous != null && previous.connection == connection) return previous.account;
        if (worker.isShutdown() || worker.getQueue().size() >= MAX_BACKLOG)
            return CompletableFuture.failedFuture(new RejectedExecutionException("Account storage is busy"));
        if (previous != null) queueDeparture(id, previous);
        var account = CompletableFuture.supplyAsync(() -> {
            if (unsaved.containsKey(id)) saveDeparture(id, unsaved.get(id));
            return welcome.apply(id, name);
        }, worker);
        online.put(id, new Session(connection, account));
        return account;
    }

    synchronized void disconnect(UUID id, Object connection) {
        var session = online.get(id);
        if (session == null || session.connection != connection) return;
        online.remove(id);
        queueDeparture(id, session);
    }

    private void queueDeparture(UUID id, Session session) {
        Instant departed = clock.instant();
        worker.execute(() -> {
            if (session.account.isCompletedExceptionally()) return;
            try { saveDeparture(id, departed); }
            catch (RuntimeException failure) { failed.accept(id, failure); }
        });
    }

    private void saveDeparture(UUID id, Instant departed) {
        unsaved.put(id, departed);
        depart.accept(id, departed);
        unsaved.remove(id);
    }

    @Override public void close() {
        synchronized (this) {
            if (worker.isShutdown()) return;
            online.forEach(this::queueDeparture);
            online.clear();
            worker.execute(() -> Map.copyOf(unsaved).forEach((id, departed) -> {
                try { saveDeparture(id, departed); }
                catch (RuntimeException failure) { failed.accept(id, failure); }
            }));
            worker.shutdown();
        }
        try {
            if (!worker.awaitTermination(30, TimeUnit.SECONDS))
                throw new IllegalStateException("Account writes are still pending after 30 seconds");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while draining account writes", interrupted);
        }
    }
}
