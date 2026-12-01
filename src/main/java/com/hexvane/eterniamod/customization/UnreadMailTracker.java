package com.hexvane.eterniamod.customization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Who has unread mail, kept in memory so mailbox flags never wait on the database.
 * <p>
 * Each letter sent or read is applied as it commits. A slow full reload is the backstop for anything that changed mail
 * without telling us (a player reset, an admin tool). At most one reload is in flight; while one runs, letters sent or
 * read are journalled and replayed over its result, so a reload that read the mail before a send cannot lower that flag.
 * A failed reload keeps the last known state and tries again later with a growing delay. Until the first reload lands,
 * only letters known to be unread raise a flag and nothing is lowered.
 * <p>
 * Free of game types so it can be tested with a fake loader; the caller owns the worker and the clock.
 */
final class UnreadMailTracker implements AutoCloseable {
    static final long REFRESH_MILLIS = 120_000;
    static final long FIRST_RETRY_MILLIS = 10_000;
    static final long MAX_RETRY_MILLIS = 300_000;

    /** Told once when reloads start failing and once when one succeeds again. */
    interface Health {
        void failing(Throwable cause);
        void recovered(int failedAttempts);
    }

    /** One pass's view: who has unread letters, and whether that list is complete. */
    record View(Set<UUID> unread, boolean complete) {
        View { unread = Set.copyOf(unread); }
        /** True or false when known, null when nobody can say yet (do not lower a flag on null). */
        Boolean hasUnread(UUID owner) {
            if (unread.contains(owner)) return Boolean.TRUE;
            return complete ? Boolean.FALSE : null;
        }
    }

    private record Change(UUID recipient, String letter, boolean unread) {}

    private final Supplier<Map<UUID, Set<String>>> loader;
    private final Executor worker;
    private final LongSupplier clock;
    private final Health health;

    private final Map<UUID, Set<String>> letters = new HashMap<>();
    private boolean complete;
    private List<Change> journal;
    private boolean inFlight;
    private long nextReloadAt;
    private int failures;
    private boolean closed;

    UnreadMailTracker(Supplier<Map<UUID, Set<String>>> loader, Executor worker, LongSupplier clock, Health health) {
        this.loader = loader;
        this.worker = worker;
        this.clock = clock;
        this.health = health;
        this.nextReloadAt = clock.getAsLong();
    }

    synchronized void unread(UUID recipient, String letter) { apply(new Change(recipient, letter, true)); }

    synchronized void read(UUID recipient, String letter) { apply(new Change(recipient, letter, false)); }

    private void apply(Change change) {
        if (closed) return;
        change(letters, change);
        if (journal != null) journal.add(change);
    }

    private static void change(Map<UUID, Set<String>> into, Change change) {
        if (change.unread()) into.computeIfAbsent(change.recipient(), k -> new HashSet<>()).add(change.letter());
        else {
            Set<String> open = into.get(change.recipient());
            if (open != null && open.remove(change.letter()) && open.isEmpty()) into.remove(change.recipient());
        }
    }

    synchronized View view() {
        return new View(letters.keySet(), complete);
    }

    /** Starts a reload on the worker when one is due and none is running. Cheap; call it as often as you like. */
    void tick() {
        synchronized (this) {
            if (closed || inFlight || clock.getAsLong() < nextReloadAt) return;
            inFlight = true;
            journal = new ArrayList<>();
        }
        try {
            worker.execute(this::reload);
        } catch (RejectedExecutionException shuttingDown) {
            synchronized (this) { inFlight = false; journal = null; }
        }
    }

    private void reload() {
        Map<UUID, Set<String>> loaded;
        try {
            loaded = loader.get();
        } catch (RuntimeException | Error failure) {
            boolean first;
            synchronized (this) {
                inFlight = false;
                journal = null;
                if (closed) return;
                failures++;
                first = failures == 1;
                nextReloadAt = clock.getAsLong() + retryDelay(failures);
            }
            if (first) health.failing(failure);
            return;
        }
        int recoveredFrom;
        synchronized (this) {
            inFlight = false;
            if (closed) { journal = null; return; }
            Map<UUID, Set<String>> next = new HashMap<>();
            loaded.forEach((recipient, open) -> { if (!open.isEmpty()) next.put(recipient, new HashSet<>(open)); });
            for (Change change : journal) change(next, change);
            journal = null;
            letters.clear();
            letters.putAll(next);
            complete = true;
            recoveredFrom = failures;
            failures = 0;
            nextReloadAt = clock.getAsLong() + REFRESH_MILLIS;
        }
        if (recoveredFrom > 0) health.recovered(recoveredFrom);
    }

    static long retryDelay(int failures) {
        long delay = FIRST_RETRY_MILLIS;
        for (int i = 1; i < failures && delay < MAX_RETRY_MILLIS; i++) delay *= 2;
        return Math.min(delay, MAX_RETRY_MILLIS);
    }

    synchronized boolean reloading() { return inFlight; }

    synchronized long nextReloadAt() { return nextReloadAt; }

    @Override
    public synchronized void close() { closed = true; journal = null; }
}
