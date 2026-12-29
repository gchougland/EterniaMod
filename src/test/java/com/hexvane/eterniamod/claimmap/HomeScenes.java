package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.claimmap.HomeLogic.Step;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.HexRelocation;
import com.hexvane.eterniamod.pathtool.SplineGeometry;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hexvane.eterniamod.ui.CurrencyUi;
import com.hexvane.eterniamod.wildland.WildLandIndex;
import com.hexvane.eterniamod.wildland.WildLandSettings;
import com.hexvane.eterniamod.wildland.WildPerm;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Test worlds for the Home map: a curved high street with a crossing, a plaza, a river, plots of every kind, and an
 * empty edge of the world. Terrain tiles are painted procedurally in the world map's own format (32 pixels a chunk).
 * {@link #writeAll} writes each scenario's real picture (ClaimMapRenderer) and the exact commands the page sends
 * (HomeScreen through HomeLogic) as a test case for the Hytale MCP {@code ui_render}.
 *
 * <p>To redraw {@code notes/pictures/home}: run the unit tests, copy {@code build/home-scenes/home.test.json} to
 * {@code tests/hytale/} and {@code build/home-scenes/*.png} to {@code Common/Icons/ItemsGenerated/}, delete the old
 * pictures (the renderer keeps ones that exist), run the {@code home} test file with the Hytale MCP, then remove the
 * {@code EterniaMod_ClaimMap_preview_*.png} copies again so they never ship.
 */
final class HomeScenes {
    static final HexLattice L = com.hexvane.eterniamod.hexplots.TestLattices.CLASSIC;
    static final String PROJECT = "_worktrees/EterniaMod-claude";
    static final String GUILD_NAME = "The Fellowship of the Northern Wildflower Meadows";

    record World(HexLandView view, ClaimMapGeometry window, UUID me, UUID myGuild, UUID myPlot, HexCoord frontage,
                 HexCoord neighbour, HexCoord streetCell, HexCoord far, List<PlotRect> roads, double playerX, double playerZ,
                 Map<UUID, String> names, ClaimMapRenderer.TileSource tiles) {}

    private HomeScenes() {}

    /** A busy high street: every state on screen. */
    static World street() {
        double px = 182, pz = 64;
        List<PlotRect> roads = new ArrayList<>();
        // High street running east and west with a gentle bend, and a lane crossing it north to south.
        roads.addAll(curve(-280, 600, t -> 18 + 9 * Math.sin(t / 120.0), true));
        roads.addAll(curve(-280, 460, t -> 172 + 14 * Math.sin(t / 90.0), false));
        PlotRect plaza = new PlotRect(150, -4, 46, 44);
        Set<HexCoord> street = HexClaimRules.streetCells(L, roads, List.of(plaza));
        List<PlotRect> drawn = new ArrayList<>(roads);
        drawn.add(plaza);

        ClaimMapGeometry window = ClaimMapGeometry.centredOn(L, px, pz);
        HexCoord home = L.cellAt((int) px, (int) pz);
        UUID me = new UUID(1, 1), myGuild = new UUID(2, 2), otherGuild = new UUID(3, 3), bramble = new UUID(4, 4), wren = new UUID(5, 5), longName = new UUID(6, 6);
        Map<UUID, String> names = new HashMap<>();
        names.put(bramble, "Bramble");
        names.put(wren, "Wren");
        names.put(longName, "Sir Bartholomew Thistlewhistle the Third");
        names.put(myGuild, "Lanterns");
        names.put(otherGuild, GUILD_NAME);

        Set<HexCoord> taken = new HashSet<>(street);
        List<HexLandView.PlotInfo> plots = new ArrayList<>();
        // Another guild's estate (flower) north west, my guild's estate north east, a member plot beside it.
        Set<HexCoord> west = place(window, taken, Set.copyOf(HexCoord.disk(HexCoord.ORIGIN, 1)), home.plus(new HexCoord(-3, -3)), street);
        plots.add(new HexLandView.PlotInfo(new UUID(10, 1), HexLandView.OwnerKind.GUILD, otherGuild, otherGuild, PlotCells.of(L, west)));
        Set<HexCoord> east = place(window, taken, Set.copyOf(HexCoord.disk(HexCoord.ORIGIN, 1)), home.plus(new HexCoord(3, -4)), street);
        plots.add(new HexLandView.PlotInfo(new UUID(10, 2), HexLandView.OwnerKind.GUILD, myGuild, myGuild, PlotCells.of(L, east)));
        Set<HexCoord> member = place(window, taken, Set.of(HexCoord.ORIGIN), home.plus(new HexCoord(5, -3)), null);
        plots.add(new HexLandView.PlotInfo(new UUID(10, 3), HexLandView.OwnerKind.PLAYER, wren, myGuild, PlotCells.of(L, member)));
        // Neighbours along the street.
        Set<HexCoord> brambles = place(window, taken, Set.of(HexCoord.ORIGIN), home.plus(new HexCoord(-2, 1)), street);
        plots.add(new HexLandView.PlotInfo(new UUID(10, 4), HexLandView.OwnerKind.PLAYER, bramble, null, PlotCells.of(L, brambles)));
        Set<HexCoord> knight = place(window, taken, Set.of(HexCoord.ORIGIN, new HexCoord(1, 0), new HexCoord(0, 1)), home.plus(new HexCoord(-4, 3)), street);
        plots.add(new HexLandView.PlotInfo(new UUID(10, 5), HexLandView.OwnerKind.PLAYER, longName, null, PlotCells.of(L, knight)));
        // My own plot (shown in expand scenarios; in claim scenarios "me" is a newcomer, so it is someone else's).
        Set<HexCoord> mine = place(window, taken, Set.of(HexCoord.ORIGIN, new HexCoord(1, 0), new HexCoord(0, 1)), home.plus(new HexCoord(1, 2)), street);
        UUID myPlot = new UUID(10, 6);
        plots.add(new HexLandView.PlotInfo(myPlot, HexLandView.OwnerKind.PLAYER, me, null, PlotCells.of(L, mine)));
        // Someone is claiming two cells right now; builders hold one more.
        Set<HexCoord> reserved = place(window, taken, Set.of(HexCoord.ORIGIN, new HexCoord(1, 0)), home.plus(new HexCoord(3, 0)), street);
        Set<HexCoord> blocked = place(window, taken, Set.of(HexCoord.ORIGIN), home.plus(new HexCoord(-1, 4)), null);

        var view = new HexLandView("hub", L, street, blocked, reserved, plots);
        HexCoord frontage = nearest(window, home, c -> !taken.contains(c) && view.isFrontage(c) && view.isFree(c));
        HexCoord far = nearest(window, home.plus(new HexCoord(-1, 4)), c -> !taken.contains(c) && view.isFree(c) && !view.isFrontage(c));
        HexCoord streetCell = nearest(window, home, street::contains);
        return new World(view, window, me, myGuild, myPlot, frontage, brambles.iterator().next(), streetCell, far, drawn, px, pz, names,
            terrain(drawn, Integer.MAX_VALUE));
    }

    /** The empty edge of the world: no roads, no plots, and no map past the eastern edge. */
    static World edge() {
        double px = 2950, pz = -1200;
        ClaimMapGeometry window = ClaimMapGeometry.centredOn(L, px, pz);
        var view = new HexLandView("wilds", L, Set.of(), Set.of(), Set.of(), List.of());
        HexCoord here = L.cellAt((int) px, (int) pz);
        return new World(view, window, new UUID(1, 1), null, null, null, null, null, here, List.of(), px, pz, Map.of(),
            terrain(List.of(), 3000 / 32));
    }

    // ------------------------------------------------------------------------------------------------------------
    // What the player owns on that street
    // ------------------------------------------------------------------------------------------------------------

    static final String CABIN = "eternia:house/starter_cabin", COTTAGE = "eternia:house/stone_cottage";
    static final HomeAccount.House FIRST = new HomeAccount.House(new UUID(70, 1), CABIN), SECOND = new HomeAccount.House(new UUID(70, 2), COTTAGE);

    static HousingService.Property plot(Owner owner, UUID id, HousingService.State state, PlotCells cells, String name) {
        return new HousingService.Property(new HousingService.Slot(owner, id, state, null, 1, null, null),
            HousingService.ClaimLocation.ofCells("hub", cells, HousingService.ClaimScope.PUBLIC, null, true), name);
    }

    static HomeAccount.Owned owned(Owner owner, List<HousingService.Property> plots, Map<UUID, List<HomeAccount.House>> houses, long house, long production, long crowns, boolean larger) {
        return new HomeAccount.Owned(owner, plots, houses, false, 2, 0, new HexCounts.Count(house, production), crowns, 5_000, 0, larger, true, true, true, true, true);
    }

    static HomeAccount newcomer(World w) {
        return new HomeAccount(w.me(), owned(Owner.player(w.me()), List.of(), Map.of(), 0, 0, 0, false), null, null, 0, null, Set.of());
    }

    /** Someone with the teal plot on the street, a packed plot, and a guild with one plot. */
    static HomeAccount settled(World w, long house, long production) {
        Owner me = Owner.player(w.me()), guild = Owner.guild(w.myGuild());
        var here = plot(me, w.myPlot(), HousingService.State.ACTIVE, w.view().plots().get(w.myPlot()).cells(), "Rosewater Cottage");
        var guildPlot = plot(guild, new UUID(10, 2), HousingService.State.ACTIVE, w.view().plots().get(new UUID(10, 2)).cells(), null);
        return new HomeAccount(w.me(), owned(me, List.of(here), Map.of(w.myPlot(), List.of(FIRST)), house, production, 4_250, false),
            owned(guild, List.of(guildPlot), Map.of(), 1, 2, 8_000, false), "Lanterns", 6, w.myPlot(), Set.of(me.key()));
    }

    static HomeAccount withTwoHouses(HomeAccount a, UUID plot) {
        var o = a.mine();
        return new HomeAccount(a.player(), owned(o.owner(), o.plots(), Map.of(plot, List.of(FIRST, SECOND)), 3, 5, o.crowns(), o.larger()), a.guild(), a.guildName(), 6, plot, Set.of());
    }

    /** {@link #settled} with the plot packed. */
    static HomeAccount packed(World w, PlotCells cells) {
        Owner me = Owner.player(w.me());
        var plot = plot(me, w.myPlot(), HousingService.State.PACKED, cells, "Rosewater Cottage");
        return new HomeAccount(w.me(), owned(me, List.of(plot), Map.of(w.myPlot(), List.of(FIRST)), 1, 0, 300, false), null, null, 0, null, Set.of());
    }

    /** The plot's hexes with the first one a house and the rest production. */
    static PlotRoles roles(PlotCells cells) {
        var wanted = new HashMap<HexCoord, Role>();
        for (HexCoord c : cells.cells()) wanted.put(c, Role.PRODUCTION);
        var first = PlotCells.of(cells.lattice(), List.of(cells.cells().getFirst()));
        return PlotRoles.resolve(cells, PlotRoles.resolve(first, "", Set.of(), null).text(), Set.of(), wanted);
    }

    static HomeLand land(World w, Set<HexCoord> wild, Set<HexCoord> spots) {
        var plots = new HashMap<UUID, HomeLand.Plot>();
        for (UUID id : List.of(w.myPlot(), new UUID(10, 2))) {
            var info = w.view().plots().get(id);
            if (info == null) continue;
            var roles = roles(info.cells());
            var cells = info.cells().cells();
            plots.put(id, new HomeLand.Plot(roles, Map.of(cells.getFirst(), List.of(CABIN)), Map.of(cells.getLast(), Map.of("eternia:prop/station_farmer", 1, "eternia:prop/station_miner", 1))));
        }
        return new HomeLand("hub", "Housing Meadows", w.window(), w.view(), plots, wild, spots, false, false, w.roads(), false, Map.of(), Set.of());
    }

    static HomeLogic.State state(World w, HomeAccount account, boolean guild, HomeLogic.Step step, UUID plot, boolean production, HexCoord selected) {
        return state(w, land(w, Set.of(), Set.of()), account, guild, step, plot, production, selected, 0, null);
    }

    static HomeLogic.State state(World w, HomeLand land, HomeAccount account, boolean guild, HomeLogic.Step step, UUID plot, boolean production, HexCoord selected,
            int option, Set<HexCoord> custom) {
        return new HomeLogic.State(account, guild, step, plot, production, selected, option, custom, 3, land, "hub", null, false, false, false, null, false,
            HomeWild.People.NONE, w.names()::get, id -> "Housing Meadows", Set.of("hub", "meadows2"), FIRST.instance());
    }

    /** Land around the middle of an adventure world, with a neighbour close by. */
    static HomeLand wilds(World w) {
        var g = ClaimMapGeometry.centredOn(WildLandSettings.DEFAULTS.lattice(), w.playerX(), w.playerZ());
        HexCoord home = g.cellAtPixel(g.pixelWidth() / 2.0, g.pixelHeight() / 2.0);
        var claims = new HashMap<HexCoord, WildLandIndex.Land>();
        var mine = new WildLandIndex.Land(new UUID(20, 1), "wilds", Owner.player(w.me()), "Mira", Set.of(home, home.neighbor(0)),
            Map.of(new UUID(5, 5).toString(), java.util.EnumSet.of(WildPerm.BUILD, WildPerm.USE)), Map.of());
        var other = new WildLandIndex.Land(new UUID(20, 2), "wilds", Owner.player(new UUID(4, 4)), "Bramble", Set.of(home.plus(new HexCoord(-4, 1))), Map.of(), Map.of());
        for (var land : List.of(mine, other)) for (var c : land.cells()) claims.put(c, land);
        return new HomeLand("wilds", "Adventure One", g, null, Map.of(), Set.of(), Set.of(), false, false, List.of(), true, claims, Set.of());
    }

    static HomeLogic.State wild(World w, HomeLogic.Step step, HexCoord selected) {
        var people = new HomeWild.People(Map.of(new UUID(5, 5).toString(), "Wren"), Map.of(new UUID(6, 6).toString(), "Thistle"), new UUID(5, 5).toString());
        return new HomeLogic.State(settled(w, 3, 5), false, step, null, false, selected, 0, null, 1, wilds(w), "wilds", "Adventure One", false, false, false, null, false,
            people, w.names()::get, id -> "Housing Meadows", Set.of("hub", "meadows2"), FIRST.instance());
    }

    static String picturePath(String scene) { return "Icons/ItemsGenerated/EterniaMod_ClaimMap_preview_" + scene + ".png"; }

    // ------------------------------------------------------------------------------------------------------------

    record Scene(String name, String title, HomeLogic.State state) {}

    static List<Scene> scenes() {
        World s = street(), e = edge(), fresh = withoutMine(s);
        var out = new ArrayList<Scene>();
        var mine = s.myPlot();
        var rich = settled(s, 3, 5);
        out.add(new Scene("01-home", "a plot with a house", state(s, rich, false, Step.PLOT, mine, true, null)));
        HexCoord grow = HomeLogic.growth(state(s, rich, false, Step.PLACE, mine, true, null), Role.PRODUCTION).iterator().next();
        out.add(new Scene("02-place", "placing a production hex", state(s, rich, false, Step.PLACE, mine, true, grow)));
        out.add(new Scene("03-pick-up", "a production hex pressed", state(s, rich, false, Step.HEX, mine, true, s.view().plots().get(mine).cells().cells().getLast())));
        out.add(new Scene("04-buy", "getting more hexes", state(s, rich, false, Step.BUY, mine, true, null)));
        out.add(new Scene("05-new", "a second plot", state(s, rich, false, Step.NEW, mine, true, s.frontage())));
        var shape = s.view().plots().get(mine).cells();
        var spots = HexRelocation.destinations(fresh.view().land(), HexClaimRules.Kind.PUBLIC, shape, Set.of(), L.cellAt((int) s.playerX(), (int) s.playerZ()), 7, 60, c -> true);
        var all = new HashSet<HexCoord>();
        spots.forEach(p -> all.addAll(p.cells()));
        out.add(new Scene("06-set-down", "setting a packed plot down", state(fresh, land(fresh, Set.of(), all), packed(s, shape), false, Step.DOWN, mine, false,
            spots.getFirst().cells().iterator().next(), 0, null)));
        var stuck = settled(s, 0, 0);
        var broken = new HomeAccount(s.me(), new HomeAccount.Owned(stuck.mine().owner(), stuck.mine().plots(), stuck.mine().houses(), true, 0, 0,
            HexCounts.Count.NONE, 0, 0, 0, false, true, true, true, true, true), null, null, 0, null, Set.of());
        out.add(new Scene("07-fix", "something is out of place", state(s, broken, false, Step.PLOT, mine, false, null)));
        out.add(new Scene("08-guild", "a guild's plot", state(s, rich, true, Step.PLOT, new UUID(10, 2), true, null)));
        out.add(new Scene("09-first", "no plot yet", state(fresh, newcomer(s), false, Step.NEW, null, false, s.frontage())));
        out.add(new Scene("10-neighbour", "a neighbour's land", state(s, rich, false, Step.LOOK, mine, false, s.view().plots().get(new UUID(10, 1)).cells().cells().getFirst())));
        out.add(new Scene("11-rename", "naming a plot", state(s, rich, false, Step.RENAME, mine, false, null)));
        out.add(new Scene("12-move", "moving a plot", state(s, rich, false, Step.MOVE, mine, false, null)));
        out.add(new Scene("13-pack-house", "packing the house", state(s, rich, false, Step.PACK_HOUSE, mine, false, null)));
        out.add(new Scene("13-two-houses", "a plot with two houses", state(s, withTwoHouses(rich, mine), false, Step.PLOT, mine, true, null)));
        var g = wilds(s).map();
        HexCoord home = g.cellAtPixel(g.pixelWidth() / 2.0, g.pixelHeight() / 2.0);
        out.add(new Scene("14-wild", "land in an adventure world", wild(s, Step.LAND, null)));
        out.add(new Scene("15-wild-add", "adding a hex in an adventure world", wild(s, Step.LAND, home.neighbor(1))));
        out.add(new Scene("16-wild-release", "giving a hex up", wild(s, Step.LAND, home)));
        out.add(new Scene("17-friends", "who shares the land", wild(s, Step.FRIENDS, null)));
        out.add(new Scene("18-friend", "what a friend may do", wild(s, Step.FRIEND, null)));
        out.add(new Scene("19-add-friend", "sharing with someone new", wild(s, Step.ADD_FRIEND, null)));
        out.add(new Scene("20-give-up", "giving all the land up", wild(s, Step.GIVE_UP, null)));
        out.add(new Scene("21-edge", "the edge of the world", state(e, new HomeLand("wilds", "Housing Meadows", e.window(), e.view(), Map.of(), Set.of(), Set.of(), false, false,
            List.of(), false, Map.of(), Set.of()), newcomer(e), false, Step.NEW, null, false, e.far(), 0, null)));
        return out;
    }

    /**
     * Child JVM entry (the engine's command builder needs Hytale's log manager): writes every scenario to {@code args[0]}
     * and checks that each command addresses an element of the page. On failure, writes the reason to {@code args[1]}.
     */
    public static void main(String[] args) throws Exception {
        try {
            writeAll(Path.of(args[0]));
            checkSelectors();
        } catch (Throwable failure) {
            var text = new java.io.StringWriter();
            failure.printStackTrace(new java.io.PrintWriter(text));
            Files.writeString(Path.of(args[1]), text.toString());
            System.exit(1);
        }
        System.exit(0);
    }

    static final HomeScreen.Bind NO_BIND = (selector, action, slot) -> {};

    static UICommandBuilder draw(Scene scene, String picture) {
        var c = new UICommandBuilder();
        var land = scene.state().land();
        HomeScreen.open(c, land.map(), NO_BIND);
        c.append("#CurrencyWallet", "EterniaMod/Wallet.ui");
        CurrencyUi.wallet(c, 5_000L, 4_250L);
        HomeScreen.show(c, HomeLogic.view(scene.state()), land.map(), picture, land.worldName(), false, com.hexvane.eterniamod.boundary.BorderVisibility.Mode.LOW, NO_BIND);
        return c;
    }

    static void checkSelectors() throws Exception {
        String ui = Files.readString(Path.of("src/main/resources/Common/UI/Custom/EterniaMod/HomePage.ui"));
        Set<String> ids = new HashSet<>();
        var m = java.util.regex.Pattern.compile("#([A-Za-z0-9]+)").matcher(ui);
        while (m.find()) ids.add(m.group(1));
        ids.addAll(Set.of("Balance", "WalletCoins", "WalletCrowns"));
        var states = new java.util.LinkedHashMap<String, UICommandBuilder>();
        for (Scene scene : scenes()) {
            var c = draw(scene, picturePath("x"));
            states.put(scene.name(), c);
            for (var command : c.getCommands()) {
                if (command.selector == null || command.selector.startsWith("#CurrencyWallet")) continue;
                String first = command.selector.replaceAll("^#([A-Za-z0-9]+).*", "$1");
                if (!ids.contains(first)) throw new AssertionError(scene.name() + ": page has no #" + first + " for " + command.selector);
            }
        }
        var opening = new UICommandBuilder();
        var g = street().window();
        HomeScreen.open(opening, g, NO_BIND);
        opening.append("#CurrencyWallet", "EterniaMod/Wallet.ui");
        CurrencyUi.wallet(opening, 5_000L, 4_250L);
        HomeScreen.show(opening, HomeLogic.opening(null), g, null, "", true, com.hexvane.eterniamod.boundary.BorderVisibility.Mode.LOW, NO_BIND);
        states.put("opening", opening);
        var redrawn = com.hexvane.eterniamod.ui.PageChanges.redrawn(states);
        if (!redrawn.isEmpty()) throw new AssertionError("Home would be redrawn: " + redrawn);
        for (var b : HomeScreen.FIXED) if (!ids.contains(b.getFirst().substring(1))) throw new AssertionError("no " + b.getFirst());
    }

    static void writeAll(Path dir) throws Exception {
        Files.createDirectories(dir);
        World s = street(), e = edge();
        StringBuilder json = new StringBuilder("{\n \"cases\": [\n");
        List<Scene> scenes = scenes();
        for (int i = 0; i < scenes.size(); i++) {
            Scene scene = scenes.get(i);
            var state = scene.state();
            var land = state.land();
            World w = scene.name().endsWith("edge") ? e : s;
            var picture = ClaimMapRenderer.render(land.adventure() ? HomeWild.scene(state, w.playerX(), w.playerZ()) : HomeLogic.scene(state, w.playerX(), w.playerZ()), w.tiles());
            if (!land.adventure()) ClaimMapRoleArt.paint(picture, land.map(), HomeLogic.kinds(land));
            Files.write(dir.resolve("EterniaMod_ClaimMap_preview_" + scene.name() + ".png"), ClaimMapRenderer.png(picture));
            json.append("  {\n   \"name\": \"home: ").append(scene.title()).append("\",\n   \"steps\": [ {\n    \"tool\": \"ui_render\",\n")
                .append("    \"name\": \"").append(scene.name()).append("\",\n    \"arguments\": {\n")
                .append("     \"root\": \"projects\",\n     \"path\": \"").append(PROJECT).append("/src/main/resources/Common/UI/Custom/EterniaMod/HomePage.ui\",\n")
                .append("     \"crop\": \"page\",\n     \"output\": \"").append(PROJECT).append("/notes/pictures/home/").append(scene.name()).append(".png\",\n")
                .append("     \"commands\": ").append(commands(draw(scene, picturePath(scene.name())))).append("\n    },\n    \"expect\": { \"valid\": true }\n   } ]\n  }")
                .append(i + 1 < scenes.size() ? ",\n" : "\n");
        }
        json.append(" ]\n}\n");
        Files.writeString(dir.resolve("home.test.json"), json.toString(), StandardCharsets.UTF_8);
    }

    static String commands(UICommandBuilder c) {
        StringBuilder out = new StringBuilder("[");
        var all = c.getCommands();
        for (int i = 0; i < all.length; i++) {
            var cmd = all[i];
            out.append(i == 0 ? "\n      " : ",\n      ").append("{\"type\": \"").append(cmd.type.name()).append('"');
            if (cmd.selector != null) out.append(", \"selector\": ").append(quote(cmd.selector));
            if (cmd.text != null) out.append(", \"text\": ").append(quote(cmd.text));
            if (cmd.data != null) out.append(", \"data\": ").append(cmd.data);
            out.append('}');
        }
        return out.append("\n     ]").toString();
    }

    private static String quote(String s) { return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"'; }


    /** The street without "my" plot, for a newcomer's first look. */
    static World withoutMine(World w) {
        List<HexLandView.PlotInfo> plots = new ArrayList<>(w.view().plots().values());
        plots.removeIf(p -> p.plotId().equals(w.myPlot()));
        var view = new HexLandView(w.view().world(), L, w.view().streetCells(), w.view().blockedCells(), w.view().reservedCells(), plots);
        return new World(view, w.window(), w.me(), w.myGuild(), w.myPlot(), w.frontage(), w.neighbour(), w.streetCell(), w.far(), w.roads(), w.playerX(), w.playerZ(), w.names(), w.tiles());
    }

    static HexCoord nearest(ClaimMapGeometry g, HexCoord from, java.util.function.Predicate<HexCoord> ok) {
        return g.slots().stream().map(ClaimMapGeometry.Slot::cell).filter(c -> c.r() > g.row0() && c.r() < g.row0() + ClaimMapGeometry.ROWS - 1)
            .filter(ok).min(Comparator.comparingInt((HexCoord c) -> c.distance(from)).thenComparing(HexCoord::r).thenComparing(HexCoord::q)).orElseThrow();
    }

    /** Puts a shape as close as possible to {@code near} on free cells; touching the street when {@code street} is given. */
    private static Set<HexCoord> place(ClaimMapGeometry g, Set<HexCoord> taken, Set<HexCoord> shape, HexCoord near, Set<HexCoord> street) {
        List<HexCoord> anchors = new ArrayList<>(g.visibleCells());
        anchors.sort(Comparator.comparingInt((HexCoord c) -> c.distance(near)).thenComparing(HexCoord::r).thenComparing(HexCoord::q));
        for (HexCoord a : anchors) {
            Set<HexCoord> cells = new HashSet<>();
            for (HexCoord c : shape) cells.add(c.plus(a));
            if (cells.stream().anyMatch(taken::contains)) continue;
            if (street != null && cells.stream().noneMatch(c -> c.neighbors().stream().anyMatch(street::contains))) continue;
            taken.addAll(cells);
            return Set.copyOf(cells);
        }
        throw new IllegalStateException("No room for a shape near " + near);
    }

    /** A road along a curve, cut into Road Designer sized pieces (nodes 80 blocks apart, each piece under 512). */
    private static List<PlotRect> curve(int from, int to, java.util.function.DoubleUnaryOperator across, boolean eastWest) {
        List<PlotRect> out = new ArrayList<>();
        for (int start = from; start < to; start += 320) {
            List<SplineGeometry.Node> nodes = new ArrayList<>();
            for (int t = start; t <= Math.min(to, start + 320); t += 80) {
                double a = across.applyAsDouble(t);
                nodes.add(eastWest ? new SplineGeometry.Node(t + 0.5, 64, a) : new SplineGeometry.Node(a, 64, t + 0.5));
            }
            if (nodes.size() >= 2) out.addAll(road(nodes, 5));
        }
        return out;
    }

    private static List<PlotRect> road(List<SplineGeometry.Node> nodes, int width) {
        var columns = SplineGeometry.footprint(nodes, width).stream().map(SplineGeometry.Hint::column).toList();
        return SplineGeometry.rectangles(columns);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Procedural terrain in the world map's style: flat colours, soft relief shading, water, sand, trees and paths.
    // ------------------------------------------------------------------------------------------------------------

    static ClaimMapRenderer.TileSource terrain(List<PlotRect> roads, int lastChunkX) {
        return (cx, cz) -> {
            if (cx > lastChunkX) return null;
            int[] px = new int[32 * 32];
            for (int y = 0; y < 32; y++)
                for (int x = 0; x < 32; x++) {
                    int bx = cx * 32 + x, bz = cz * 32 + y;
                    px[y * 32 + x] = colour(bx, bz, roads);
                }
            return new ClaimMapRenderer.Tile(32, 32, px);
        };
    }

    private static int colour(int x, int z, List<PlotRect> roads) {
        for (PlotRect r : roads) if (r.contains(x, z)) return shade(0xB8A47C, 0.95 + 0.08 * hash(x, z));
        double river = 300 + 46 * Math.sin(x / 95.0) + 18 * Math.sin(x / 31.0);
        double d = Math.abs(z - river);
        if (d < 11) return shade(0x3C77A8, 0.92 + 0.10 * noise(x / 18.0, z / 18.0));
        if (d < 15) return shade(0xCDBB8B, 0.95 + 0.05 * hash(x, z));
        double h = noise(x / 70.0, z / 70.0) * 0.7 + noise(x / 23.0, z / 23.0) * 0.3;
        double shadeLight = 0.88 + 0.22 * (noise((x - 3) / 40.0, (z - 3) / 40.0) - noise(x / 40.0, z / 40.0) + 0.5);
        int base = h > 0.62 ? 0x3E6B33 : h > 0.38 ? 0x5F9142 : 0x76A84E;
        if (h > 0.62 && hash(x / 3, z / 3) > 0.55) base = 0x2F5A2A;
        if (h < 0.25 && hash(x, z) > 0.97) base = 0xD9C76A;
        return shade(base, shadeLight * (0.96 + 0.06 * hash(x, z)));
    }

    private static int shade(int rgb, double k) {
        int r = clamp((int) (((rgb >> 16) & 0xFF) * k)), g = clamp((int) (((rgb >> 8) & 0xFF) * k)), b = clamp((int) ((rgb & 0xFF) * k));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    private static double hash(int x, int z) {
        long h = x * 374761393L + z * 668265263L;
        h = (h ^ (h >>> 13)) * 1274126177L;
        return ((h ^ (h >>> 16)) & 0xFFFF) / 65535.0;
    }

    private static double noise(double x, double z) {
        int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
        double fx = x - x0, fz = z - z0;
        double sx = fx * fx * (3 - 2 * fx), sz = fz * fz * (3 - 2 * fz);
        double a = hash(x0, z0), b = hash(x0 + 1, z0), c = hash(x0, z0 + 1), d = hash(x0 + 1, z0 + 1);
        return (a + (b - a) * sx) * (1 - sz) + (c + (d - c) * sx) * sz;
    }
}
