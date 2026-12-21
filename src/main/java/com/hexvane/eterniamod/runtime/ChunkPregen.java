package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates every chunk column in a square around a point, so players never wait on world generation there.
 *
 * <p>Columns are requested without ticking, a few at a time, from the inside out. The server's own unloading saves
 * each one and lets it go once nobody can see it, so memory stays flat; the run pauses while the heap is busy.
 * Progress is written to disk, and a run that a restart interrupted continues on its own when the world loads.
 */
public final class ChunkPregen {
    private static final WorkerPools.Key<java.util.concurrent.ScheduledExecutorService> TIMER = WorkerPools.worldTimer("eternia-pregen");
    private static final long TIMEOUT_SECONDS = 180;
    private static final double BUSY_HEAP = 0.75;

    /** A square of chunk columns, walked in rings from its centre. */
    public record Area(String world, int centerChunkX, int centerChunkZ, int radiusChunks) {
        public long total() { long side = 2L * radiusChunks + 1; return side * side; }
        /** Column at a position in the walk: ring 0 is the centre, ring r has 8r columns. */
        public long[] at(long index) {
            if (index == 0) return new long[] {centerChunkX, centerChunkZ};
            long ring = (long) Math.floor((Math.sqrt((double) index) + 1) / 2);
            while ((2 * ring - 1) * (2 * ring - 1) > index) ring--;
            while ((2 * ring + 1) * (2 * ring + 1) <= index) ring++;
            long offset = index - (2 * ring - 1) * (2 * ring - 1), side = 2 * ring;
            long x, z;
            if (offset < side) { x = -ring + offset; z = -ring; }
            else if (offset < 2 * side) { x = ring; z = -ring + offset - side; }
            else if (offset < 3 * side) { x = ring - (offset - 2 * side); z = ring; }
            else { x = -ring; z = ring - (offset - 3 * side); }
            return new long[] {centerChunkX + x, centerChunkZ + z};
        }
    }

    public record Status(Area area, long done, long failed, int inFlight, boolean paused, double perSecond, boolean running) {}

    private static ChunkPregen current;

    private final EterniaModPlugin plugin;
    private final Area area;
    private final int parallel;
    private final AtomicInteger inFlight = new AtomicInteger();
    private volatile long next;
    private final java.util.concurrent.atomic.AtomicLong done = new java.util.concurrent.atomic.AtomicLong(), failed = new java.util.concurrent.atomic.AtomicLong();
    private volatile boolean stopped, paused;
    private final long startedAt = System.nanoTime();
    private final long startedDone;
    private long lastLog = System.nanoTime(), lastSave = System.nanoTime();
    private java.util.concurrent.ScheduledFuture<?> loop;

    private ChunkPregen(EterniaModPlugin plugin, Area area, long next, long failed, int parallel) {
        this.plugin = plugin; this.area = area; this.next = next; this.done.set(next); this.failed.set(failed);
        this.parallel = parallel; this.startedDone = next;
    }

    public static synchronized ChunkPregen start(EterniaModPlugin plugin, Area area, int parallel) {
        if (current != null && !current.stopped) throw new IllegalStateException("A pregen is already running. Stop it first.");
        current = new ChunkPregen(plugin, area, 0, 0, parallel);
        current.begin();
        return current;
    }

    /** Continues a run that a restart interrupted, once its world is loaded. */
    public static synchronized void resume(EterniaModPlugin plugin) {
        if (current != null && !current.stopped) return;
        var saved = load(plugin);
        if (saved == null || Universe.get().getWorld(saved.area.world()) == null) return;
        current = saved;
        plugin.getLogger().atInfo().log("Pregen of %s continues at %d of %d columns", saved.area.world(), saved.next, saved.area.total());
        current.begin();
    }

    /** Looks for an interrupted run every 15 seconds for the first ten minutes after start up, while worlds load. */
    public static void resumeLater(EterniaModPlugin plugin) {
        if (!Files.exists(file(plugin))) return;
        var attempts = new AtomicInteger();
        var timer = TIMER.get();
        var task = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.ScheduledFuture<?>>();
        task.set(timer.scheduleWithFixedDelay(() -> {
            try { resume(plugin); } catch (RuntimeException failure) { plugin.getLogger().atWarning().withCause(failure).log("Pregen could not resume"); }
            boolean running; synchronized (ChunkPregen.class) { running = current != null && !current.stopped; }
            if ((running || attempts.incrementAndGet() >= 40) && task.get() != null) task.get().cancel(false);
        }, 15, 15, TimeUnit.SECONDS));
    }

    public static synchronized boolean stop(EterniaModPlugin plugin, boolean forget) {
        var run = current;
        if (run != null) { run.stopped = true; if (run.loop != null) run.loop.cancel(false); }
        if (forget) { try { Files.deleteIfExists(file(plugin)); } catch (IOException ignored) {} }
        else if (run != null) run.save();
        return run != null;
    }

    /** World of the pregen running now, or null. */
    public static synchronized String runningWorld() {
        var run = current;
        return run == null || run.stopped ? null : run.area.world();
    }

