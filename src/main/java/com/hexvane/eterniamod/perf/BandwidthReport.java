package com.hexvane.eterniamod.perf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Network use over a window, from two readings of every player's packet statistics (the game keeps running totals per
 * connection). Pure: the command takes the readings, this works out what changed between them.
 */
public final class BandwidthReport {
    private BandwidthReport() {}

    /** Running totals of one packet type on one connection. Bytes are as sent on the wire (compressed). */
    public record Totals(long sentCount, long sentBytes, long receivedCount, long receivedBytes) {
        Totals minus(Totals earlier) {
            if (earlier == null) return this;
            return new Totals(Math.max(0, sentCount - earlier.sentCount), Math.max(0, sentBytes - earlier.sentBytes),
                Math.max(0, receivedCount - earlier.receivedCount), Math.max(0, receivedBytes - earlier.receivedBytes));
        }
        Totals plus(Totals other) {
            return new Totals(sentCount + other.sentCount, sentBytes + other.sentBytes, receivedCount + other.receivedCount, receivedBytes + other.receivedBytes);
        }
        static final Totals ZERO = new Totals(0, 0, 0, 0);
    }

    /** One player's reading: packet name to its running totals. */
    public record Reading(String player, String world, Map<String, Totals> packets) {}

    public record Line(String name, Totals totals) {}

    /** What changed: per packet type, per player and per world, each sorted by bytes sent, largest first. */
    public record Result(double seconds, Totals all, List<Line> packets, List<Line> players, List<Line> worlds) {
        public double sentPerSecond() { return seconds <= 0 ? 0 : all.sentBytes() / seconds; }
        public double receivedPerSecond() { return seconds <= 0 ? 0 : all.receivedBytes() / seconds; }
    }

    /**
     * The difference between two readings taken {@code seconds} apart. A player who joined during the window counts
     * from zero; one who left is skipped (their connection is gone).
     */
    public static Result between(List<Reading> before, List<Reading> after, double seconds) {
        Map<String, Reading> earlier = new HashMap<>();
        for (Reading r : before) earlier.put(r.player(), r);
        Map<String, Totals> byPacket = new HashMap<>(), byPlayer = new HashMap<>(), byWorld = new HashMap<>();
        Totals all = Totals.ZERO;
        for (Reading now : after) {
            Reading then = earlier.get(now.player());
            Totals player = Totals.ZERO;
            for (var e : now.packets().entrySet()) {
                Totals change = e.getValue().minus(then == null ? null : then.packets().get(e.getKey()));
                if (change.sentCount() == 0 && change.receivedCount() == 0) continue;
                byPacket.merge(e.getKey(), change, Totals::plus);
                player = player.plus(change);
            }
            byPlayer.merge(now.player(), player, Totals::plus);
            byWorld.merge(now.world() == null ? "?" : now.world(), player, Totals::plus);
            all = all.plus(player);
        }
        return new Result(seconds, all, sorted(byPacket), sorted(byPlayer), sorted(byWorld));
    }

    private static List<Line> sorted(Map<String, Totals> map) {
        var out = new ArrayList<Line>();
        map.forEach((k, v) -> out.add(new Line(k, v)));
        out.sort(Comparator.comparingLong((Line l) -> l.totals().sentBytes() + l.totals().receivedBytes()).reversed().thenComparing(Line::name));
        return out;
    }

    /** "1.2 KB", "3.4 MB". */
    public static String bytes(double value) {
        if (value < 1024) return Math.round(value) + " B";
        if (value < 1024 * 1024) return String.format(java.util.Locale.ROOT, "%.1f KB", value / 1024);
        return String.format(java.util.Locale.ROOT, "%.2f MB", value / (1024 * 1024));
    }
}
