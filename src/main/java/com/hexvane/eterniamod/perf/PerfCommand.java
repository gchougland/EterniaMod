package com.hexvane.eterniamod.perf;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.OptionalArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.io.PacketHandler;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * {@code /e admin perf bandwidth|ticks|tasks|db|report|reset}: where the server's time and network go. Every reading is
 * of numbers already kept in memory (the game's per connection packet totals and world tick history, and
 * {@link PerfLog}); nothing here queries storage or waits on a world thread.
 */
public final class PerfCommand extends AbstractCommandCollection {
    private static final WorkerPools.Key<ScheduledExecutorService> TIMER =
        new WorkerPools.Key<>("PerfCommand", () -> Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-perf").factory()));
    static final int TOP = 8;

    public PerfCommand() {
        super("perf", "Server performance: bandwidth, world ticks, slow tasks and the database");
        addSubCommand(new Bandwidth());
        addSubCommand(new Ticks());
        addSubCommand(new Tasks());
        addSubCommand(new Database());
        addSubCommand(new Mining());
        addSubCommand(new Report());
        addSubCommand(new Reset());
    }

    private static void send(CommandContext context, List<String> lines) { lines.forEach(l -> context.sendMessage(Message.raw(l))); }

    private static final class Mining extends AbstractAsyncCommand {
        private final com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg<PlayerRef> player =
            withRequiredArg("player", "Online player to observe", ArgTypes.PLAYER_REF);
        Mining() {
            super("mining", "Record one player's mining inputs and nearby block damage for 30 seconds");
            setPermissionGroups("hytale:WorldEditor");
        }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            var target = player.get(context);
            boolean started = EterniaModPlugin.get().miningTrace().start(target);
            context.sendMessage(Message.raw(started ? "Recording " + target.getUsername()
                + " for 30 seconds. Look for [mining trace] in the server log." : "A mining recording cannot start right now."));
            return CompletableFuture.completedFuture(null);
        }
    }

    // ---- bandwidth ----

    private static final class Bandwidth extends AbstractAsyncCommand {
        private final OptionalArg<Integer> seconds = withOptionalArg("seconds", "How long to measure, 1 to 60 (default 10)", ArgTypes.INTEGER);
        Bandwidth() { super("bandwidth", "Network use by packet type, player and world over a few seconds"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            int window = Math.clamp(seconds.provided(context) ? seconds.get(context) : 10, 1, 60);
            context.sendMessage(Message.raw("Measuring network use for " + window + " seconds..."));
            return measure(window).thenAccept(result -> send(context, bandwidthLines(result)));
        }
    }

    /** Reads every player's totals now and again after {@code seconds}, off any world thread. */
    static CompletableFuture<BandwidthReport.Result> measure(int seconds) {
        var before = readAll();
        long start = System.nanoTime();
        var done = new CompletableFuture<BandwidthReport.Result>();
        TIMER.get().schedule(() -> {
            try { done.complete(BandwidthReport.between(before, readAll(), (System.nanoTime() - start) / 1e9)); }
            catch (Throwable failure) { done.completeExceptionally(failure); }
        }, seconds, TimeUnit.SECONDS);
        return done;
    }

    /** Every online player's running packet totals. The game updates them with atomic counters, so any thread may read. */
    static List<BandwidthReport.Reading> readAll() {
        var out = new ArrayList<BandwidthReport.Reading>();
        for (World world : List.copyOf(Universe.get().getWorlds().values())) {
            for (PlayerRef player : List.copyOf(world.getPlayerRefs())) {
                PacketHandler handler = player.getPacketHandler();
                var recorder = handler == null ? null : handler.getPacketStatsRecorder();
                if (recorder == null) continue;
                Map<String, BandwidthReport.Totals> packets = new HashMap<>();
                for (int id = 0; id < PacketHandler.MAX_PACKET_ID; id++) {
                    var entry = recorder.getEntry(id);
                    if (entry == null || !entry.hasData()) continue;
                    String name = entry.getName() == null ? "#" + id : entry.getName();
                    packets.put(name, new BandwidthReport.Totals(entry.getSentCount(), entry.getSentCompressedTotal(), entry.getReceivedCount(), entry.getReceivedCompressedTotal()));
                }
                out.add(new BandwidthReport.Reading(player.getUsername(), world.getName(), packets));
            }
        }
        return out;
    }

