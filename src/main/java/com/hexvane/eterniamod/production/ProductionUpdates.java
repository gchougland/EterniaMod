package com.hexvane.eterniamod.production;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** A world or page may have one outstanding visual update, including the time spent executing it. */
final class ProductionUpdates<K> {
    private final Set<K> pending = ConcurrentHashMap.newKeySet();

    void submit(K key, Executor executor, BooleanSupplier running, Runnable update) {
        if (!running.getAsBoolean() || !pending.add(key)) return;
        try {
            executor.execute(() -> {
                try {
                    if (running.getAsBoolean()) update.run();
                } finally {
                    pending.remove(key);
                }
            });
        } catch (RuntimeException failure) {
            pending.remove(key);
            throw failure;
        }
    }
}
