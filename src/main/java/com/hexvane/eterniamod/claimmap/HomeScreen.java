package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.boundary.BorderVisibility;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.Anchor;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.List;

/** Every command the Home screen sends, in one place and free of world state, so tests use exactly the page's own. */
public final class HomeScreen {
    static final String DOCUMENT = "EterniaMod/HomePage.ui", CELLS = "#Cells", SIDE = "#HomeSide", ROWS = "#PlotRows";
    static final String NO_PICTURE = "EterniaMod/ClaimMap/MapLoading.png";
    static final int MORE = 3, PICKS = 22, PIPS = 12;
    static final int MARK_WIDTH = 92, MARK_HEIGHT = 102, KIND_WIDTH = 26, KIND_HEIGHT = 28;
    private static final int NAME_HEIGHT = 26;
    static final String TEXT = "#f0e8d5", GOLD = "#d8b66b", ALERT = "#ffa36b";
    static final String HOUSE_HEX = "EterniaMod/ClaimMap/SwatchHouse.png", PRODUCTION_HEX = "EterniaMod/ClaimMap/SwatchProduction.png";
    static final String GREEN_HEX = "EterniaMod/ClaimMap/SwatchFrontageFree.png", EMPTY_HEX = "EterniaMod/ClaimMap/SwatchFree.png";

    private HomeScreen() {}

    /** Listens for a press: selector, action and, for a map cell, its number. */
    @FunctionalInterface public interface Bind { void on(String selector, String action, String slot); }

    /** The map's fixed buttons: selector, then action. */
    static final List<List<String>> FIXED = List.of(List.of("#PanNorth", "PanNorth"), List.of("#PanSouth", "PanSouth"),
        List.of("#PanWest", "PanWest"), List.of("#PanEast", "PanEast"), List.of("#Recentre", "Recentre"), List.of("#FindPlot", "FindPlot"),
        List.of("#TabMine", "Mine"), List.of("#TabGuild", "Guild"), List.of("#HexPlace0", "Place:house"), List.of("#HexPlace1", "Place:production"),
        List.of("#HexGet0", "Get:house"), List.of("#HexGet1", "Get:production"), List.of("#Close", "Close"),
        List.of("#BordersOff", "Borders:OFF"), List.of("#BordersLow", "Borders:LOW"), List.of("#BordersStrong", "Borders:STRONG"));

    /** The page with its map cells, before {@link #show}. */
    public static void open(UICommandBuilder c, ClaimMapGeometry g, Bind bind) {
        c.append(DOCUMENT);
        c.setObject("#MapStage.Anchor", size(ClaimMapGeometry.width(), g.pixelHeight()));
        c.setObject("#Marks.Anchor", size(null, g.pixelHeight()));
        for (ClaimMapGeometry.Slot slot : g.slots()) {
            String cell = CELLS + "[" + slot.index() + "]";
            c.append(CELLS, switch (slot.kind()) {
                case FULL -> "EterniaMod/ClaimMapCell.ui";
                case WEST_HALF -> "EterniaMod/ClaimMapCellWest.ui";
                case EAST_HALF -> "EterniaMod/ClaimMapCellEast.ui";
            });
            c.setObject(cell + ".Anchor", box(slot.left(), slot.top(), slot.width(), slot.height()));
            bind.on(cell, "Cell", Integer.toString(slot.index()));
        }
        for (var fixed : FIXED) bind.on(fixed.get(0), fixed.get(1), null);
    }

