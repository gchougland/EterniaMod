package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.domain.PortalService.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.Anchor;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.*;

/** Every command the teleporter screen sends, in one place and free of world state, so tests use exactly the page's own. */
final class PortalScreen {
    static final String DOCUMENT = "EterniaMod/PortalPage.ui", PLAIN_ITEM = "Teleporter";
    /** Cards shown at first, and added by each press of Show more. */
    static final int STEP = 24;
    /** Markers on the map. The nearest ones win. */
    static final int PINS = 120;
    private static final int BAR = 80, PIN_WIDTH = 180, PIN_HEIGHT = 74, PIN_MIDDLE = 23, YOU = 26;
    private static final String TEXT = "#f0e8d5", MUTED = "#b5c3b8", GOLD = "#d8b66b", YOURS = "#e69085";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);

    enum Tab { TRAVEL, MINE, SETTINGS }
    enum Sort { VISITED("Most visited"), NEAR("Nearest"), NAME("Name"), NEWEST("Newest"); final String label; Sort(String label) { this.label = label; } }
    enum Filter {
        ALL("All", null, null, 96), SHOP("Shops", "market", Kind.SHOP, 118), FARM("Farms", "plot", Kind.FARM, 118), TOWN("Towns", "housing", Kind.TOWN, 118),
        BUILD("Builds", "palette", Kind.BUILD, 118), HUNT("Hunting", "StatsCreature", Kind.HUNT, 118), MINE("Mines", "toolkit", Kind.MINE, 118),
        FOUND("Found", "path", null, 104), FRIENDS("Friends", "party", null, 110), GUILD("Guild", "guild", null, 100);
        final String label, icon; final Kind kind; final int width;
        Filter(String label, String icon, Kind kind, int width) { this.label = label; this.icon = icon; this.kind = kind; this.width = width; }
        static Filter of(Kind kind) { for (var f : values()) if (f.kind == kind && kind != null) return f; return null; }
        boolean shows(Seen s) {
            return switch (this) {
                case ALL -> true;
                case FOUND -> s.link() == Link.FOUND;
                case FRIENDS -> s.link() == Link.FRIEND;
                case GUILD -> s.link() == Link.GUILD;
                default -> s.portal().kind() == kind;
            };
        }
    }

    static final List<String> ITEMS = List.of("Rail_Kart", "Tool_Pickaxe_Thorium", "Ore_Copper", "Ingredient_Bar_Gold", "Food_Bread", "Rock_Gem_Diamond", "Deco_Lantern",
        "Bench_Furnace", "Weapon_Sword_Iron", "Wood_Fir_Trunk", "Ore_Gold", "Potion_Regen_Stamina", PLAIN_ITEM, "Bench_Alchemy",
        "Ingredient_Bar_Silver", "Ingredient_Bar_Thorium", "Ore_Iron", "Ore_Cobalt", "Rail", "Tool_Pickaxe_Iron", "Deco_Bucket");

    /** The looks being edited, not saved yet. */
    record Looks(String name, String note, Kind kind, String item) {
        static Looks of(Portal p) { return new Looks(p.name(), p.note(), p.kind(), p.item()); }
    }
    record Person(UUID id, String name) {}
    record Visitor(String name, Instant at) {}
    /** The pad whose settings are open. */
    record Settings(Portal portal, Looks looks, List<Person> allowed, Visits visits, List<Visitor> last) {}
    /** The map: the land it shows and this player's copy of the picture, null until there is one. */
    record MapView(PortalMapArea area, String picture) {}
    /**
     * Everything on the screen. {@code list} holds the pads of this world that the player can travel to, {@code here} too
     * when they own it. {@code map} is null when the map is turned off.
     */
    record State(UUID player, Tab tab, Portal here, String world, double x, double z, List<Seen> list, String elsewhere, int limit,
                 Filter filter, Sort sort, String search, boolean mapView, int shown, String selected, List<String> there, Settings settings,
                 MapView map, String confirm, String notice, boolean busy, Instant now) {
        State with(List<String> there) {
            return new State(player, tab, here, world, x, z, list, elsewhere, limit, filter, sort, search, mapView, shown, selected, there, settings, map, confirm, notice, busy, now);
        }
        double away(Portal p) { return Math.hypot(p.x() + .5 - x, p.z() + .5 - z); }
    }

    /** Listens for a press. */
    @FunctionalInterface interface Bind { void on(String selector, String route); }

    private PortalScreen() {}

    // ------------------------------------------------------------------------------------------------ choosing

    /** The pads on the Travel tab: everywhere but here, filtered, searched and sorted. */
    static List<Seen> results(State s) {
        String wanted = s.search().strip().toLowerCase(Locale.ROOT);
        Comparator<Seen> order = switch (s.sort()) {
            case VISITED -> Comparator.comparingInt((Seen v) -> -v.visitsThisWeek());
            case NEAR -> Comparator.comparingDouble(v -> s.away(v.portal()));
            case NAME -> Comparator.comparing(v -> v.portal().name().toLowerCase(Locale.ROOT));
            case NEWEST -> Comparator.comparing((Seen v) -> v.portal().placed()).reversed();
        };
        return s.list().stream().filter(v -> !v.portal().id().equals(s.here().id())).filter(s.filter()::shows)
            .filter(v -> wanted.isEmpty() || v.portal().name().toLowerCase(Locale.ROOT).contains(wanted) || v.portal().ownerName().toLowerCase(Locale.ROOT).contains(wanted))
            .sorted(order.thenComparing(v -> v.portal().name().toLowerCase(Locale.ROOT)).thenComparing(v -> v.portal().id())).toList();
    }

    static Seen find(State s, String id) { return s.list().stream().filter(v -> v.portal().id().equals(id)).findFirst().orElse(null); }

    /** The pad in the side panel: the chosen one while it is listed, else the first. */
    static Seen shown(State s, List<Seen> results) {
        return results.stream().filter(v -> v.portal().id().equals(s.selected())).findFirst().orElse(results.isEmpty() ? null : results.getFirst());
    }

    // ------------------------------------------------------------------------------------------------ drawing

    static void show(UICommandBuilder c, State s, Bind bind) {
        c.append(DOCUMENT);
        bind.on("#Close", "close");
        text(c, "#Here", "You are at " + s.here().name() + " in " + s.world());
        for (var tab : Tab.values()) {
            String at = "#Tab" + tab.ordinal();
            c.set(at + "On.Visible", s.tab() == tab);
            c.set(at + "Text.Style.TextColor", s.tab() == tab ? GOLD : MUTED);
            bind.on(at, "tab:" + tab.name());
        }
        boolean other = s.settings() != null && !s.settings().portal().id().equals(s.here().id());
        c.set("#Tab2.Visible", s.settings() != null);
        text(c, "#Tab2Text", other ? "Settings" : "This teleporter");
        c.set("#TravelPane.Visible", s.tab() == Tab.TRAVEL);
        c.set("#MinePane.Visible", s.tab() == Tab.MINE);
        c.set("#HerePane.Visible", s.tab() == Tab.SETTINGS);
        long mine = s.list().stream().filter(v -> v.link() == Link.OWN).count();
        text(c, "#Placed", "Yours: " + mine + " of " + s.limit() + " placed");
        for (int i = 0; i < s.limit(); i++) {
            c.append("#Pips", "EterniaMod/PortalPip.ui");
            colour(c, "#Pips[" + i + "].Background", i < mine ? GOLD : "#2c4548");
        }
        c.set("#Notice.Visible", !s.notice().isEmpty());
        text(c, "#NoticeText", s.notice());
        switch (s.tab()) {
            case TRAVEL -> travel(c, s, bind);
            case MINE -> mine(c, s, (int) mine, bind);
            case SETTINGS -> settings(c, s, bind);
        }
    }

    private static void travel(UICommandBuilder c, State s, Bind bind) {
        var results = results(s);
        var chosen = shown(s, results);
        boolean onMap = s.mapView() && s.map() != null;
        text(c, "#SortText", s.sort().label);
        bind.on("#Sort", "sort");
        c.set("#Views.Visible", s.map() != null);
        if (s.map() != null) {
            chip(c, "#Views", 0, "Pictures", "board", !onMap, 130, 46, "view:pictures", bind);
            chip(c, "#Views", 1, "Map", "worlds", onMap, 114, 46, "view:map", bind);
        }
        int i = 0;
        long all = s.list().stream().filter(v -> !v.portal().id().equals(s.here().id())).count();
        for (var f : Filter.values()) chip(c, "#Filters", i++, f == Filter.ALL ? "All " + all : f.label, f.icon, f == s.filter(), f.width, 42, "filter:" + f.name(), bind);

        c.set("#CardScroll.Visible", !onMap && !results.isEmpty());
        c.set("#NoCards.Visible", !onMap && results.isEmpty());
        c.set("#MapStage.Visible", onMap);
        text(c, "#NoCardsTitle", s.busy() && all == 0 ? "Loading" : all == 0 ? "No other teleporters yet" : "Nothing here matches");
        text(c, "#NoCardsText", s.busy() && all == 0 ? "One moment." : all == 0 ? "Step onto a teleporter once to find it. Ones owned by friends and guild members show up by themselves."
            : "Try another filter or search.");
        if (onMap) map(c, s, results, chosen, bind);
        else {
            int n = Math.min(results.size(), s.shown());
            for (i = 0; i < n; i++) {
                var seen = results.get(i); String at = "#Cards[" + i + "]";
                c.append("#Cards", "EterniaMod/PortalCard.ui");
                card(c, at, s, seen.portal(), seen, chosen == seen, bind);
            }
            c.set("#MoreRow.Visible", results.size() > n);
            bind.on("#ShowMore", "more");
        }
        c.set("#Detail.Visible", chosen != null);
        c.set("#NoDetail.Visible", chosen == null);
        if (chosen != null) detail(c, s, chosen, onMap, bind);
    }

    private static void detail(UICommandBuilder c, State s, Seen seen, boolean onMap, Bind bind) {
        var p = seen.portal();
        c.set("#DLand.AssetPath", PortalLand.picture(p.land(), true));
        c.set("#DItem.ItemId", item(p.item()));
        text(c, "#DName", p.name());
        text(c, "#DOwner", owner(seen));
        var kind = Filter.of(p.kind());
        c.set("#DKindIcon.Visible", kind != null);
        if (kind != null) icon(c, "#DKindIcon", kind.icon);
        text(c, "#DKind", kind == null ? "" : kind.label);
        text(c, "#DLink", switch (seen.link()) { case FRIEND -> "Your friend"; case GUILD -> "Guild mate"; case INVITED -> "You are invited"; case FOUND -> "You found this"; default -> ""; });
        c.set("#DLink.Style.TextColor", colour(seen.link()));
        text(c, "#DNote", p.note());
        text(c, "#DAway", PortalText.blocks(s.away(p)));
        text(c, "#DVisits", Integer.toString(seen.visitsThisWeek()));
        text(c, "#DPlaced", DAY.format(p.placed().atZone(ZoneOffset.UTC)));
        text(c, "#DThere", PortalText.there(s.there()));
        boolean own = seen.link() == Link.OWN;
        button(c, "#DGo", "Travel to " + p.name(), true, !s.busy(), "go:" + p.id(), bind);
        button(c, "#DSave", seen.saved() ? "Saved" : "Save", !own, !s.busy(), (seen.saved() ? "unsave:" : "save:") + p.id(), bind);
        button(c, "#DMap", "Show on map", s.map() != null && !onMap, true, "locate:" + p.id(), bind);
        button(c, "#DForget", sure(s, "forget:" + p.id(), "Forget"), seen.link() == Link.FOUND, !s.busy(), "forget:" + p.id(), bind);
        button(c, "#DReport", sure(s, "report:" + p.id(), "Report"), !own, !s.busy(), "report:" + p.id(), bind);
    }

    private static String sure(State s, String route, String label) { return s.confirm().equals(route) ? "Sure?" : label; }

    private static void map(UICommandBuilder c, State s, List<Seen> results, Seen chosen, Bind bind) {
        var area = s.map().area();
        c.set("#MapImage.Visible", s.map().picture() != null);
        if (s.map().picture() != null) c.set("#MapImage.AssetPath", s.map().picture());
        c.set("#MapNote.Visible", s.map().picture() == null);
        var pins = new ArrayList<>(results.stream().sorted(Comparator.comparingDouble(v -> s.away(v.portal()))).limit(PINS).toList());
        // The chosen one is drawn last, on top of its neighbours.
        if (chosen != null) { pins.remove(chosen); pins.add(chosen); }
        for (int i = 0; i < pins.size(); i++) {
            var seen = pins.get(i); var p = seen.portal(); String at = "#Pins[" + i + "]";
            var spot = area.spot(p.x() + .5, p.z() + .5);
            c.append("#Pins", "EterniaMod/PortalPin.ui");
            int left = clamp(spot.x() - PIN_WIDTH / 2, PortalMapArea.WIDTH - PIN_WIDTH), top = clamp(spot.y() - PIN_MIDDLE, PortalMapArea.HEIGHT - PIN_HEIGHT);
            // Near a side the icon moves within its box, so it still marks the right place.
            int shift = Math.max(-(PIN_WIDTH - 46) / 2, Math.min((PIN_WIDTH - 46) / 2, spot.x() - left - PIN_WIDTH / 2));
            c.setObject(at + ".Anchor", box(left, top, PIN_WIDTH, PIN_HEIGHT));
            c.setObject(at + " #NEdge.Anchor", box((PIN_WIDTH - 46) / 2 + shift, 0, 46, 46));
            colour(c, at + " #NEdge.Background", seen == chosen ? "#ffffff" : colour(seen.link()));
            c.set(at + " #NItem.ItemId", item(p.item()));
            String name = spot.beyond() ? PortalText.fit(p.name(), 13) + "  " + PortalText.blocks(s.away(p)).replace(" blocks", "") : p.name();
            int width = Math.min(PIN_WIDTH, name.length() * 8 + 18);
            c.setObject(at + " #NPlate.Anchor", box(clamp((PIN_WIDTH - width) / 2 + shift, PIN_WIDTH - width), 49, width, 22));
            text(c, at + " #NName", name);
            c.set(at + " #NName.Style.TextColor", seen == chosen ? TEXT : colour(seen.link()));
            bind.on(at, "pick:" + p.id());
        }
        var me = area.spot(s.x(), s.z());
        c.set("#You.Visible", true);
        c.setObject("#You.Anchor", box(clamp(me.x() - YOU / 2, PortalMapArea.WIDTH - YOU), clamp(me.y() - YOU / 2, PortalMapArea.HEIGHT - YOU), YOU, YOU));
    }

    private static void mine(UICommandBuilder c, State s, int placed, Bind bind) {
        text(c, "#MineTitle", "Your teleporters in " + s.world());
        text(c, "#MineCount", placed + " of " + s.limit() + " placed");
        int i = 0;
        for (var seen : s.list()) {
            if (seen.link() != Link.OWN) continue;
            var p = seen.portal(); String at = "#Mine[" + i++ + "]";
            c.append("#Mine", "EterniaMod/PortalMineCard.ui");
            card(c, at, s, p, seen, false, bind);
            boolean here = p.id().equals(s.here().id());
            c.set(at + " #CHere.Visible", here);
            button(c, at + " #CGo", "Travel", !here, !s.busy(), "go:" + p.id(), bind);
            button(c, at + " #CMore", "Settings", true, !s.busy(), "settings:" + p.id(), bind);
        }
        if (placed < s.limit()) slot(c, "#Mine", i++, PLAIN_ITEM, null, "Room for " + (s.limit() - placed) + " more", "Craft a Teleporter and place it anywhere in this world.");
        if (s.limit() < PortalPlacement.limit(Integer.MAX_VALUE)) slot(c, "#Mine", i, null, "Icons/lock.png", "Want even more?", "Record more memories in this world to raise your limit.");
        var saved = s.list().stream().filter(Seen::saved).toList();
        text(c, "#SavedCount", PortalText.count(saved.size(), "teleporter"));
        i = 0;
        for (var seen : saved) {
            var p = seen.portal(); String at = "#Saved[" + i++ + "]";
            c.append("#Saved", "EterniaMod/PortalMineCard.ui");
            card(c, at, s, p, seen, false, bind);
            boolean here = p.id().equals(s.here().id());
            c.set(at + " #CHere.Visible", here);
            button(c, at + " #CGo", "Travel", !here, !s.busy(), "go:" + p.id(), bind);
            button(c, at + " #CMore", "Remove", true, !s.busy(), "unsave:" + p.id(), bind);
        }
        slot(c, "#Saved", i, null, "Teleporters/Star.png", "Save the ones you like", "Press the star on any teleporter to keep it here, close at hand.");
        c.set("#Elsewhere.Visible", !s.elsewhere().isEmpty());
        text(c, "#ElsewhereText", s.elsewhere());
    }

    private static void slot(UICommandBuilder c, String list, int i, String item, String picture, String title, String text) {
        String at = list + "[" + i + "]";
        c.append(list, "EterniaMod/PortalSlot.ui");
        c.set(at + " #SItem.Visible", item != null);
        if (item != null) c.set(at + " #SItem.ItemId", item);
        c.set(at + " #SIcon.Visible", picture != null);
        if (picture != null) c.setObject(at + " #SIcon.Background", new PatchStyle(Value.of("EterniaMod/" + picture)));
        text(c, at + " #STitle", title);
        text(c, at + " #SText", text);
    }

    private static void settings(UICommandBuilder c, State s, Bind bind) {
        var set = s.settings(); var p = set.portal(); var looks = set.looks();
        c.set("#NameField.Value", looks.name());
        c.set("#NoteField.Value", looks.note());
        text(c, "#NameCount", "Up to " + com.hexvane.eterniamod.domain.PortalService.NAME_MAX + " letters");
        text(c, "#NoteCount", "Up to " + com.hexvane.eterniamod.domain.PortalService.NOTE_MAX + " letters");
        int i = 0;
        for (var f : Filter.values()) if (f.kind != null) chip(c, "#Kinds", i++, f.label, f.icon, f.kind == looks.kind(), 160, 46, "kind:" + f.kind.name(), bind);
        var items = new ArrayList<>(ITEMS);
        // An item from the player's hand takes the last place.
        if (!items.contains(item(looks.item()))) items.set(items.size() - 1, looks.item());
        for (i = 0; i < items.size(); i++) {
            String at = "#Items[" + i + "]";
            c.append("#Items", "EterniaMod/PortalItem.ui");
            c.set(at + " #IItem.ItemId", items.get(i));
            c.set(at + " #IOn.Visible", items.get(i).equals(item(looks.item())));
            bind.on(at, "item:" + items.get(i));
        }
        button(c, "#UseHand", "Use the item in my hand", true, !s.busy(), "hand", bind);
        button(c, "#SaveLooks", "Save changes", true, !s.busy(), "looks", bind);
        for (var who : Who.values()) {
            String at = "#Who" + who.ordinal(); boolean on = p.who() == who;
            c.set(at + "On.Visible", on);
            c.set(at + "Chosen.Visible", on);
            c.set(at + "Name.Style.TextColor", on ? GOLD : TEXT);
            c.set(at + ".Disabled", s.busy());
            bind.on(at, "who:" + who.name());
        }
        text(c, "#AllowCount", PortalText.count(set.allowed().size(), "player"));
        button(c, "#AllowAdd", "Allow", true, !s.busy(), "allow", bind);
        for (i = 0; i < set.allowed().size(); i++) {
            var person = set.allowed().get(i); String at = "#Allowed[" + i + "]";
            c.append("#Allowed", "EterniaMod/PortalPerson.ui");
            text(c, at + " #QLetter", letter(person.name()));
            text(c, at + " #QName", PortalText.fit(person.name(), 28));
            button(c, at + " #QRemove", "Remove", true, !s.busy(), "disallow:" + person.id(), bind);
        }
        c.append("#Preview", "EterniaMod/PortalCard.ui");
        var draft = new Portal(p.id(), p.world(), p.x(), p.y(), p.z(), p.owner(), p.ownerName(), looks.name(), p.who(), p.allowed(), p.placed(), looks.note(), looks.kind(), looks.item(), p.land());
        card(c, "#Preview[0]", s, draft, new Seen(draft, Link.NONE, false, set.visits().total()), false, null);
        text(c, "#WeekTotal", Integer.toString(set.visits().total()));
        int most = Math.max(5, Collections.max(set.visits().days()));
        for (i = 0; i < set.visits().days().size(); i++) {
            int n = set.visits().days().get(i), high = n * BAR / most;
            c.setObject("#BarGap" + i + ".Anchor", tall(BAR - high + 2, false));
            c.setObject("#Bar" + i + ".Anchor", tall(Math.max(1, high), true));
            text(c, "#BarCount" + i, Integer.toString(n));
            text(c, "#BarDay" + i, set.visits().today().minusDays(set.visits().days().size() - 1L - i).getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
        }
        c.set("#NoVisitors.Visible", set.last().isEmpty());
        for (i = 0; i < Math.min(3, set.last().size()); i++) {
            var v = set.last().get(i); String at = "#Visitors[" + i + "]";
            c.append("#Visitors", "EterniaMod/PortalVisitor.ui");
            text(c, at + " #VLetter", letter(v.name()));
            text(c, at + " #VName", PortalText.fit(v.name(), 22));
            text(c, at + " #VWhen", PortalText.ago(v.at(), s.now()));
        }
    }

    /** {@code bind} is null for the preview, which cannot be pressed. */
    private static void card(UICommandBuilder c, String at, State s, Portal p, Seen seen, boolean on, Bind bind) {
        boolean own = p.ownedBy(s.player());
        c.set(at + " #CLand.AssetPath", PortalLand.picture(p.land(), false));
        c.set(at + " #CItem.ItemId", item(p.item()));
        var kind = Filter.of(p.kind());
        c.set(at + " #CKind.Visible", kind != null);
        if (kind != null) icon(c, at + " #CKindIcon", kind.icon);
        text(c, at + " #CName", p.name());
        c.set(at + " #CName.Style.TextColor", on ? GOLD : TEXT);
        text(c, at + " #COwner", bind == null ? p.ownerName().isBlank() ? "" : "by " + p.ownerName() : owner(seen));
        text(c, at + " #CAway", bind == null || p.id().equals(s.here().id()) ? "" : PortalText.blocks(s.away(p)));
        text(c, at + " #CVisits", PortalText.visits(seen.visitsThisWeek()));
        text(c, at + " #CLink", switch (seen.link()) { case FRIEND -> "Friend"; case GUILD -> "Guild"; case INVITED -> "Invited"; case FOUND -> "Found"; default -> ""; });
        c.set(at + " #CLink.Style.TextColor", colour(seen.link()));
        c.set(at + " #COn.Visible", on);
        c.set(at + " #CStar.Visible", bind != null && !own);
        c.setObject(at + " #CStarIcon.Background", new PatchStyle(Value.of("EterniaMod/Teleporters/" + (seen.saved() ? "Star" : "StarOff") + ".png")));
        if (bind == null) return;
        bind.on(at + " #CPick", "pick:" + p.id());
        if (!own) bind.on(at + " #CStar", (seen.saved() ? "unsave:" : "save:") + p.id());
    }

    private static void chip(UICommandBuilder c, String list, int i, String label, String icon, boolean on, int width, int height, String route, Bind bind) {
        String at = list + "[" + i + "]";
        c.append(list, on ? "EterniaMod/PortalChipOn.ui" : "EterniaMod/PortalChip.ui");
        var a = new Anchor(); a.setWidth(Value.of(width)); a.setHeight(Value.of(height)); a.setRight(Value.of(8));
        // A row centres its buttons by this gap; only a list that wraps needs one below.
        if (list.equals("#Kinds") || list.equals("#Filters")) a.setBottom(Value.of(8));
        c.setObject(at + ".Anchor", a);
        c.set(at + " #PChipIcon.Visible", icon != null);
        if (icon != null) icon(c, at + " #PChipIcon", icon);
        text(c, at + " #PChipText", label);
        bind.on(at, route);
    }

    private static void button(UICommandBuilder c, String selector, String label, boolean visible, boolean enabled, String route, Bind bind) {
        text(c, selector, label); c.set(selector + ".Visible", visible); c.set(selector + ".Disabled", !enabled);
        if (visible) bind.on(selector, route);
    }

    private static String owner(Seen seen) {
        if (seen.link() == Link.OWN) return "Your teleporter";
        return seen.portal().ownerName().isBlank() ? "No owner" : "by " + seen.portal().ownerName();
    }

    private static String colour(Link link) { return switch (link) { case FRIEND, INVITED -> "#8fb8e8"; case GUILD -> "#a9d18e"; case OWN -> YOURS; default -> GOLD; }; }
    static String item(String id) { return id == null || id.isEmpty() ? PLAIN_ITEM : id; }
    private static String letter(String name) { return name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.ROOT); }
    private static int clamp(int at, int max) { return Math.max(0, Math.min(max, at)); }
    private static void text(UICommandBuilder c, String selector, String text) { c.set(selector + ".TextSpans", Message.raw(text)); }
    private static void icon(UICommandBuilder c, String selector, String name) { c.setObject(selector + ".Background", new PatchStyle(Value.of("EterniaMod/Icons/" + name + ".png"))); }
    private static void colour(UICommandBuilder c, String property, String colour) { c.setObject(property, new PatchStyle().setColor(Value.of(colour))); }

    private static Anchor box(int left, int top, int width, int height) {
        var a = new Anchor(); a.setLeft(Value.of(left)); a.setTop(Value.of(top)); a.setWidth(Value.of(width)); a.setHeight(Value.of(height)); return a;
    }
    private static Anchor tall(int height, boolean inset) {
        var a = new Anchor(); a.setHeight(Value.of(height)); if (inset) { a.setLeft(Value.of(10)); a.setRight(Value.of(10)); } return a;
    }
}
