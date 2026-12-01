package com.hexvane.eterniamod.perf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A small in-memory record of slow mod work and database transactions, read by {@code /e admin perf}. Recording is a
 * few nanosecond reads and a bounded queue write, so it is safe from any thread and never touches storage.
 */
public final class PerfLog {
    /** How many recent entries of each kind are kept. */
    static final int KEEP = 400;

    /** One slow piece of mod work, such as a plot pack or a terraform. */
    public record Task(String name, long millis, long atMillis, String thread) {}

    /** One finished database transaction: time waiting for a connection, for the lock, and in all. */
    public record Transaction(String thread, long connectMillis, long lockMillis, long totalMillis, long atMillis, boolean failed) {
        /** True when it ran on a world or server tick thread, which freezes that world while it waits. */
        public boolean onTickThread() { return isTickThread(thread); }
    }

    private static final ArrayDeque<Task> TASKS = new ArrayDeque<>();
    private static final ArrayDeque<Transaction> TRANSACTIONS = new ArrayDeque<>();
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
    private static final AtomicLong TOTAL = new AtomicLong(), ON_TICK_THREAD = new AtomicLong(), SINCE = new AtomicLong(System.currentTimeMillis());

    /** Made on first use: the game's logger only starts inside the game, and storage (and so this class) runs in tests too. */
    private static final class Log { static final com.hypixel.hytale.logger.HytaleLogger LOG = com.hypixel.hytale.logger.HytaleLogger.forEnclosingClass(); }

    private PerfLog() {}

    /** Records a piece of mod work that took {@code millis}. */
    public static void task(String name, long millis) {
        var entry = new Task(name, millis, System.currentTimeMillis(), Thread.currentThread().getName());
        synchronized (TASKS) { TASKS.addLast(entry); while (TASKS.size() > KEEP) TASKS.removeFirst(); }
    }

    /** Marks a database transaction starting; pair with {@link #transactionEnded}. */
    public static void transactionStarted() { IN_FLIGHT.incrementAndGet(); }

    /** Records a finished database transaction. Times are in nanoseconds from {@link System#nanoTime()}. */
    public static void transactionEnded(long startNanos, long connectedNanos, long lockedNanos, boolean failed) {
        IN_FLIGHT.decrementAndGet();
        long end = System.nanoTime();
        long connect = connectedNanos > 0 ? (connectedNanos - startNanos) / 1_000_000 : (end - startNanos) / 1_000_000;
        long lock = lockedNanos > 0 && connectedNanos > 0 ? (lockedNanos - connectedNanos) / 1_000_000 : 0;
        var entry = new Transaction(Thread.currentThread().getName(), connect, lock, (end - startNanos) / 1_000_000, System.currentTimeMillis(), failed);
        TOTAL.incrementAndGet();
        if (entry.onTickThread()) ON_TICK_THREAD.incrementAndGet();
        synchronized (TRANSACTIONS) { TRANSACTIONS.addLast(entry); while (TRANSACTIONS.size() > KEEP) TRANSACTIONS.removeFirst(); }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, AtomicLong> TICK_CALLERS = new java.util.concurrent.ConcurrentHashMap<>();
    static final int CALLERS_KEPT = 40;

    /**
     * Called as a storage batch begins. On a world or tick thread it records which mod code asked, so
     * {@code /e perf db} can name it: the first two frames outside storage, domain services and this class. Costs a
     * stack walk only on those threads, where storage work should not happen at all.
     */
    public static void storageBatchStarted() {
        if (!isTickThread(Thread.currentThread().getName())) return;
        String site = StackWalker.getInstance().walk(frames -> frames
            .filter(f -> f.getClassName().startsWith("com.hexvane.eterniamod.") && !f.getClassName().startsWith("com.hexvane.eterniamod.persistence.")
                && !f.getClassName().startsWith("com.hexvane.eterniamod.domain.") && !f.getClassName().startsWith("com.hexvane.eterniamod.perf."))
            .limit(2).map(f -> f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1) + "." + f.getMethodName() + ":" + f.getLineNumber())
            .reduce((a, b) -> a + " <- " + b).orElse("unknown"));
        var count = TICK_CALLERS.get(site);
        if (count == null && TICK_CALLERS.size() >= CALLERS_KEPT) site = "other";
        if (TICK_CALLERS.computeIfAbsent(site, k -> new AtomicLong()).incrementAndGet() == 1) {
            // Measuring must never break the storage call it measures.
            try { Log.LOG.atWarning().log("Storage used on a world thread (%s): %s. That world waits for the database.", Thread.currentThread().getName(), site); }
            catch (RuntimeException | LinkageError unavailable) { /* no game logger here (tests); the count above still stands */ }
        }
    }

    /** Where storage was used from a world or tick thread, most often first. */
    public static List<java.util.Map.Entry<String, Long>> tickThreadCallers() {
        var out = new ArrayList<java.util.Map.Entry<String, Long>>();
        TICK_CALLERS.forEach((site, count) -> out.add(java.util.Map.entry(site, count.get())));
        out.sort(java.util.Map.Entry.<String, Long>comparingByValue().reversed());
        return out;
    }

    /** Recent tasks, slowest first, at most {@code limit}. */
    public static List<Task> slowestTasks(int limit) {
        List<Task> copy;
        synchronized (TASKS) { copy = new ArrayList<>(TASKS); }
        copy.sort(Comparator.comparingLong(Task::millis).reversed());
        return copy.subList(0, Math.min(limit, copy.size()));
    }

    /** Recent transactions, slowest first, at most {@code limit}. */
    public static List<Transaction> slowestTransactions(int limit) {
        List<Transaction> copy = transactions();
        copy.sort(Comparator.comparingLong(Transaction::totalMillis).reversed());
        return copy.subList(0, Math.min(limit, copy.size()));
    }

    /** Every kept transaction, oldest first. */
    public static List<Transaction> transactions() { synchronized (TRANSACTIONS) { return new ArrayList<>(TRANSACTIONS); } }

    public static int inFlight() { return IN_FLIGHT.get(); }
    public static long total() { return TOTAL.get(); }
    public static long onTickThreadTotal() { return ON_TICK_THREAD.get(); }
    public static long sinceMillis() { return SINCE.get(); }

    /** World threads are named after their world; the server's own tick thread too. */
    static boolean isTickThread(String thread) {
        if (thread == null) return false;
        String t = thread.toLowerCase(java.util.Locale.ROOT);
        return t.startsWith("worldthread") || t.contains("world thread") || t.equals("hytaleserver") || t.startsWith("serverthread");
    }

    /** Clears everything, for tests and {@code /e admin perf reset}. */
    public static void reset() {
        synchronized (TASKS) { TASKS.clear(); }
        synchronized (TRANSACTIONS) { TRANSACTIONS.clear(); }
        TICK_CALLERS.clear();
        TOTAL.set(0); ON_TICK_THREAD.set(0); SINCE.set(System.currentTimeMillis());
    }
}
