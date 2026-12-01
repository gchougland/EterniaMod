package com.hexvane.eterniamod.perf;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.lang.management.ManagementFactory;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

/** Samples an unresponsive world's stack without waiting for its task queue or accessing its store. */
public final class WorldStallMonitor implements AutoCloseable {
    private final EterniaModPlugin plugin;
    private final HashMap<World, Probe> probes = new HashMap<>();
    private final java.util.concurrent.ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("Eternia-world-monitor").factory());

    public WorldStallMonitor(EterniaModPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        worker.scheduleWithFixedDelay(this::check, 10, 5, TimeUnit.SECONDS);
    }

    private void check() {
        try {
            var universe = Universe.get();
            if (universe == null) return;
            var worlds = List.copyOf(universe.getWorlds().values());
            probes.keySet().retainAll(worlds);
            for (World world : worlds) {
                if (!world.isAlive()) continue;
                var probe = probes.computeIfAbsent(world, ignored -> new Probe());
                try {
                    probe.check(System.nanoTime(), world, seconds -> report(world.getName(), seconds));
                } catch (RuntimeException closing) {
                    probes.remove(world);
                    if (world.isAlive()) throw closing;
                }
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("World responsiveness check failed");
        }
    }

    static final class Probe {
        private volatile boolean pending;
        private long sent, nextReport;
        void check(long now, Executor world, LongConsumer report) {
            if (!pending) {
                sent = now;
                nextReport = TimeUnit.SECONDS.toNanos(15);
                pending = true;
                world.execute(() -> pending = false);
            } else if (now - sent >= nextReport) {
                report.accept(TimeUnit.NANOSECONDS.toSeconds(now - sent));
                nextReport = now - sent + TimeUnit.SECONDS.toNanos(60);
            }
        }
    }

    private void report(String world, long seconds) {
        var bean = ManagementFactory.getThreadMXBean();
        String name = "WorldThread - " + world;
        for (var info : bean.getThreadInfo(bean.getAllThreadIds())) {
            if (info == null || !name.equals(info.getThreadName())) continue;
            var stack = bean.getThreadInfo(info.getThreadId(), 64);
            if (stack == null) continue;
            var trace = new StringBuilder(stack.toString());
            for (var frame : stack.getStackTrace()) trace.append("\n    at ").append(frame);
            if (stack.getLockOwnerId() >= 0) {
                var owner = bean.getThreadInfo(stack.getLockOwnerId(), 64);
                if (owner != null) {
                    trace.append("\nLock owner: ").append(owner.getThreadName());
                    for (var frame : owner.getStackTrace()) trace.append("\n    at ").append(frame);
                }
            }
            plugin.getLogger().atWarning().log("World %s has not processed a queued task for %d seconds. %s", world, seconds, trace);
            return;
        }
        plugin.getLogger().atWarning().log("World %s has not processed a queued task for %d seconds; its thread was not found", world, seconds);
    }

    @Override public void close() {
        worker.shutdownNow();
    }
}
