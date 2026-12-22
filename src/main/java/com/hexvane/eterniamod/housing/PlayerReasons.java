package com.hexvane.eterniamod.housing;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns the reason a housing change stopped into words a player understands. Most reasons are already written for
 * players and pass through. Internal notes (meant for logs and staff) become a plain line, and anything else that
 * reads as technical becomes a calm general line. The full reason is always logged where it is caught.
 */
public final class PlayerReasons {
    public static final String GENERAL = "Something got in the way. Nothing was lost, so try again in a moment.";
    static final String BUSY = "Your home is still finishing another change. Try again in a few minutes.";
    static final String LOADING = "The land is still loading. Try again in a moment.";

    /** Internal reasons a player can reach, by how they start. Checked in order. */
    private static final List<Map.Entry<String, String>> KNOWN = List.of(
        Map.entry("Owner permission required", "Only the owner can do that here."),
        Map.entry("Housing permission required", "Only the owner can do that here."),
        Map.entry("Recover the interrupted public road", "Road work in this world is not finished yet. Try again in a few minutes."),
        Map.entry("Remove the intersecting guild road", "A guild road crosses these hexagons. Pick other hexagons."),
        Map.entry("No matching packed plot", "Your home is not packed any more. Open My Plots to check it."),
        Map.entry("Use a world with housing enabled", "Homes cannot be set down in this world."),
        Map.entry("Pick hexagons in a world that uses this hexagon grid", "This home needs a world with the same hexagon plots it came from."),
        Map.entry("The packed plot was cut from a different hexagon grid", "This home needs a world with the same hexagon plots it came from."),
        Map.entry("This world has no hexagon grid", "This home needs a world with hexagon plots."),
        Map.entry("A packed hexagon plot is set down on hexagons", "This home needs a world with hexagon plots."),
        Map.entry("This packed plot is a rectangle", "This home was packed from a square plot. Set it down in a world with square plots."),
        Map.entry("This packed plot needs a world with rectangle plots", "This home was packed from a square plot. Set it down in a world with square plots."),
        Map.entry("This world uses hexagon plots", "This home was packed from a square plot. Set it down in a world with square plots."),
        Map.entry("Plot size entitlement required", "You need a bigger plot to set this home down."),
        Map.entry("Someone is still on the plot", "Everyone needs to step off the plot first. Then try again."),
        Map.entry("Guild property owner cannot change", "This home can only go back to the guild that packed it."),
        Map.entry("Player plot cannot become guild property", "A personal home cannot be set down as guild land."),
        Map.entry("Packed content intersects a protected road or portal", "Part of your home would land on a road or a portal here. Pick other hexagons."),
        Map.entry("Moved content would cross", "Part of your home would stick out of the world here. Pick other hexagons."),
        Map.entry("Moved entity would cross", "Part of your home would stick out of the world here. Pick other hexagons."),
        Map.entry("Property contains foreign player-owned content", "A decoration here belongs to someone else. Ask them to pick it up, then try again."),
        Map.entry("Overlapping player/guild objects", "A decoration here belongs to someone else. Ask them to pick it up, then try again."),
        Map.entry("Property is locked by another operation", BUSY),
        Map.entry("Unfinished native operation", BUSY),
        Map.entry("The plot is packed again after", "It stopped partway and is packed again. Nothing was lost. Try placing it again."),
        Map.entry("Restore locked for recovery", BUSY),
        Map.entry("Move locked for recovery", BUSY),
        Map.entry("Recovery retained its lock", BUSY),
        Map.entry("Expanded plot is awaiting recovery", BUSY),
        Map.entry("Automatic packing is waiting for the plot to be empty", "Everyone needs to step off the plot first. Then try again."),
        Map.entry("Every affected chunk must be loaded", LOADING),
        Map.entry("Every affected vertical section must be loaded", LOADING),
        Map.entry("Affected chunk unloaded", LOADING),
        Map.entry("Affected section contains unloaded entities", LOADING),
        Map.entry("Decorative entity section is unavailable or saving", LOADING),
        Map.entry("Decorative entity storage is still in flight", LOADING),
        Map.entry("Decorative entity has in-flight storage work", LOADING),
        Map.entry("The land started saving", LOADING),
        Map.entry("Storage changed while clearing the plot", "Something changed while packing your plot. Try again."),
        Map.entry("Destination storage changed during placement", "Something changed while setting your home down. Try again."));

    /** Prefixes that wrap another reason; the wrapped reason is what the player needs. */
    private static final List<String> WRAPPERS = List.of("Packed plot remains safe: ", "Plot was not changed: ");

    /** Words that only appear in notes for logs and staff. */
    private static final List<String> TECHNICAL = List.of("snapshot", "provenance", "custody", "native", "legacy", "worker",
        "projection", "migration", "entitlement", "segment", "adapter", "codec", "component", "lattice", "baseline",
        "chunk", "diagnostic", "operation", "uuid", "entity", "fixture", "schema", "prefab", "infrastructure", "asset",
        "retained", "policy", "inset", "translate", "flush", "in flight", "storage", "ownership review", "needs review",
        "need to review", "administrator", "staff",
        "exception", "null");

    private PlayerReasons() {}

    public static String plain(Throwable failure) {
        Throwable cause = failure;
        while (cause != null && cause.getCause() != null && (cause.getMessage() == null
            || cause instanceof java.util.concurrent.CompletionException || cause instanceof java.util.concurrent.ExecutionException))
            cause = cause.getCause();
        return plain(cause == null ? null : cause.getMessage());
    }

    public static String plain(String reason) {
        if (reason == null || reason.isBlank()) return GENERAL;
        String text = reason.strip();
        for (String wrapper : WRAPPERS) if (text.startsWith(wrapper)) return plain(text.substring(wrapper.length()));
        for (var known : KNOWN) if (text.startsWith(known.getKey())) return known.getValue();
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : TECHNICAL) if (lower.contains(word)) return GENERAL;
        // Player lines are sentences; internal notes often have no capital or full stop.
        if (!Character.isUpperCase(text.charAt(0))) return GENERAL;
        return text;
    }
}
