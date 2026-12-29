package com.hexvane.eterniamod.claimmap;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.claimmap.HomeLogic.State;
import com.hexvane.eterniamod.claimmap.HomeLogic.Step;
import com.hexvane.eterniamod.domain.HexCounts;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexClaimRules.Reason;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import com.hexvane.eterniamod.hexplots.HexShape;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.hexplots.PlotRules;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What Home allows and says: claiming, placing, picking up, swapping, buying and setting a packed plot down. */
class HomeTest {
    private final HomeScenes.World street = HomeScenes.street(), empty = HomeScenes.withoutMine(street);
    private final UUID mine = street.myPlot();

    private State at(HomeAccount account, Step step, boolean production, HexCoord cell) {
        return HomeScenes.state(street, account, false, step, mine, production, cell);
    }

    private List<HexCoord> cells() { return street.view().plots().get(mine).cells().cells(); }

    private static String text(HomeView view) { return view.side().toString(); }

    private static HomeAccount.Owned with(HomeAccount.Owned o, boolean extra, boolean role, long crowns) {
        return new HomeAccount.Owned(o.owner(), o.plots(), o.houses(), o.unfinished(), o.moves(), extra ? 1 : 0, o.hexes(), crowns, o.coins(), o.owed(), o.larger(), role, role, role, role, role);
    }

    private static HomeAccount only(HomeAccount a, HomeAccount.Owned mine) { return new HomeAccount(a.player(), mine, null, null, 0, null, Set.of()); }

    @org.junit.jupiter.api.BeforeAll static void names() { HomeLogic.naming = com.hexvane.eterniamod.ui.UiPresentation::friendlyId; }
    @org.junit.jupiter.api.AfterAll static void backToTheCatalogs() { HomeLogic.naming = com.hexvane.eterniamod.ui.UiPresentation::contentName; }

    @Test void aNewcomerClaimsAFreeSpotInOnePress() {
        var idle = HomeScenes.state(empty, HomeScenes.newcomer(empty), false, Step.NEW, null, false, null);
        assertFalse(HomeLogic.view(idle).main().enabled());
        var picked = HomeScenes.state(empty, HomeScenes.newcomer(empty), false, Step.NEW, null, false, empty.frontage());
        var view = HomeLogic.view(picked);
        assertTrue(view.main().enabled());
        assertEquals("Claim", view.main().action());
        assertEquals(Set.of(empty.frontage()), Set.copyOf(view.marks().picks()));
        assertEquals(CellState.FRONTAGE_FREE, HomeLogic.scene(picked, null, null).states().get(empty.frontage()));
        for (HexCoord refused : List.of(empty.neighbour(), empty.streetCell(), empty.far()))
            assertFalse(HomeLogic.view(HomeScenes.state(empty, HomeScenes.newcomer(empty), false, Step.NEW, null, false, refused)).main().enabled());
    }

    @Test void wildLandBesideTheRoadIsNeverGreenAndSaysWhy() {
        var s = HomeScenes.state(empty, HomeScenes.land(empty, Set.of(empty.frontage()), Set.of()), HomeScenes.newcomer(empty), false, Step.NEW, null, false, empty.frontage(), 0, null);
        assertEquals(CellState.FREE, HomeLogic.scene(s, null, null).states().get(empty.frontage()));
        assertEquals(Reason.WILDERNESS, HomeLogic.option(s).result().reason());
        assertFalse(HomeLogic.view(s).main().enabled());
    }

    @Test void moreHexesNeedACountASpotAndTheRole() {
        var place = at(HomeScenes.settled(street, 0, 2), Step.PLACE, true, null);
        var green = HomeLogic.growth(place, Role.PRODUCTION);
        assertFalse(green.isEmpty());
        for (HexCoord cell : green) {
            assertTrue(cell.neighbors().stream().anyMatch(cells()::contains));
            assertEquals(CellState.FRONTAGE_FREE, HomeLogic.scene(place, null, null).states().get(cell));
        }
        HexCoord spot = green.iterator().next();
        HexCoord apart = green.stream().flatMap(c -> c.neighbors().stream()).filter(c -> !green.contains(c) && !cells().contains(c)).findFirst().orElseThrow();
        assertTrue(HomeLogic.view(at(HomeScenes.settled(street, 0, 2), Step.PLACE, true, spot)).main().enabled());
        assertFalse(HomeLogic.view(at(HomeScenes.settled(street, 0, 0), Step.PLACE, true, spot)).main().enabled(), "none left");
        assertFalse(HomeLogic.view(at(HomeScenes.settled(street, 0, 2), Step.PLACE, true, apart)).main().enabled(), "not touching");
        var cards = HomeLogic.view(at(HomeScenes.settled(street, 0, 2), Step.PLOT, true, null));
        assertFalse(cards.house().canPlace());
        assertTrue(cards.production().canPlace());
        assertTrue(cards.house().canGet());
        var noRole = only(HomeScenes.settled(street, 1, 1), with(HomeScenes.settled(street, 1, 1).mine(), false, false, 0));
        assertFalse(HomeLogic.view(at(noRole, Step.PLOT, true, null)).production().canPlace());
    }