    /** Fills the whole page. Sends every field each time, so whatever was there before is replaced. */
    public static void show(UICommandBuilder c, HomeView v, ClaimMapGeometry shown, String picture, String world, boolean loading, BorderVisibility.Mode borders, Bind bind) {
        text(c, "#PlotsTitle", v.plotsTitle());
        text(c, "#PlotsCount", v.plotsCount());
        c.set("#OwnerTabs.Visible", v.ownerTabs());
        c.set("#TabMine.Disabled", !v.guildTab());
        c.set("#TabGuild.Disabled", v.guildTab());
        for (int i = 0; i < v.rows().size(); i++) {
            var row = v.rows().get(i);
            String at = ROWS + "[" + i + "]";
            c.append(ROWS, row.on() ? "EterniaMod/HomePlotRowOn.ui" : "EterniaMod/HomePlotRow.ui");
            c.set(at + " #HRowPic.Background", row.picture());
            text(c, at + " #HRowName", row.name());
            text(c, at + " #HRowSub", row.sub());
            c.set(at + " #HRowHome.Visible", row.home());
            if (!row.action().isEmpty()) bind.on(at, row.action(), null);
        }
        text(c, "#HexTitle", v.hexTitle());
        card(c, 0, v.house());
        card(c, 1, v.production());
        for (int i = 0; i < v.side().size(); i++) part(c, i, v.side().get(i), bind);
        button(c, "#Main", v.main(), bind);
        for (int i = 0; i < MORE; i++) button(c, "#More" + i, i < v.more().size() ? v.more().get(i) : null, bind);
        boolean notice = v.notice() != null;
        c.set("#Notice.Visible", notice);
        c.set("#NoticeGood.Visible", notice && v.noticeGood());
        c.set("#NoticeBad.Visible", notice && !v.noticeGood());
        c.set("#NoticeText.TextSpans", notice ? v.notice() : Message.raw(""));
        c.set("#MapImage.AssetPath", picture == null ? NO_PICTURE : picture);
        c.set("#MapLoading.Visible", loading);
        text(c, "#WorldName", world);
        c.set("#WorldChip.Visible", !world.isBlank());
        c.set("#FindPlot.Visible", v.canFind());
        // The one in use is pressed in, like the plot tabs.
        c.set("#BordersOff.Disabled", borders == BorderVisibility.Mode.OFF);
        c.set("#BordersLow.Disabled", borders == BorderVisibility.Mode.LOW);
        c.set("#BordersStrong.Disabled", borders == BorderVisibility.Mode.STRONG);
        legend(c, v);
        marks(c, shown, v.marks());
    }

    private static void legend(UICommandBuilder c, HomeView v) {
        text(c, "#LegendMine", v.wild() ? "Your land" : "Your plots");
        text(c, "#LegendMyGuild", "Your guild");
        text(c, "#LegendGreen", v.legendGreen());
        text(c, "#LegendPlayer", "A neighbor");
        text(c, "#LegendGuild", "Another guild");
        text(c, "#LegendStreet", v.wild() ? "Can't claim" : "Street");
        c.set("#LegendGreenPic.Background", v.wild() ? EMPTY_HEX : GREEN_HEX);
        c.set("#LegendStreetPic.Background", v.wild() ? "EterniaMod/ClaimMap/SwatchReserved.png" : "EterniaMod/ClaimMap/SwatchStreet.png");
    }

    private static void card(UICommandBuilder c, int i, HomeView.HexCard card) {
        text(c, "#HexCount" + i, card.count() > 999 ? "999+" : Long.toString(card.count()));
        text(c, "#HexName" + i, card.name());
        text(c, "#HexPlace" + i, card.placing() ? "Placing" : "Place");
        c.set("#HexPlace" + i + ".Disabled", !card.canPlace());
        c.set("#HexGet" + i + ".Disabled", !card.canGet());
        c.set("#HexOn" + i + ".Visible", card.placing());
    }

