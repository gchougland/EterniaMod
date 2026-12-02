package com.hexvane.eterniamod.housing.relocation;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/** Tracks the latest write per plot on the ordered ground writer. */
final class PlotGroundSaves {
    private final ConcurrentHashMap<UUID, CompletableFuture<Void>> writes = new ConcurrentHashMap<>();

    CompletableFuture<Void> submit(UUID plot, Executor orderedWriter, Runnable write) {
        var next = writes.compute(plot, (key, previous) -> CompletableFuture.runAsync(write, orderedWriter));
        next.whenComplete((ignored, error) -> writes.remove(plot, next));
        return next.copy();
    }

    CompletableFuture<Void> ready(UUID plot) {
        var pending = writes.get(plot);
        return pending == null ? CompletableFuture.completedFuture(null) : pending.copy();
    }
}