    @Test void pickingUpKeepsAHouseHexAndTheHouse() {
        var a = HomeScenes.settled(street, 1, 0);
        HexCoord house = cells().getFirst(), farm = cells().getLast();
        assertNull(HomeLogic.hexRefusal(at(a, Step.HEX, true, farm), true));
        var up = HomeLogic.view(at(a, Step.HEX, true, farm));
        assertTrue(up.main().enabled());
        assertEquals("PickUp", up.main().action());
        assertTrue(text(up).contains("Goes back to your collection"));
        assertEquals("Every plot keeps one house hex.", HomeLogic.hexRefusal(at(a, Step.HEX, true, house), true));
        assertFalse(HomeLogic.view(at(a, Step.HEX, true, house)).main().enabled());
    }

    @Test void greenSpotsOnlyShowWhileOneIsBeingChosen() {
        var a = HomeScenes.settled(street, 1, 1);
        assertFalse(HomeLogic.scene(at(a, Step.PLOT, false, null), null, null).states().containsValue(CellState.FRONTAGE_FREE));
        assertFalse(HomeLogic.scene(at(a, Step.NEW, false, null), null, null).states().containsValue(CellState.FRONTAGE_FREE), "their plot is in this world already");
        assertTrue(HomeLogic.scene(HomeScenes.state(street, only(a, HomeScenes.newcomer(street).mine()), false, Step.NEW, null, false, null), null, null).states().containsValue(CellState.FRONTAGE_FREE));
        assertEquals(mine, HomeLogic.scene(at(a, Step.PLOT, false, null), null, null).chosen(), "the plot on the right is outlined");
        assertNull(HomeLogic.scene(at(a, Step.NEW, false, null), null, null).chosen());
    }

    @Test void plotNamesNeverCoverTheirPlot() {
        var g = HomeScenes.state(street, HomeScenes.settled(street, 0, 0), false, Step.PLOT, mine, false, null).land().map();
        for (HexCoord cell : g.visibleCells().stream().filter(g::shows).toList()) {
            var name = HomeScreen.nameSpot(g, List.of(cell));
            double middle = g.centre(cell).y();
            assertTrue(name.y() + 26 < middle - 20 || name.y() > middle + 20 || name.y() + 26 >= g.pixelHeight() - 1, cell.toString());
            assertTrue(name.y() >= 0 && name.y() + 26 <= g.pixelHeight());
        }
        assertNull(HomeScreen.nameSpot(g, List.of(new HexCoord(900, 900))));
    }

    @Test void aSwapUsesAHexOfTheOtherKind() {
        HexCoord farm = cells().getLast();
        for (boolean up : new boolean[] {true, false})
            assertEquals("Press one of your hexes first.", HomeLogic.hexRefusal(at(HomeScenes.settled(street, 1, 1), Step.PLOT, true, null), up), "a late press");
        assertTrue(HomeLogic.hexRefusal(at(HomeScenes.settled(street, 0, 4), Step.HEX, true, farm), false).contains("house hex"));
        boolean joins = cells().getFirst().adjacent(farm);
        assertEquals(joins, HomeLogic.hexRefusal(at(HomeScenes.settled(street, 1, 0), Step.HEX, true, farm), false) == null);
    }

    @Test void buyingShowsThePriceAndStopsWithoutCrowns() {
        var rich = HomeScenes.settled(street, 0, 0);
        long each = HexCounts.price(Owner.player(street.me()), true);
        var view = HomeLogic.view(at(rich, Step.BUY, true, null));
        assertTrue(view.main().text().contains(HomeLogic.number(each * 3)));
        assertTrue(view.main().enabled());
        assertFalse(HomeLogic.view(at(only(rich, with(rich.mine(), false, true, each * 3 - 1)), Step.BUY, true, null)).main().enabled());
    }