    private static void part(UICommandBuilder c, int index, HomeView.Part part, Bind bind) {
        String at = SIDE + "[" + index + "]";
        switch (part) {
            case HomeView.Head p -> {
                add(c, "HomeHead");
                text(c, at + " #HHeadKicker", p.kicker());
                text(c, at + " #HHeadTitle", p.title());
                button(c, at + " #HHeadButton", p.button(), bind);
            }
            // A document's own element answers to its place in the list, not to its id under itself.
            case HomeView.Text p -> { add(c, "HomeText"); text(c, at, p.text()); }
            case HomeView.Kicker p -> { add(c, "HomeKicker"); text(c, at, p.text()); }
            case HomeView.Tiles p -> { add(c, "HomeTiles"); tile(c, at, 0, p.left(), bind); tile(c, at, 1, p.right(), bind); }
            case HomeView.Thing p -> {
                add(c, "HomeThing");
                c.set(at + " #HThingPic.Background", p.picture());
                text(c, at + " #HThingName", p.name());
                text(c, at + " #HThingSub", p.sub());
                button(c, at + " #HThingButton", p.button(), bind);
            }
            case HomeView.Pair p -> {
                add(c, "HomePair");
                c.set(at + " #HPairPic0.Background", p.picture0());
                text(c, at + " #HPairName0", p.name0());
                text(c, at + " #HPairSub0", p.sub0());
                c.set(at + " #HPairPic1.Background", p.picture1());
                text(c, at + " #HPairName1", p.name1());
                text(c, at + " #HPairSub1", p.sub1());
            }
            case HomeView.Fact p -> {
                add(c, "HomeFact");
                text(c, at + " #HFactLabel", p.label());
                c.set(at + " #HFactValue.TextSpans", Message.raw(p.value()).color(p.color()));
            }
            case HomeView.Size p -> {
                add(c, "HomeSize");
                text(c, at + " #HSizeTitle", p.title());
                pips(c, at + " #HPipH", HOUSE_HEX, p.house(), p.maxHouse(), p.ghost() == Role.HOUSE);
                pips(c, at + " #HPipP", PRODUCTION_HEX, p.production(), p.maxProduction(), p.ghost() == Role.PRODUCTION);
            }
            case HomeView.Hint p -> {
                add(c, "HomeHint");
                c.set(at + " #HHintPic.Background", p.picture());
                text(c, at + " #HHintText", p.text());
            }
            case HomeView.Warn p -> {
                add(c, "HomeWarn");
                text(c, at + " #HWarnTitle", p.title());
                text(c, at + " #HWarnSub", p.sub());
                button(c, at + " #HWarnButton", p.button(), bind);
            }
            case HomeView.Pick p -> {
                add(c, "HomePick");
                pick(c, at, 0, PRODUCTION_HEX, "Production hex", p.productionSub(), p.production(), "Kind:production", bind);
                pick(c, at, 1, HOUSE_HEX, "House hex", p.houseSub(), !p.production(), "Kind:house", bind);
            }
            case HomeView.Stepper p -> {
                add(c, "HomeStepper");
                text(c, at + " #HMany", Integer.toString(p.count()));
                c.set(at + " #HLess.Disabled", !p.less());
                c.set(at + " #HMore.Disabled", !p.more());
                bind.on(at + " #HLess", "Less", null);
                bind.on(at + " #HMore", "More", null);
            }
            case HomeView.Next p -> {
                add(c, "HomeStep");
                text(c, at + " #HNextNumber", Integer.toString(p.number()));
                text(c, at + " #HNextText", p.text());
            }
            case HomeView.Name p -> { add(c, "HomeName"); c.set(at + " #HNameField.Value", p.value()); }
        }
    }

    private static void add(UICommandBuilder c, String document) { c.append(SIDE, "EterniaMod/" + document + ".ui"); }

    private static void tile(UICommandBuilder c, String at, int i, HomeView.Tile tile, Bind bind) {
        String button = at + " #HTile" + i;
        c.set(at + " #HTilePic" + i + ".Background", tile.picture());
        text(c, at + " #HTileName" + i, tile.name());
        text(c, at + " #HTileSub" + i, tile.sub());
        c.set(button + ".Disabled", !tile.enabled());
        bind.on(button, tile.action(), null);
    }

    private static void pick(UICommandBuilder c, String at, int i, String picture, String name, String sub, boolean on, String action, Bind bind) {
        c.set(at + " #HPickPic" + i + ".Background", picture);
        text(c, at + " #HPickName" + i, name);
        text(c, at + " #HPickSub" + i, sub);
        c.set(at + " #HPickOn" + i + ".Visible", on);
        bind.on(at + " #HPick" + i, action, null);
    }

    private static void pips(UICommandBuilder c, String prefix, String picture, int have, int max, boolean ghost) {
        int most = Math.min(PIPS, Math.max(max, have));
        for (int i = 0; i < PIPS; i++) {
            c.set(prefix + i + ".Visible", i < most);
            if (i >= most) continue;
            c.set(prefix + i + ".Background", i < have ? picture : ghost && i == have ? GREEN_HEX : EMPTY_HEX);
            // Twelve of them share the row on a guild plot.
            var a = new Anchor();
            boolean small = most > 8;
            a.setWidth(Value.of(small ? 20 : 26));
            a.setHeight(Value.of(small ? 22 : 28));
            a.setTop(Value.of(small ? 6 : 3));
            a.setRight(Value.of(small ? 3 : 5));
            c.setObject(prefix + i + ".Anchor", a);
        }
        text(c, prefix + "Note", (have + (ghost ? 1 : 0)) + " of " + max);
    }

    private static void button(UICommandBuilder c, String selector, HomeView.Button button, Bind bind) {
        c.set(selector + ".Visible", button != null);
        text(c, selector, button == null ? "" : button.text());
        c.set(selector + ".Disabled", button == null || !button.enabled());
        if (button != null) bind.on(selector, button.action(), null);
    }

