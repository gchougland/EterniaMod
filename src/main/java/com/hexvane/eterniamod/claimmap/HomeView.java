package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hypixel.hytale.server.core.Message;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Everything the Home screen shows, as plain values: what {@link HomeLogic} and {@link HomeWild} work out and
 * {@link HomeScreen} sends. An action is the word the page gets back when its button is pressed.
 */
public record HomeView(List<Row> rows, String plotsTitle, String plotsCount, boolean ownerTabs, boolean guildTab,
                       String hexTitle, HexCard house, HexCard production, List<Part> side, Button main, List<Button> more,
                       Message notice, boolean noticeGood, Marks marks, String legendGreen, boolean wild, boolean canFind) {
    public HomeView {
        rows = List.copyOf(rows);
        side = List.copyOf(side);
        more = List.copyOf(more);
        if (more.size() > HomeScreen.MORE) throw new IllegalArgumentException("Too many buttons");
    }

    /** One entry of the list on the left. */
    public record Row(String picture, String name, String sub, boolean home, boolean on, String action) {}

    /** How many hexes of one kind the owner has in hand. */
    public record HexCard(long count, String name, boolean placing, boolean canPlace, boolean canGet) {}

    public record Button(String text, String action, boolean enabled) {
        public Button(String text, String action) { this(text, action, true); }
    }

    /** What is drawn over the map: picked cells (in the refusal colour when not {@code good}), the pressed hex, badges and names. */
    public record Marks(Collection<HexCoord> picks, boolean good, HexCoord selected, Map<HexCoord, Role> kinds, List<Chip> names) {
        public static final Marks NONE = new Marks(List.of(), true, null, Map.of(), List.of());
    }

    /** A plot's name, shown just outside its {@code cells}. */
    public record Chip(String text, java.util.Collection<HexCoord> cells, boolean main) {}

    /** One block of the right side, top to bottom. */
    public sealed interface Part {}
    public record Head(String kicker, String title, Button button) implements Part {}
    public record Text(String text) implements Part {}
    public record Kicker(String text) implements Part {}
    public record Tile(String picture, String name, String sub, String action, boolean enabled) {}
    public record Tiles(Tile left, Tile right) implements Part {}
    public record Thing(String picture, String name, String sub, Button button) implements Part {}
    public record Pair(String picture0, String name0, String sub0, String picture1, String name1, String sub1) implements Part {}
    public record Fact(String label, String value, String color) implements Part {
        public Fact(String label, String value) { this(label, value, HomeScreen.TEXT); }
    }
    /** {@code ghost} is the kind a hex about to be placed adds, or null. */
    public record Size(String title, int house, int maxHouse, int production, int maxProduction, Role ghost) implements Part {}
    public record Hint(String picture, String text) implements Part {}
    public record Warn(String title, String sub, Button button) implements Part {}
    public record Pick(boolean production, String houseSub, String productionSub) implements Part {}
    public record Stepper(int count, boolean less, boolean more) implements Part {}
    public record Next(int number, String text) implements Part {}
    public record Name(String value) implements Part {}
}