    static List<String> bandwidthLines(BandwidthReport.Result r) {
        var lines = new ArrayList<String>();
        lines.add(String.format(Locale.ROOT, "Network over %.1f s: %s/s sent, %s/s received (%d players)", r.seconds(),
            BandwidthReport.bytes(r.sentPerSecond()), BandwidthReport.bytes(r.receivedPerSecond()), r.players().size()));
        lines.add("Top packet types (sent per second, count per second):");
        for (var line : r.packets().subList(0, Math.min(TOP, r.packets().size())))
            lines.add(String.format(Locale.ROOT, "  %s: %s/s, %.1f/s", line.name(), BandwidthReport.bytes(line.totals().sentBytes() / r.seconds()), line.totals().sentCount() / r.seconds()));
        lines.add("Heaviest players:");
        for (var line : r.players().subList(0, Math.min(5, r.players().size())))
            lines.add(String.format(Locale.ROOT, "  %s: %s/s sent, %s/s received", line.name(), BandwidthReport.bytes(line.totals().sentBytes() / r.seconds()), BandwidthReport.bytes(line.totals().receivedBytes() / r.seconds())));
        lines.add("By world:");
        for (var line : r.worlds())
            lines.add(String.format(Locale.ROOT, "  %s: %s/s sent", line.name(), BandwidthReport.bytes(line.totals().sentBytes() / r.seconds())));
        return lines;
    }

    // ---- ticks ----

    private static final class Ticks extends AbstractAsyncCommand {
        Ticks() { super("ticks", "Each world's tick time and worst ticks"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) { send(context, tickLines()); return CompletableFuture.completedFuture(null); }
    }

    /** Each world's tick length history, as vanilla's /world perf reads it, for every world at once. */
    static List<String> tickLines() {
        var lines = new ArrayList<String>();
        lines.add("World ticks (average and worst tick in each period; the budget is one tick step):");
        for (World world : List.copyOf(Universe.get().getWorlds().values())) {
            var metric = world.getBufferedTickLengthMetricSet();
            long[] periods = metric.getPeriodsNanos();
            double budget = world.getTickStepNanos() / 1e6;
            var sb = new StringBuilder(String.format(Locale.ROOT, "  %s (budget %.1f ms, %d players):", world.getName(), budget, world.getPlayerRefs().size()));
            for (int i = 0; i < periods.length; i++) {
                double avg = metric.getAverage(i) / 1e6, max = metric.calculateMax(i) / 1e6;
                sb.append(String.format(Locale.ROOT, " %s avg %.1f ms max %.0f ms%s;", period(periods[i]), avg, max, max > budget * 4 ? " (spike)" : ""));
            }
            lines.add(sb.toString());
        }
        return lines;
    }

    private static String period(long nanos) {
        long s = nanos / 1_000_000_000L;
        return s >= 60 ? (s / 60) + "m" : s + "s";
    }

    // ---- memory ----

    /** How much memory is really needed: what was left after the last full clean, not what Java is holding on to. */
    static List<String> memoryLines() {
        var lines = new ArrayList<String>();
        var heap = java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        lines.add(String.format(Locale.ROOT, "Memory: %d MB in use, %d MB reserved, %d MB allowed", heap.getUsed() >> 20, heap.getCommitted() >> 20, heap.getMax() >> 20));
        for (var pool : java.lang.management.ManagementFactory.getMemoryPoolMXBeans()) {
            var left = pool.getType() == java.lang.management.MemoryType.HEAP ? pool.getCollectionUsage() : null;
            if (left != null) lines.add(String.format(Locale.ROOT, "  %s: %d MB left after its last clean", pool.getName(), left.getUsed() >> 20));
        }
        for (var collector : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans())
            lines.add("  " + collector.getName() + ": ran " + collector.getCollectionCount() + " times, " + collector.getCollectionTime() + " ms in all");
        for (World world : List.copyOf(Universe.get().getWorlds().values()))
            lines.add("  " + world.getName() + ": " + world.getChunkStore().getLoadedChunksCount() + " columns loaded");
        return lines;
    }

    // ---- slow tasks ----

    private static final class Tasks extends AbstractAsyncCommand {
        Tasks() { super("tasks", "The slowest recent housing and snapshot work"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) { send(context, taskLines()); return CompletableFuture.completedFuture(null); }
    }

    static List<String> taskLines() {
        var lines = new ArrayList<String>();
        var tasks = PerfLog.slowestTasks(10);
        lines.add(tasks.isEmpty() ? "No slow tasks recorded yet." : "Slowest recent tasks:");
        for (var t : tasks) lines.add(String.format(Locale.ROOT, "  %d ms  %s  (%s, %s)", t.millis(), t.name(), t.thread(), ago(t.atMillis())));
        return lines;
    }

    // ---- database ----

    private static final class Database extends AbstractAsyncCommand {
        Database() { super("db", "Database transactions: waits, slowest, and any run on a world thread"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) { send(context, databaseLines()); return CompletableFuture.completedFuture(null); }
    }