    @Test void plotNumbersAndLimitsDecideTheNewPlotRow() {
        var one = HomeScenes.settled(street, 0, 0);
        var free = only(one, with(one.mine(), true, true, 0));
        assertEquals(Reason.PLOT_IN_WORLD, HomeLogic.newPlotReason(at(free, Step.PLOT, false, null)).reason(), "this world has their plot");
        assertNull(HomeLogic.newPlotReason(at(free, Step.PLOT, false, null).withLand(null)), "another housing world has room");
        var s = at(free, Step.PLOT, false, null);
        var single = new State(s.account(), s.guildTab(), s.step(), s.plot(), s.production(), s.selected(), s.option(), s.custom(), s.count(), s.land(), s.here(),
            s.adventure(), s.freeMoves(), s.localTesting(), false, null, false, s.people(), s.names(), s.worldOf(), Set.of("hub"), s.house());
        assertTrue(HomeLogic.view(single).rows().stream().noneMatch(r -> r.action().equals("New")), "no second plot is offered with one housing world");
        assertEquals("+1 housing plot", HomeLogic.view(single).rows().getLast().name(), "but the extra plot they can have is shown");
        assertEquals("1 of 2", HomeLogic.view(single).plotsCount());
        assertTrue(HomeLogic.view(at(free, Step.PLOT, false, null)).rows().getLast().sub().startsWith("Free"));
        var plots = new ArrayList<HousingService.Property>();
        int most = PlotRules.current().tier(false).maxPlots();
        for (int i = 0; i < most; i++) plots.add(HomeScenes.plot(Owner.player(street.me()), new UUID(50, i), HousingService.State.ACTIVE, PlotCells.of(HomeScenes.L, List.of(new HexCoord(60 + 3 * i, 60))), null));
        var full = only(one, HomeScenes.owned(Owner.player(street.me()), plots, Map.of(), 0, 0, 99_999, false));
        assertEquals(Reason.PLOT_LIMIT, HomeLogic.newPlotReason(at(full, Step.PLOT, false, null)).reason());
        assertEquals(most, HomeLogic.view(at(full, Step.PLOT, false, null)).rows().size());
        var guildless = HomeScenes.state(street, one, true, Step.NEW, null, false, null);
        assertEquals(Reason.GUILD_PLOT_IN_WORLD, HomeLogic.newPlotReason(guildless).reason());
        assertNull(HomeLogic.newPlotReason(guildless.withLand(null)), "a guild may start its next plot in another world");
        var member = new HomeAccount(one.player(), one.mine(), with(one.guild(), false, false, 0), one.guildName(), 6, null, Set.of());
        assertEquals(Reason.PERMISSION, HomeLogic.newPlotReason(HomeScenes.state(street, member, true, Step.NEW, null, false, null).withLand(null)).reason());
    }

    @Test void largerPlotsOfferEveryTurnThatFitsFirst() {
        var bigger = only(HomeScenes.newcomer(empty), HomeScenes.owned(Owner.player(empty.me()), List.of(), Map.of(), 0, 0, 0, true));
        var options = HomeLogic.options(HomeScenes.state(empty, bigger, false, Step.NEW, null, false, empty.frontage()));
        assertEquals(HexShape.TRIANGLE.placementsCovering(empty.frontage()).size(), options.size());
        boolean refused = false;
        for (var o : options) {
            assertTrue(o.cells().contains(empty.frontage()));
            if (!o.result().valid()) refused = true;
            else assertFalse(refused, "allowed layouts come first");
        }
    }

    @Test void packedPlotsSlideWithoutTurningOrTakeAHandPickedShape() {
        var shape = PlotCells.of(HomeScenes.L, List.of(new HexCoord(40, 40), new HexCoord(41, 40), new HexCoord(42, 40)));
        var account = HomeScenes.packed(empty, shape);
        assertEquals(Reason.PACKED, HomeLogic.newPlotReason(HomeScenes.state(empty, account, false, Step.PLOT, mine, false, null)).reason());
        var slides = HomeLogic.options(HomeScenes.state(empty, account, false, Step.DOWN, mine, false, empty.frontage()));
        assertEquals(3, slides.size());
        for (var o : slides) assertTrue(HexClaimRules.sameShape(o.cells(), shape.cells()) && o.cells().contains(empty.frontage()));
        HexCoord near = empty.frontage();
        Set<HexCoord> three = null;
        for (var o : HexShape.TRIANGLE.placementsCovering(near)) if (o.stream().allMatch(empty.view()::isFree)) three = o;
        org.junit.jupiter.api.Assumptions.assumeTrue(three != null);
        for (var pick : List.of(Set.of(near), three)) {
            var s = HomeScenes.state(empty, HomeScenes.land(empty, Set.of(), Set.of()), account, false, Step.DOWN, mine, false, near, 0, pick);
            assertEquals(pick.size() == 3, HomeLogic.view(s).main().enabled());
        }
    }