    /** Admin forget: drops a saved, stopped run of this world so it never resumes. A running pregen is left alone. */
    public static synchronized boolean forgetSaved(EterniaModPlugin plugin, String world) throws IOException {
        if (current != null && !current.stopped) return false;
        if (!Files.exists(file(plugin))) return false;
        var saved = load(plugin);
        if (saved == null || !saved.area.world().equals(world)) return false;
        Files.deleteIfExists(file(plugin));
        return true;
    }

    public static synchronized Status status() {
        var run = current;
        if (run == null) return null;
        double seconds = (System.nanoTime() - run.startedAt) / 1e9;
        return new Status(run.area, run.done.get(), run.failed.get(), run.inFlight.get(), run.paused,
            seconds > 0 ? (run.done.get() - run.startedDone) / seconds : 0, !run.stopped);
    }

    private void begin() {
        loop = TIMER.get().scheduleWithFixedDelay(this::pump, 0, 100, TimeUnit.MILLISECONDS);
    }

    /** Runs on the pregen timer, never on a world thread. */
    private void pump() {
        try {
            if (stopped) return;
            World world = Universe.get().getWorld(area.world());
            if (world == null || !world.isAlive()) { save(); stopped = true; loop.cancel(false); return; }
            var runtime = Runtime.getRuntime();
            paused = (runtime.totalMemory() - runtime.freeMemory()) / (double) runtime.maxMemory() > BUSY_HEAP;
            long now = System.nanoTime();
            if (now - lastLog > TimeUnit.SECONDS.toNanos(30)) { lastLog = now; log(); }
            if (now - lastSave > TimeUnit.SECONDS.toNanos(10)) { lastSave = now; save(); }
            if (next >= area.total()) {
                if (inFlight.get() == 0) finish();
                return;
            }
            while (!paused && !stopped && inFlight.get() < parallel && next < area.total()) {
                long[] column = area.at(next++);
                inFlight.incrementAndGet();
                long index = ChunkUtil.indexChunk((int) column[0], (int) column[1]);
                world.execute(() -> world.getChunkStore().getChunkReferenceAsync(index, GetChunkFlags.NONE)
                    .orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .whenComplete((ref, error) -> {
                        if (error != null || ref == null) {
                            if (failed.incrementAndGet() <= 20) plugin.getLogger().atWarning().log("Pregen could not load column %d, %d", column[0], column[1]);
                        }
                        done.incrementAndGet();
                        inFlight.decrementAndGet();
                    }));
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Pregen step failed");
        }
    }

    private void finish() {
        stopped = true;
        loop.cancel(false);
        try { Files.deleteIfExists(file(plugin)); } catch (IOException ignored) {}
        log();
        plugin.getLogger().atInfo().log("Pregen of %s finished", area.world());
    }

    private void log() {
        var s = status();
        if (s == null) return;
        long left = area.total() - s.done();
        String eta = s.perSecond() > 0 ? formatSeconds((long) (left / s.perSecond())) : "unknown";
        plugin.getLogger().atInfo().log("Pregen %s: %d of %d columns (%.1f%%), %.1f a second, %d failed, about %s left%s",
            area.world(), s.done(), area.total(), 100.0 * s.done() / area.total(), s.perSecond(), s.failed(), eta, paused ? ", paused while memory is busy" : "");
    }

    public static String formatSeconds(long seconds) {
        long h = seconds / 3600, m = seconds % 3600 / 60;
        return h > 0 ? h + "h " + m + "m" : m > 0 ? m + "m " + seconds % 60 + "s" : seconds + "s";
    }

    // Saved as the next column not yet requested minus those still loading, so a restart repeats at most a few.
    private synchronized void save() {
        var p = new Properties();
        p.setProperty("world", area.world());
        p.setProperty("centerChunkX", Integer.toString(area.centerChunkX()));
        p.setProperty("centerChunkZ", Integer.toString(area.centerChunkZ()));
        p.setProperty("radiusChunks", Integer.toString(area.radiusChunks()));
        p.setProperty("next", Long.toString(Math.max(0, next - inFlight.get())));
        p.setProperty("failed", Long.toString(failed.get()));
        p.setProperty("parallel", Integer.toString(parallel));
        try {
            Path target = file(plugin), temp = target.resolveSibling("pregen.properties.tmp");
            Files.createDirectories(target.getParent());
            try (var out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) { p.store(out, "Eternia pregen progress"); }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Could not save pregen progress");
        }
    }

    private static ChunkPregen load(EterniaModPlugin plugin) {
        Path path = file(plugin);
        if (!Files.exists(path)) return null;
        var p = new Properties();
        try (var in = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            p.load(in);
            var area = new Area(p.getProperty("world"), Integer.parseInt(p.getProperty("centerChunkX")),
                Integer.parseInt(p.getProperty("centerChunkZ")), Integer.parseInt(p.getProperty("radiusChunks")));
            return new ChunkPregen(plugin, area, Long.parseLong(p.getProperty("next")), Long.parseLong(p.getProperty("failed", "0")),
                Integer.parseInt(p.getProperty("parallel", "8")));
        } catch (IOException | RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Pregen progress could not be read; it was not resumed");
            return null;
        }
    }

    private static Path file(EterniaModPlugin plugin) {
        return plugin.getDataDirectory().resolve("pregen").resolve("pregen.properties");
    }
}