    static List<String> databaseLines() {
        var lines = new ArrayList<String>();
        var recent = PerfLog.transactions();
        lines.add(String.format(Locale.ROOT, "Database: %d transactions since %s, %d running now, %d ran on a world or tick thread.",
            PerfLog.total(), ago(PerfLog.sinceMillis()), PerfLog.inFlight(), PerfLog.onTickThreadTotal()));
        if (!recent.isEmpty()) {
            long sum = 0, waitSum = 0, failed = 0;
            for (var t : recent) { sum += t.totalMillis(); waitSum += t.connectMillis() + t.lockMillis(); if (t.failed()) failed++; }
            lines.add(String.format(Locale.ROOT, "Last %d: average %.1f ms, of which %.1f ms waiting for a connection or the lock; %d failed.",
                recent.size(), sum / (double) recent.size(), waitSum / (double) recent.size(), failed));
        }
        if (!recent.isEmpty()) {
            // Who keeps the database busy: thread names with their numbering removed, busiest first.
            Map<String, long[]> byThread = new HashMap<>();
            for (var t : recent) { var c = byThread.computeIfAbsent(t.thread().replaceAll("[-#]?[0-9]+$", ""), k -> new long[2]); c[0]++; c[1] += t.totalMillis(); }
            lines.add("By thread (count, average ms):");
            byThread.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue()[0], x.getValue()[0])).limit(10)
                .forEach(e -> lines.add(String.format(Locale.ROOT, "  %4d  %6.0f ms  %s", e.getValue()[0], e.getValue()[1] / (double) e.getValue()[0], e.getKey())));
        }
        var slow = PerfLog.slowestTransactions(8);
        if (!slow.isEmpty()) lines.add("Slowest recent:");
        for (var t : slow) lines.add(String.format(Locale.ROOT, "  %d ms (connection %d, lock %d)%s  %s, %s", t.totalMillis(), t.connectMillis(), t.lockMillis(),
            t.onTickThread() ? " ON A WORLD THREAD" : "", t.thread(), ago(t.atMillis())));
        var onTick = recent.stream().filter(PerfLog.Transaction::onTickThread).toList();
        if (!onTick.isEmpty()) {
            Map<String, Integer> byThread = new HashMap<>();
            for (var t : onTick) byThread.merge(t.thread(), 1, Integer::sum);
            lines.add("World threads that touched the database (they freeze while waiting): " + byThread);
        }
        var callers = PerfLog.tickThreadCallers();
        if (!callers.isEmpty()) lines.add("Code that used storage on a world thread (times):");
        for (var caller : callers.subList(0, Math.min(12, callers.size()))) lines.add("  " + caller.getValue() + "x  " + caller.getKey());
        return lines;
    }

    // ---- report and reset ----

    private static final class Report extends AbstractAsyncCommand {
        Report() { super("report", "Measures for 10 seconds and saves everything to a file in the plugin folder"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            context.sendMessage(Message.raw("Measuring for 10 seconds, then saving the report..."));
            return measure(10).thenAccept(result -> {
                var lines = new ArrayList<String>();
                lines.add("Eternia performance report, " + LocalDateTime.now());
                lines.add("");
                lines.addAll(bandwidthLines(result));
                lines.add("");
                lines.addAll(tickLines());
                lines.add("");
                lines.addAll(memoryLines());
                lines.add("");
                lines.addAll(taskLines());
                lines.add("");
                lines.addAll(databaseLines());
                try {
                    var dir = EterniaModPlugin.get().getDataDirectory().resolve("perf-reports");
                    Files.createDirectories(dir);
                    var file = dir.resolve("perf-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
                    Files.writeString(file, String.join(System.lineSeparator(), lines), StandardCharsets.UTF_8);
                    context.sendMessage(Message.raw("Saved " + file.toAbsolutePath()));
                } catch (Exception failure) {
                    context.sendMessage(Message.raw("Could not save the report: " + failure.getMessage()));
                }
            });
        }
    }

    private static final class Reset extends AbstractAsyncCommand {
        Reset() { super("reset", "Clears the recorded slow tasks and database timings"); }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            PerfLog.reset();
            context.sendMessage(Message.raw("Performance records cleared."));
            return CompletableFuture.completedFuture(null);
        }
    }

    private static String ago(long atMillis) {
        long s = Math.max(0, (System.currentTimeMillis() - atMillis) / 1000);
        return s < 60 ? s + "s ago" : s < 3600 ? (s / 60) + "m ago" : (s / 3600) + "h ago";
    }
}
