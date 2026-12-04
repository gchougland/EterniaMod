package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Executors belong to one plugin instance. Drain world jobs before Hytale stops the worlds. */
public final class WorkerPools {
    public enum Phase { WORLD, STORAGE }

    public static Key<java.util.concurrent.ScheduledExecutorService> worldTimer(String name) {
        return new Key<>(name, () -> {
            var timer = new java.util.concurrent.ScheduledThreadPoolExecutor(1, task -> {
                var thread = new Thread(task, name);
                thread.setDaemon(true);
                return thread;
            });
            timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            return timer;
        });
    }

    public record Key<T extends ExecutorService>(String name, Phase phase, Supplier<T> factory) {
        public Key(String name, Supplier<T> factory) { this(name, Phase.WORLD, factory); }

        public T get() {
            var plugin = EterniaModPlugin.get();
            if (plugin == null) throw new RejectedExecutionException("Eternia is offline");
            return plugin.workerPools().get(this);
        }
    }

    private final Map<Key<?>, ExecutorService> pools = new HashMap<>();
    private final EnumSet<Phase> closed = EnumSet.noneOf(Phase.class);

    @SuppressWarnings("unchecked") // Each key supplies and retrieves only its own executor type.
    synchronized <T extends ExecutorService> T get(Key<T> key) {
        if (closed.contains(key.phase())) throw new RejectedExecutionException(key.name() + " is closing");
        return (T) pools.computeIfAbsent(key, unused -> key.factory().get());
    }

    public void drain(Phase phase, Consumer<String> warning) {
        List<Map.Entry<Key<?>, ExecutorService>> stopping;
        synchronized (this) {
            closed.add(phase);
            stopping = pools.entrySet().stream()
                .filter(e -> e.getKey().phase() == phase && !e.getValue().isTerminated()).toList();
            stopping.forEach(e -> e.getValue().shutdown());
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        for (var entry : stopping) {
            try {
                if (!entry.getValue().awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                    warning.accept(entry.getKey().name() + " still has unfinished work at shutdown");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                warning.accept("Interrupted while draining " + entry.getKey().name());
                return;
            }
        }
    }
}
