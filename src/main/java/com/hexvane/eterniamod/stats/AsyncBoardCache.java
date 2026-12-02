package com.hexvane.eterniamod.stats;

import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Share a pending read among viewers, even if the database takes longer than the cache lifetime. */
final class AsyncBoardCache<T> {
    private static final class Read<T> {
        volatile long completed;
        final CompletableFuture<T> rows;
        Read(CompletableFuture<T> load, LongSupplier clock) {
            rows = load.thenApply(value -> { completed = clock.getAsLong(); return value; });
        }
    }
    private final ConcurrentMap<String, Read<T>> entries = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    AsyncBoardCache() { this(System::nanoTime); }
    AsyncBoardCache(LongSupplier clock) { this.clock = clock; }

    CompletableFuture<T> get(String key, Supplier<CompletableFuture<T>> load) {
        return entries.compute(key, (ignored, cached) -> {
            long now = clock.getAsLong();
            if (cached != null && !cached.rows.isCompletedExceptionally()
                && (!cached.rows.isDone() || now - cached.completed < TimeUnit.SECONDS.toNanos(30))) return cached;
            return new Read<>(load.get(), clock);
        }).rows;
    }
}
