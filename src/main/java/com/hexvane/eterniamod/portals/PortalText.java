package com.hexvane.eterniamod.portals;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** Player facing wording for the teleporter screen. */
final class PortalText {
    private PortalText() {}

    static String blocks(double d) { long n = Math.round(d); return n < 1000 ? n + " blocks" : String.format(Locale.ROOT, "%.1fk blocks", n / 1000.0); }

    static String visits(int n) { return n == 0 ? "No visits this week" : n == 1 ? "1 visit this week" : n + " visits this week"; }

    static String count(int n, String thing) { return n + " " + thing + (n == 1 ? "" : "s"); }

    static String ago(Instant at, Instant now) {
        long minutes = Math.max(0, Duration.between(at, now).toMinutes());
        if (minutes < 1) return "Just now";
        if (minutes < 60) return minutes == 1 ? "1 minute ago" : minutes + " minutes ago";
        long hours = minutes / 60;
        if (hours < 24) return hours == 1 ? "1 hour ago" : hours + " hours ago";
        return hours < 48 ? "Yesterday" : hours / 24 + " days ago";
    }

    static String there(List<String> names) {
        return switch (names.size()) {
            case 0 -> "Nobody is there right now";
            case 1 -> names.get(0) + " is there now";
            case 2 -> names.get(0) + " and " + names.get(1) + " are there now";
            default -> names.get(0) + ", " + names.get(1) + " and " + (names.size() - 2) + " more are there now";
        };
    }

    static String fit(String text, int max) { return text.length() <= max ? text : text.substring(0, max - 1).stripTrailing() + "…"; }
}
