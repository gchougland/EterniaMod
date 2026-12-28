package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.domain.PortalService;
import com.hexvane.eterniamod.domain.PortalService.*;
import com.hexvane.eterniamod.portals.PortalScreen.*;
import com.hexvane.eterniamod.ui.PageChanges;
import com.hexvane.eterniamod.worldborder.WorldBorders;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Draws the teleporter screen's own commands for made up players and writes them as render cases. Runs in its own JVM. */
public final class PortalScenes {
    private static final String PROJECT = "_worktrees/EterniaMod-claude";
    static final Instant NOW = Instant.parse("2026-12-27T18:00:00Z");
    static final UUID ME = new UUID(0, 1), PIP = new UUID(0, 2), DUSTY = new UUID(0, 3), WREN = new UUID(0, 4), OLD = new UUID(0, 5);

    static Portal pad(int x, int z, UUID owner, String ownerName, String name, Who who, Kind kind, String item, String land, String note, int daysAgo) {
        return new Portal(PortalService.id("Wildlands", x, 80, z), "Wildlands", x, 80, z, owner, ownerName, name, who, Set.of(), NOW.minus(Duration.ofDays(daysAgo)), note, kind, item, land);
    }

    static List<Seen> list() {
        var out = new ArrayList<Seen>();
        out.add(new Seen(pad(-420, 260, ME, "Mira", "Lake Dock", Who.FOUND, Kind.TOWN, "Deco_Lantern", "coast", "Fishing spot and a small inn.", 40), Link.OWN, false, 12));
        out.add(new Seen(pad(900, -700, ME, "Mira", "Copper Hill", Who.FRIENDS, Kind.MINE, "Ore_Copper", "mountain", "", 12), Link.OWN, false, 3));
        out.add(new Seen(pad(300, 80, PIP, "Pip", "Minecart Station", Who.FOUND, Kind.TOWN, "Rail_Kart", "autumn", "Take a cart to the river towns. Bring your own rails!", 20), Link.FRIEND, true, 48));
        out.add(new Seen(pad(1100, 500, DUSTY, "DustyPick", "Thorium Pit With A Name", Who.FOUND, Kind.MINE, "Tool_Pickaxe_Thorium", "desert", "Deep. Bring torches.", 8), Link.GUILD, false, 31));
        out.add(new Seen(pad(-1500, -900, WREN, "Wren", "Frost Bakery", Who.FOUND, Kind.SHOP, "Food_Bread", "snow", "Bread, pies and warm rooms.", 3), Link.FOUND, true, 1));
        out.add(new Seen(pad(2900, 100, WREN, "Wren", "Far Farm", Who.FOUND, Kind.FARM, "", "plains", "", 2), Link.FOUND, false, 0));
        out.add(new Seen(pad(-900, 1100, null, "", "Old teleporter", Who.FOUND, null, "", "", "", 90), Link.FOUND, false, 0));
        out.add(new Seen(pad(150, -300, OLD, "Tamsin", "Bowyer's Blind", Who.CHOSEN, Kind.HUNT, "Weapon_Sword_Iron", "forest", "", 5), Link.INVITED, false, 7));
        out.add(new Seen(pad(-150, -1250, OLD, "Tamsin", "Glass Garden", Who.FOUND, Kind.BUILD, "Rock_Gem_Diamond", "river", "", 5), Link.FOUND, false, 9));
        return out;
    }

    static List<Seen> many(int n) {
        var out = new ArrayList<>(list());
        for (int i = 0; i < n; i++) out.add(new Seen(pad((i * 379) % 4000 - 2000, (i * 211) % 2600 - 1300, WREN, "Wren", "Stop " + i, Who.FOUND, Kind.values()[i % 6], "", "plains", "", i % 60), Link.FOUND, false, i % 5));
        return out;
    }

    static MapView map(String picture) { return new MapView(PortalMapArea.of(new WorldBorders.Border(0, 0, 1500)), picture); }

    static State state(Tab tab, List<Seen> list, boolean onMap, MapView map) {
        var here = pad(-420, 260, ME, "Mira", "Lake Dock", Who.FOUND, Kind.TOWN, "Deco_Lantern", "coast", "Fishing spot and a small inn.", 40);
        var visits = new Visits(LocalDate.of(2026, 12, 27), List.of(4, 2, 0, 9, 14, 6, 13), List.of());
        var settings = new Settings(here, Looks.of(here), List.of(new Person(PIP, "Pip"), new Person(WREN, "Wren")), visits,
            List.of(new PortalScreen.Visitor("Pip", NOW.minusSeconds(240)), new PortalScreen.Visitor("DustyPick", NOW.minusSeconds(7400)), new PortalScreen.Visitor("Wren", NOW.minusSeconds(100000))));
        return new State(ME, tab, here, "Wildlands", -419, 262, list, "You can also use 6 teleporters in Frostreach. Go to that world to use them.", 4, Filter.ALL, Sort.VISITED, "", onMap,
            PortalScreen.STEP, "", List.of("Pip", "Wren", "Tamsin"), settings, map, "", "", false, NOW);
    }

