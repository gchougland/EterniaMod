package com.hexvane.eterniamod.nameplate;

import com.hexvane.eterniamod.collections.TitleColors;
import com.hexvane.eterniamod.domain.GuildBanner;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/**
 * What a player's nameplate shows, top to bottom (Prowl's layout, 2026-12-16):
 * <ol>
 *   <li>the rank badge, a picture of the highest rank the player holds, whatever title they wear;</li>
 *   <li>the name in the game's own nameplate text, with the guild's banner sigil hanging to its left;</li>
 *   <li>the other worn titles as one plain line in the title's colour, also the game's own nameplate text.</li>
 * </ol>
 * The name alone is centred; the sigil does not count. Hytale-free so it can be tested.
 */
public final class NameplatePlan {
    public static final String RANK_TITLE = "eternia:title/rank_";
    /** The title line's colour when the worn titles have none. */
    public static final String PLAIN = "#ffffff";

    /** One player's plate. {@code badge} is a rank id or null; {@code titleLine} is empty when there is none. */
    public record Plate(String name, @Nullable String badge, String titleLine, String titleColour, @Nullable GuildBanner sigil) {}

    /** A picture on the name anchor: which effect draws it, its tint (#rrggbb, or null for none) and its height. */
    public record Piece(String systemId, @Nullable String tint, float y) {}

    private NameplatePlan() {}

    /** Staff first (Admin, Mod, Builder), then Streamer, then the supporter rank the website shows (Eternal highest). */
    private static final List<String> BADGE_ORDER = List.of("admin", "mod", "builder", "streamer", "eternal", "founder", "cosmic", "celestial", "starborn", "wanderer");

    /** The rank whose badge a player shows: the highest of their stored ranks and staff ranks, or null for none. */
    public static @Nullable String topRank(java.util.Set<String> held, java.util.Set<com.hexvane.eterniamod.ranks.Rank> staff) {
        for (String id : BADGE_ORDER)
            if (held.contains(id) || staff.stream().anyMatch(rank -> rank.id().equals(id))) return id;
        return null;
    }

    public static Plate of(String name, @Nullable String prefixId, @Nullable String prefix, @Nullable String suffixId, @Nullable String suffix,
                           TitleColors colours, @Nullable GuildBanner banner, PlateIndex index) {
        return of(name, null, prefixId, prefix, suffixId, suffix, colours, banner, index);
    }

    /**
     * {@code rank} is the highest rank held; its badge always shows. A rank title worn as the prefix leaves the plain
     * line (the badge says it), and stands in for the badge when no rank is known.
     */
    public static Plate of(String name, @Nullable String rank, @Nullable String prefixId, @Nullable String prefix, @Nullable String suffixId,
                           @Nullable String suffix, TitleColors colours, @Nullable GuildBanner banner, PlateIndex index) {
        boolean rankWorn = prefixId != null && prefixId.startsWith(RANK_TITLE);
        String chosen = rank != null && index.badges().containsKey(rank) ? rank
            : rankWorn ? prefixId.substring(RANK_TITLE.length()) : null;
        String badge = chosen != null && index.badges().containsKey(chosen) ? chosen : null;
        boolean dropPrefix = rankWorn && (badge != null || blankToNull(prefix) == null);
        String shownPrefix = dropPrefix ? "" : clean(prefix);
        String line = (shownPrefix + " " + clean(suffix)).strip();
        String colour = colours.forWorn(shownPrefix.isEmpty() ? null : prefixId, blankToNull(suffix) == null ? null : suffixId);
        var sigil = banner != null && ("plain".equals(banner.pattern()) || index.patterns().contains(banner.pattern())) && index.emblems().contains(banner.emblem())
            && !index.buckets().isEmpty() ? banner : null;
        return new Plate(clean(name), badge, line, colour == null ? PLAIN : colour, sigil);
    }

    /**
     * The pictures on the name anchor, with heights relative to the middle of the name's letters. The badge sits a
     * little above the name; the sigil's layers sit level with it, drawn back to front.
     */
    public static List<Piece> pieces(Plate plate, PlateIndex index) {
        var out = new ArrayList<Piece>();
        if (plate.badge() != null) {
            var size = index.badges().get(plate.badge());
            float y = (float) (index.nameCap() * 0.5 + index.nameCap() * 0.6 + size.height() * 0.5);
            out.add(new Piece("Eternia_Badge_" + capital(plate.badge()), null, y));
        }
        var banner = plate.sigil();
        if (banner != null) {
            int bucket = index.bucket(nameHalfWidth(plate.name(), index.nameCap()));
            String b = "Eternia_Sigil_B" + bucket + "_";
            out.add(new Piece(b + "Rim", null, 0f));
            out.add(new Piece(b + "Field", GuildBanner.hex(banner.field()), 0f));
            if (!"plain".equals(banner.pattern())) out.add(new Piece(b + "P_" + words(banner.pattern()), GuildBanner.hex(banner.patternColor()), 0f));
            out.add(new Piece(b + "E_" + words(banner.emblem()), GuildBanner.hex(banner.emblemColor()), 0f));
            out.add(new Piece(b + "Overlay", null, 0f));
        }
        return List.copyOf(out);
    }

    /**
     * About half the width of a name in the game's sans serif, in blocks, from its capital height. Widths are shares of
     * the font size, typical of a sans serif; the sigil only needs the nearest of a few widths.
     */
    public static double nameHalfWidth(String name, double cap) {
        double em = cap / 0.66, width = 0;
        for (int i = 0; i < name.length(); i++) width += advance(name.charAt(i));
        return width * em / 2;
    }

    static double advance(char c) {
        if ("iljI.,:;'!|1".indexOf(c) >= 0) return 0.26;
        if ("ftrJ ()[]-".indexOf(c) >= 0) return 0.36;
        if ("mwMW".indexOf(c) >= 0) return 0.84;
        if (Character.isUpperCase(c)) return 0.62;
        if (Character.isDigit(c)) return 0.52;
        return 0.52;
    }

    /** Asset keys capitalise every word: per_bend is Per_Bend. */
    static String words(String id) {
        StringBuilder out = new StringBuilder();
        for (String w : id.split("_")) out.append(out.isEmpty() ? "" : "_").append(capital(w));
        return out.toString();
    }

    private static String capital(String id) { return Character.toUpperCase(id.charAt(0)) + id.substring(1); }

    @Nullable private static String blankToNull(@Nullable String text) { return text == null || text.isBlank() ? null : text; }

    private static String clean(@Nullable String text) {
        return text == null ? "" : text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ").strip().replaceAll(" {2,}", " ");
    }

    /** #rrggbb as the three bytes the game's colour takes. */
    static byte[] rgb(String colour) {
        int value = Integer.parseInt(colour.substring(1), 16);
        return new byte[] {(byte) (value >> 16), (byte) (value >> 8), (byte) value};
    }
}