    @Test void everyHouseOnAPlotIsShownAndPackedOnItsOwn() {
        var s = at(HomeScenes.withTwoHouses(HomeScenes.settled(street, 2, 2), mine), Step.PLOT, false, null);
        var things = HomeLogic.view(s).side().stream().filter(p -> p instanceof HomeView.Thing).map(p -> (HomeView.Thing) p).toList();
        assertEquals(List.of("PackHouse:" + HomeScenes.FIRST.instance(), "PackHouse:" + HomeScenes.SECOND.instance(), "House"),
            things.stream().map(p -> p.button().action()).toList());
        var pack = HomeLogic.view(new State(s.account(), s.guildTab(), Step.PACK_HOUSE, s.plot(), s.production(), s.selected(), s.option(), s.custom(), s.count(), s.land(), s.here(),
            s.adventure(), s.freeMoves(), s.localTesting(), false, null, false, s.people(), s.names(), s.worldOf(), s.openWorlds(), HomeScenes.SECOND.instance()));
        var shown = pack.side().stream().filter(p -> p instanceof HomeView.Thing).map(p -> ((HomeView.Thing) p).picture()).toList();
        assertEquals(List.of(com.hexvane.eterniamod.ui.ContentImages.path(HomeScenes.COTTAGE, false)), shown);
        assertEquals("PackHouseNow", pack.main().action());
    }

    @Test void nothingCanBePressedTwiceWhileItWorks() {
        var s = at(HomeScenes.settled(street, 2, 2), Step.HEX, true, cells().getLast());
        var busy = HomeLogic.view(new State(s.account(), s.guildTab(), s.step(), s.plot(), s.production(), s.selected(), s.option(), s.custom(), s.count(), s.land(), s.here(),
            s.adventure(), s.freeMoves(), s.localTesting(), true, null, false, s.people(), s.names(), s.worldOf(), s.openWorlds(), s.house()));
        assertFalse(busy.main().enabled());
        assertTrue(busy.more().stream().noneMatch(HomeView.Button::enabled));
        assertFalse(busy.production().canPlace());
        assertFalse(busy.production().canGet());
    }

    @Test void adventureLandUsesTheSameScreen() {
        var idle = HomeLogic.view(HomeScenes.wild(street, Step.LAND, null));
        assertTrue(idle.wild());
        assertTrue(text(idle).contains("Friends on this land"));
        assertEquals("Land", idle.rows().getFirst().action());
        var land = HomeScenes.wilds(street);
        HexCoord own = land.claims().values().stream().filter(l -> l.ownerName().equals("Mira")).findFirst().orElseThrow().cells().iterator().next();
        assertEquals("Release", HomeLogic.view(HomeScenes.wild(street, Step.LAND, own)).main().action());
        assertEquals("Add", HomeLogic.view(HomeScenes.wild(street, Step.LAND, HomeWild.mine(HomeScenes.wild(street, Step.LAND, null)).cells().stream()
            .flatMap(c -> c.neighbors().stream()).filter(c -> !land.claims().containsKey(c)).findFirst().orElseThrow())).main().action());
    }

    /**
     * Writes the page's real commands and real pictures for every scenario (build/home-scenes, for ui_render) and
     * checks every selector exists in the page. Runs in a child JVM: the engine's command builder needs Hytale's log
     * manager, which the shared test JVM cannot take (same approach as GatehouseDeskTest).
     */
    @Test void scenarioCommandsAndPictures(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        String cp = String.join(java.io.File.pathSeparator, "src/main/resources",
            java.nio.file.Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(HomeScreen.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(UICommandBuilder.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(com.google.gson.JsonParser.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        var out = java.nio.file.Path.of("build", "home-scenes");
        var log = temp.resolve("scenes.log");
        var failure = temp.resolve("failure.txt");
        String exe = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var process = new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"), "bin", exe).toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager", "-Djava.awt.headless=true",
            "-cp", cp, HomeScenes.class.getName(), out.toString(), failure.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS), "Home scenes timed out");
            assertEquals(0, process.exitValue(), java.nio.file.Files.exists(failure) ? java.nio.file.Files.readString(failure) : java.nio.file.Files.readString(log));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        assertTrue(java.nio.file.Files.exists(out.resolve("home.test.json")));
    }
}