    static State change(State s, Filter filter, String search, String selected, String notice, boolean busy, Settings settings) {
        return new State(s.player(), s.tab(), s.here(), s.world(), s.x(), s.z(), s.list(), s.elsewhere(), s.limit(), filter, s.sort(), search, s.mapView(), s.shown(), selected, s.there(), settings, s.map(), s.confirm(), notice, busy, s.now());
    }

    static Map<String, State> scenes() {
        var out = new LinkedHashMap<String, State>();
        var travel = state(Tab.TRAVEL, list(), false, map("x"));
        out.put("travel", travel);
        out.put("travel-many", state(Tab.TRAVEL, many(150), false, map("x")));
        out.put("travel-notice", change(travel, Filter.FOUND, "", list().get(4).portal().id(), "Taken off your saved teleporters.", false, travel.settings()));
        out.put("travel-none", change(travel, Filter.ALL, "zzz", "", "", false, null));
        out.put("travel-new", state(Tab.TRAVEL, list().subList(0, 1), false, null));
        out.put("travel-busy", change(travel, Filter.ALL, "", "", "", true, travel.settings()));
        out.put("map", change(state(Tab.TRAVEL, list(), true, map("EterniaMod/Teleporters/preview.png")), Filter.ALL, "", list().get(3).portal().id(), "", false, null));
        out.put("map-empty", state(Tab.TRAVEL, list(), true, map(null)));
        out.put("map-many", state(Tab.TRAVEL, many(300), true, map("EterniaMod/Teleporters/preview.png")));
        out.put("mine", state(Tab.MINE, list(), false, map("x")));
        out.put("settings", state(Tab.SETTINGS, list(), false, map("x")));
        var quiet = travel.settings();
        out.put("settings-new", change(state(Tab.SETTINGS, list(), false, map("x")), Filter.ALL, "", "", "", false, new Settings(quiet.portal(), new Looks("Lake Dock", "", null, "Tool_Hatchet_Iron"), List.of(),
            new Visits(LocalDate.of(2026, 12, 27), Collections.nCopies(7, 0), List.of()), List.of())));
        return out;
    }

    static UICommandBuilder draw(State s) {
        var c = new UICommandBuilder();
        var pressed = new HashSet<String>();
        PortalScreen.show(c, s, (selector, route) -> { if (!pressed.add(selector)) throw new AssertionError("Bound twice: " + selector); });
        return c;
    }

    public static void main(String[] args) throws Exception {
        try { writeAll(Path.of(args[0])); }
        catch (Throwable failed) {
            var text = new java.io.StringWriter(); failed.printStackTrace(new java.io.PrintWriter(text));
            Files.writeString(Path.of(args[1]), text.toString()); System.exit(1);
        }
        System.exit(0);
    }

    static void writeAll(Path dir) throws Exception {
        Files.createDirectories(dir);
        var drawn = new LinkedHashMap<String, UICommandBuilder>();
        scenes().forEach((name, s) -> drawn.put(name, draw(s)));
        // Within a tab nothing may redraw the page, or its scroll bars jump and typed text is lost.
        for (String tab : List.of("travel map", "mine", "settings")) {
            var same = new LinkedHashMap<String, UICommandBuilder>();
            drawn.forEach((name, c) -> { if (List.of(tab.split(" ")).contains(name.split("-")[0])) same.put(name, c); });
            var redrawn = PageChanges.redrawn(same);
            if (!redrawn.isEmpty()) throw new AssertionError(String.join("\n", redrawn));
        }
        var json = new StringBuilder("{\n \"cases\": [\n"); int i = 0;
        for (var e : drawn.entrySet()) json.append(i++ == 0 ? "" : ",\n").append("  {\n   \"name\": \"teleporters: ").append(e.getKey().replace('-', ' ')).append("\",\n   \"steps\": [ {\n    \"tool\": \"ui_render\",\n    \"name\": \"").append(e.getKey())
            .append("\",\n    \"arguments\": {\n     \"root\": \"projects\",\n     \"path\": \"").append(PROJECT).append("/src/main/resources/Common/UI/Custom/EterniaMod/PortalPage.ui\",\n     \"crop\": \"page\",\n     \"output\": \"")
            .append(PROJECT).append("/build/portal-scenes/").append(e.getKey()).append(".png\",\n     \"commands\": ").append(commands(e.getValue())).append("\n    },\n    \"expect\": { \"valid\": true }\n   } ]\n  }");
        Files.writeString(dir.resolve("portal-page.test.json"), json.append("\n ]\n}\n").toString(), StandardCharsets.UTF_8);
    }

    /** The document is opened by the render itself, so its own append is left out. */
    private static String commands(UICommandBuilder c) {
        var out = new StringBuilder("["); boolean first = true;
        for (var cmd : c.getCommands()) {
            if (PortalScreen.DOCUMENT.equals(cmd.text)) continue;
            out.append(first ? "\n      " : ",\n      ").append("{\"type\": \"").append(cmd.type.name()).append('"'); first = false;
            if (cmd.selector != null) out.append(", \"selector\": ").append(quote(cmd.selector));
            if (cmd.text != null) out.append(", \"text\": ").append(quote(cmd.text));
            if (cmd.data != null) out.append(", \"data\": ").append(cmd.data);
            out.append('}');
        }
        return out.append("\n     ]").toString();
    }
    private static String quote(String s) { return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"'; }
}