    private static void marks(UICommandBuilder c, ClaimMapGeometry g, HomeView.Marks marks) {
        var picks = g == null ? List.<ClaimMapGeometry.Point>of() : points(g, marks.picks());
        for (int i = 0; i < PICKS; i++) {
            boolean on = i < picks.size();
            place(c, "#Pick" + i, on && marks.good() ? picks.get(i) : null, MARK_WIDTH, MARK_HEIGHT);
            place(c, "#Bad" + i, on && !marks.good() ? picks.get(i) : null, MARK_WIDTH, MARK_HEIGHT);
        }
        boolean selected = g != null && marks.selected() != null && g.shows(marks.selected());
        place(c, "#Selected", selected ? g.centre(marks.selected()) : null, MARK_WIDTH, MARK_HEIGHT);
        kinds(c, "#KindH", g, marks, Role.HOUSE);
        kinds(c, "#KindP", g, marks, Role.PRODUCTION);
        if (g == null) return;
        int index = 0;
        for (var chip : marks.names()) {
            var spot = nameSpot(g, chip.cells());
            if (spot == null) continue;
            String at = "#MapNames[" + index++ + "]";
            c.append("#MapNames", "EterniaMod/HomeChip.ui");
            int width = Math.max(64, UiPresentation.textWidth(chip.text()) * 14 / 16 + 26);
            c.setObject(at + ".Anchor", box((int) Math.round(spot.x()) - width / 2, (int) Math.round(spot.y()), width, NAME_HEIGHT));
            c.set(at + " #HChipText.TextSpans", Message.raw(chip.text()).color(chip.main() ? GOLD : TEXT));
        }
    }

    /**
     * Where a plot's name goes: just above its highest hex, below its lowest when the top is off the picture, so the
     * name never covers a house or production mark. The point is the middle of the name's top edge; null when no part
     * of the plot is on the map.
     */
    static ClaimMapGeometry.Point nameSpot(ClaimMapGeometry g, java.util.Collection<HexCoord> cells) {
        var seen = cells.stream().filter(g::shows).map(g::centre).toList();
        if (seen.isEmpty()) return null;
        double left = seen.stream().mapToDouble(ClaimMapGeometry.Point::x).min().orElseThrow(), right = seen.stream().mapToDouble(ClaimMapGeometry.Point::x).max().orElseThrow();
        double top = seen.stream().mapToDouble(ClaimMapGeometry.Point::y).min().orElseThrow() - MARK_HEIGHT / 2.0 - NAME_HEIGHT - 2;
        double bottom = seen.stream().mapToDouble(ClaimMapGeometry.Point::y).max().orElseThrow() + MARK_HEIGHT / 2.0 + 2;
        double x = Math.clamp((left + right) / 2, 60, g.pixelWidth() - 60.0);
        return new ClaimMapGeometry.Point(x, top >= 0 ? top : Math.min(bottom, g.pixelHeight() - NAME_HEIGHT));
    }

    private static void kinds(UICommandBuilder c, String prefix, ClaimMapGeometry g, HomeView.Marks marks, Role role) {
        var at = g == null ? List.<ClaimMapGeometry.Point>of()
            : points(g, marks.kinds().entrySet().stream().filter(e -> e.getValue() == role).map(java.util.Map.Entry::getKey).toList());
        for (int i = 0; i < PICKS; i++) place(c, prefix + i, i < at.size() ? at.get(i) : null, KIND_WIDTH, KIND_HEIGHT);
    }

    private static List<ClaimMapGeometry.Point> points(ClaimMapGeometry g, java.util.Collection<HexCoord> cells) {
        return cells.stream().sorted(HexCoord.READING_ORDER).map(g::centre).filter(p -> g.onPicture(p.x(), p.y())).limit(PICKS).toList();
    }

    private static void place(UICommandBuilder c, String selector, ClaimMapGeometry.Point at, int width, int height) {
        c.set(selector + ".Visible", at != null);
        if (at != null) c.setObject(selector + ".Anchor", box((int) Math.round(at.x() - width / 2.0), (int) Math.round(at.y() - height / 2.0), width, height));
    }

    private static void text(UICommandBuilder c, String selector, String text) { c.set(selector + ".TextSpans", Message.raw(text)); }

    private static Anchor size(Integer width, int height) {
        var a = new Anchor();
        if (width != null) a.setWidth(Value.of(width));
        a.setHeight(Value.of(height));
        return a;
    }

    static Anchor box(int left, int top, int width, int height) {
        var a = size(width, height);
        a.setLeft(Value.of(left));
        a.setTop(Value.of(top));
        return a;
    }
}
