package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hexvane.eterniamod.domain.RankRewards;
import com.hexvane.eterniamod.domain.SupporterRanks;
import com.hexvane.eterniamod.ranks.Rank;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The Journal's Ranks page: everything a supporter rank gives, as cards. It reads the same {@link RankRewards} that
 * hands the rewards out, so it can never promise something else. A reward that is not decided yet is only counted.
 */
final class RankMenu {
    private RankMenu() {}

    /** The order of the tabs, as on the website store. */
    static final List<String> ORDER = List.of("founder", "wanderer", "starborn", "celestial", "cosmic", "eternal");
    static final String LOOK = "rank_look:";
    private static final String PREFAB = "PREFAB";

    /** {@code look} is the route that turns it in the 3D viewer, or empty when it has no model. */
    record Entry(String contentId, String name, String detail, String look) {}
    /** What a {@link #LOOK} route shows. {@code kind} is null for a house or decoration, which the viewer finds by its id. */
    record Look(CollectionService.Kind kind, String assetId, String contentId) {}

    static String open(String asked) { return ORDER.contains(asked) ? asked : ORDER.getFirst(); }
    static String name(String rank) { return Rank.find(rank).map(Rank::displayName).orElse(rank); }

    /** The rank and, on the ladder, every rank below it: the rank itself first, then downwards. */
    static List<String> included(String rank) {
        int step = SupporterRanks.LADDER.indexOf(rank);
        return step < 0 ? List.of(rank) : SupporterRanks.LADDER.subList(0, step + 1).reversed();
    }

    static List<Entry> entries(String rank, RankRewards rewards, Map<String, CollectionService.Definition> catalog, Function<String, String> names) {
        var out = new ArrayList<Entry>();
        for (String from : included(rank)) {
            String origin = from.equals(rank) ? "" : "\nFrom " + name(from);
            out.add(new Entry(SupporterRanks.titleId(from), name(from), "Title before your name"
                + (from.equals(SupporterRanks.ETERNAL) ? "\nWhile you are subscribed" : origin), ""));
            for (var reward : rewards.of(from)) {
                if (!reward.decided()) continue;
                String id = reward.content();
                var definition = catalog.get(id);
                String name = definition != null ? definition.name() + (reward.quantity() > 1 ? " x" + reward.quantity() : "") : added(id, reward.quantity(), names);
                String note = reward.whileActive() ? "\nWhile you are subscribed"
                    : reward.keepAfter() > 0 ? "\nYours to keep after " + reward.keepAfter() + " months"
                    : reward.months() > 1 ? "\nAfter " + reward.months() + " months" : origin;
                out.add(new Entry(id, name, detail(id, definition) + note, look(id, definition)));
            }
        }
        return List.copyOf(out);
    }

    /** Plots and hexes simply raise a number the player has: "+1 housing plot", "+2 house hexes". Short enough for a card. */
    private static String added(String id, long count, Function<String, String> names) {
        String many = count == 1 ? "" : "s", hexes = count == 1 ? " hex" : " hexes";
        return switch (id) {
            case RankRewards.PLOT -> "+" + count + " housing plot" + many;
            case RankRewards.GUILD_PLOT -> "+" + count + " guild plot" + many;
            case RankRewards.HOUSE_HEX -> "+" + count + " house" + hexes;
            case RankRewards.PRODUCTION_HEX -> "+" + count + " production" + hexes;
            default -> names.apply(id) + (count > 1 ? " x" + count : "");
        };
    }

    private static String detail(String id, CollectionService.Definition definition) {
        if (definition != null) return switch (definition.kind()) {
            case PREFIX_TITLE -> "Title before your name";
            case SUFFIX_TITLE -> "Title after your name";
            case OUTFIT, WEARABLE -> "Something to wear";
            case PET -> "Pet";
            case MOUNT -> "Mount to ride";
        };
        return switch (id) {
            case RankRewards.PLOT -> "Raises how many plots you can have";
            case RankRewards.HOUSE_HEX -> "Yours to place on a plot";
            case RankRewards.PRODUCTION_HEX -> "Yours to place on a plot";
            case RankRewards.GUILD_PLOT -> "Raises how many plots your guild can have";
            default -> id.startsWith("eternia:house/") ? "House for your plot" : id.startsWith("eternia:prop/") ? "Decoration" : "Reward";
        };
    }

    private static String look(String id, CollectionService.Definition definition) {
        if (id.startsWith("eternia:house/") || id.startsWith("eternia:prop/")) return LOOK + PREFAB + "::" + id;
        if (definition == null) return "";
        return switch (definition.kind()) {
            case PET, MOUNT, WEARABLE -> LOOK + definition.kind() + ":" + definition.assetId() + ":" + id;
            default -> "";
        };
    }

    static Look parse(String route) {
        String[] parts = route.substring(LOOK.length()).split(":", 3);
        return new Look(parts[0].equals(PREFAB) ? null : CollectionService.Kind.valueOf(parts[0]), parts[1], parts[2]);
    }

    /** The lines above the cards. */
    static String summary(String rank, RankRewards rewards, boolean held) {
        var line = new StringBuilder(held ? "You have this rank. " : "");
        int step = SupporterRanks.LADDER.indexOf(rank);
        if (step > 0) line.append("It includes everything from ").append(name(SupporterRanks.LADDER.get(step - 1))).append(". ");
        line.append(SupporterRanks.xpBonusOf(rank)).append("% more season pass XP")
            .append(rank.equals(SupporterRanks.ETERNAL) ? " while you are subscribed, on top of your other ranks." : step < 0 ? ", on top of your other ranks." : ".");
        String coming = coming(rank, rewards);
        if (!coming.isEmpty()) line.append("\nStill being made: ").append(coming).append(". You get them when you next log in after they are ready.");
        return line.toString();
    }

    /** "2 titles, 1 cosmetic and 1 house", counted from the slots nothing has been chosen for yet. */
    static String coming(String rank, RankRewards rewards) {
        var counts = new LinkedHashMap<String, Integer>();
        for (String from : included(rank)) for (var reward : rewards.of(from)) if (!reward.decided()) {
            String slot = reward.slot();
            counts.merge(slot.startsWith("title") ? "title" : slot.startsWith("cosmetic") ? "cosmetic" : slot.startsWith("prop") ? "decoration"
                : slot.startsWith("house") ? "house" : slot.startsWith("badge") ? "badge" : "reward", 1, Integer::sum);
        }
        var parts = counts.entrySet().stream().map(e -> e.getValue() + " " + e.getKey() + (e.getValue() == 1 ? "" : "s")).toList();
        if (parts.size() < 2) return String.join("", parts);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
    }

    /** One button for each rank, above the cards. */
    static void tabs(UICommandBuilder commands, String open, boolean busy, BiConsumer<String, String> bind) {
        commands.append("#Rows", "EterniaMod/RankTabs.ui");
        for (int i = 0; i < ORDER.size(); i++) {
            String rank = ORDER.get(i), tab = "#Rows[0] #RankTab" + i;
            boolean on = rank.equals(open);
            commands.set(tab + "On.Visible", on);
            commands.set(tab + ".Visible", !on);
            commands.set(tab + "On.Text", name(rank));
            commands.set(tab + ".Text", name(rank));
            commands.set(tab + ".Disabled", busy);
            if (!on) bind.accept(tab, "rank_view:" + rank);
        }
    }
}
