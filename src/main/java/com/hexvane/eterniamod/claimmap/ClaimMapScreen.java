package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.Anchor;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Every command the claim map page sends, in one place and free of world state, so tests and pictures use exactly the
 * page's own commands. {@link #open} lays the page out once; {@link #show} fills it from a {@link Panel}.
 */
public final class ClaimMapScreen {
    public static final String DOCUMENT = "EterniaMod/ClaimMapPage.ui";
    static final String CELLS = "#Cells";
    static final int PICKS = 22;
    static final int MARK_WIDTH = 92, MARK_HEIGHT = 102;
    static final String KEY = "eternia_hexplots.map.";

    private ClaimMapScreen() {}

    /** A button the page listens to: selector and the action it sends. */
    public record Binding(String selector, String action, String slot) {}

    /** The colour of refusals and warnings on the map's side panel. */
    static final String ALERT_TEXT = "#ffa36b";

    /** Every action button (cells come from {@link #cellBindings}). */
    public static final List<Binding> ACTIONS = List.of(
        new Binding("#PanNorth", "PanNorth", null), new Binding("#PanSouth", "PanSouth", null),
        new Binding("#PanWest", "PanWest", null), new Binding("#PanEast", "PanEast", null),
        new Binding("#Recentre", "Recentre", null), new Binding("#FindLand", "FindLand", null), new Binding("#ShapePrev", "ShapePrev", null),
        new Binding("#ShapeNext", "ShapeNext", null), new Binding("#Claim", "Claim", null),
        new Binding("#Pay", "Pay", null), new Binding("#Decline", "Back", null), new Binding("#Back", "Back", null), new Binding("#ScopeMine", "ScopeMine", null),
        new Binding("#ScopeGuild", "ScopeGuild", null), new Binding("#Close", "Close", null),
        new Binding("#RoleProduction", "RoleProduction", null), new Binding("#RoleHouse", "RoleHouse", null),
        new Binding("#Swap", "Swap", null), new Binding("#SwapYes", "SwapYes", null), new Binding("#SwapNo", "SwapNo", null));

    /** Appends the page and one transparent hexagon button per brick. The layout is the same for every window. */
    public static void open(UICommandBuilder c, ClaimMapGeometry g) {
        c.append(DOCUMENT);
        // The picture's height follows the world's cell shape (770 for 32 block cells, 780 for 44 block cells).
        var stage = new Anchor();
        stage.setWidth(Value.of(g.pixelWidth()));
        stage.setHeight(Value.of(g.pixelHeight()));
        c.setObject("#MapStage.Anchor", stage);
        var marks = new Anchor();
        marks.setHeight(Value.of(g.pixelHeight()));
        c.setObject("#Marks.Anchor", marks);
        for (ClaimMapGeometry.Slot slot : g.slots()) {
            c.append(CELLS, switch (slot.kind()) {
                case FULL -> "EterniaMod/ClaimMapCell.ui";
                case WEST_HALF -> "EterniaMod/ClaimMapCellWest.ui";
                case EAST_HALF -> "EterniaMod/ClaimMapCellEast.ui";
            });
            c.setObject(CELLS + "[" + slot.index() + "].Anchor", box(slot.left(), slot.top(), slot.width(), slot.height()));
        }
        c.set("#MapTitle.TextSpans", text("title"));
        c.set("#RecentreText.TextSpans", text("recentre"));
        c.set("#FindLandText.TextSpans", text("findLand"));
        c.set("#CostLabel.TextSpans", text("cost.label"));
        c.set("#LegendTitle.TextSpans", text("legend"));
        c.set("#MapLoadingText.TextSpans", text("loading"));
        c.set("#LegendHouse.TextSpans", text("legend.house"));
        c.set("#LegendProduction.TextSpans", text("legend.production"));
        for (CellState state : CellState.values()) c.set("#Legend" + camel(state) + ".TextSpans", HexLand.stateName(state));
    }

    public static List<Binding> cellBindings() {
        int count = ClaimMapGeometry.slotCount();
        var out = new java.util.ArrayList<Binding>(count);
        for (int i = 0; i < count; i++) out.add(new Binding(CELLS + "[" + i + "]", "Cell", Integer.toString(i)));
        return out;
    }

    /** Where a hexagon mark goes, in map pixels (its centre). */
    public record Mark(double x, double y) {}

    /**
     * Everything the page shows besides the map picture. Texts are player messages; null hides an optional line.
     *
     * @param picture        the map picture's common asset path, or null while the first one is being drawn
     * @param swatch         state shown beside the title, or null for none
     * @param selected       outline of the clicked hexagon, or null
     * @param picks          the hexagons that would be claimed (shape preview), at most {@link #PICKS}
     * @param picksValid     false draws the preview in the refusal colour
     */
    public record Panel(Message kicker, boolean scopeTabs, boolean guildScope, Message scopeMine, Message scopeGuild,
                        Message sideKicker, CellState swatch, Message title, Message body,
                        Message shapeName, Message shapeText, boolean shapePrev, boolean shapeNext,
                        Message cost, Message ownLabel, Message own, Message status,
                        Message claim, boolean claimEnabled, Message back,
                        String picture, boolean loading, Mark selected, List<Mark> picks, boolean picksValid, Message legendFree,
                        boolean statusError, boolean bodyWarning) {
        /** Without error emphasis, as older callers build it. */
        public Panel(Message kicker, boolean scopeTabs, boolean guildScope, Message scopeMine, Message scopeGuild,
                     Message sideKicker, CellState swatch, Message title, Message body,
                     Message shapeName, Message shapeText, boolean shapePrev, boolean shapeNext,
                     Message cost, Message ownLabel, Message own, Message status,
                     Message claim, boolean claimEnabled, Message back,
                     String picture, boolean loading, Mark selected, List<Mark> picks, boolean picksValid, Message legendFree) {
            this(kicker, scopeTabs, guildScope, scopeMine, scopeGuild, sideKicker, swatch, title, body, shapeName, shapeText, shapePrev, shapeNext,
                cost, ownLabel, own, status, claim, claimEnabled, back, picture, loading, selected, picks, picksValid, legendFree, false, false);
        }
        public Panel {
            Objects.requireNonNull(kicker);
            Objects.requireNonNull(title);
            Objects.requireNonNull(claim);
            picks = List.copyOf(picks);
        }
    }

    /** Sends a whole panel (every field, so any earlier state is replaced). */
    public static void show(UICommandBuilder c, Panel p) {
        c.set("#MapKicker.TextSpans", p.kicker());
        c.set("#ScopeTabs.Visible", p.scopeTabs());
        if (p.scopeTabs()) {
            c.set("#ScopeMine.TextSpans", p.scopeMine());
            c.set("#ScopeGuild.TextSpans", p.scopeGuild());
            // The active tab is shown pressed (its disabled look is the brass "selected" surface).
            c.set("#ScopeMine.Disabled", !p.guildScope());
            c.set("#ScopeGuild.Disabled", p.guildScope());
        }
        c.set("#SideKicker.TextSpans", orBlank(p.sideKicker()));
        for (CellState state : CellState.values()) c.set("#Sw" + camel(state) + ".Visible", state == p.swatch());
        c.set("#CellTitle.TextSpans", p.title());
        c.set("#CellBody.TextSpans", p.bodyWarning() && p.body() != null ? p.body().color(ALERT_TEXT) : orBlank(p.body()));
        boolean shape = p.shapeName() != null;
        c.set("#ShapeBox.Visible", shape);
        if (shape) {
            c.set("#ShapeName.TextSpans", p.shapeName());
            c.set("#ShapeText.TextSpans", orBlank(p.shapeText()));
            c.set("#ShapePrev.Disabled", !p.shapePrev());
            c.set("#ShapeNext.Disabled", !p.shapeNext());
        }
        c.set("#CostText.TextSpans", orBlank(p.cost()));
        c.set("#OwnLabel.TextSpans", orBlank(p.ownLabel()));
        c.set("#OwnText.TextSpans", orBlank(p.own()));
        // A refusal stands out: orange text on a warm box with an orange edge (alpha testers missed plain grey errors).
        boolean alert = p.statusError() && p.status() != null;
        c.set("#Status.TextSpans", alert ? p.status().color(ALERT_TEXT).bold(true) : orBlank(p.status()));
        c.set("#StatusAlert.Visible", alert);
        c.set("#StatusAlertEdge.Visible", alert);
        c.set("#Claim.TextSpans", p.claim());
        c.set("#Claim.Disabled", !p.claimEnabled());
        c.set("#Back.Visible", p.back() != null);
        if (p.back() != null) c.set("#Back.TextSpans", p.back());
        if (p.legendFree() != null) c.set("#LegendFrontageFree.TextSpans", p.legendFree());
        if (p.picture() != null) c.set("#MapImage.AssetPath",
            p.picture().isEmpty() ? "EterniaMod/ClaimMap/MapLoading.png" : p.picture());
        c.set("#MapLoading.Visible", p.loading());
        c.set("#Selected.Visible", p.selected() != null);
        if (p.selected() != null) c.setObject("#Selected.Anchor", markBox(p.selected()));
        for (int i = 0; i < PICKS; i++) {
            boolean on = i < p.picks().size();
            String shown = (p.picksValid() ? "#Pick" : "#Bad") + i, hidden = (p.picksValid() ? "#Bad" : "#Pick") + i;
            c.set(hidden + ".Visible", false);
            c.set(shown + ".Visible", on);
            if (on) c.setObject(shown + ".Anchor", markBox(p.picks().get(i)));
        }
    }

    static final int KIND_WIDTH = 26, KIND_HEIGHT = 28;

    /**
     * A house or production badge on each hexagon in {@code kinds} that the window shows (a packed home's preview), and
     * none on the rest. Null {@code g} hides them all.
     */
    public static void kinds(UICommandBuilder c, ClaimMapGeometry g, java.util.Map<HexCoord, com.hexvane.eterniamod.production.PlotRoles.Role> kinds) {
        var houses = new java.util.ArrayList<HexCoord>();
        var production = new java.util.ArrayList<HexCoord>();
        if (g != null) for (var entry : kinds.entrySet()) (entry.getValue() == com.hexvane.eterniamod.production.PlotRoles.Role.HOUSE ? houses : production).add(entry.getKey());
        badges(c, "#KindH", g == null ? List.of() : marks(g, houses));
        badges(c, "#KindP", g == null ? List.of() : marks(g, production));
    }

    private static void badges(UICommandBuilder c, String prefix, List<Mark> at) {
        for (int i = 0; i < PICKS; i++) {
            boolean on = i < at.size();
            c.set(prefix + i + ".Visible", on);
            if (on) c.setObject(prefix + i + ".Anchor", box((int) Math.round(at.get(i).x() - KIND_WIDTH / 2.0),
                (int) Math.round(at.get(i).y() - KIND_HEIGHT / 2.0), KIND_WIDTH, KIND_HEIGHT));
        }
    }

    /** Marks for cells of the window (cells off the window are left out). */
    public static List<Mark> marks(ClaimMapGeometry g, java.util.Collection<HexCoord> cells) {
        return cells.stream().filter(c -> g.onPicture(g.centre(c).x(), g.centre(c).y()))
            .sorted(HexCoord.READING_ORDER).map(c -> new Mark(g.centre(c).x(), g.centre(c).y())).limit(PICKS).toList();
    }

    public static Message text(String key) { return Message.translation(KEY + key); }

    /** {@code MY_GUILD} to {@code MyGuild}, the id suffix used in the page. */
    static String camel(CellState state) {
        StringBuilder out = new StringBuilder();
        for (String part : state.name().toLowerCase(Locale.ROOT).split("_")) out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        return out.toString();
    }

    private static Message orBlank(Message m) { return m != null ? m : Message.raw(""); }

    /** Shows the whole hexagon outline under the mouse at {@code mark}, or hides it for null. */
    public static void hover(UICommandBuilder c, Mark mark) {
        c.set("#Hover.Visible", mark != null);
        if (mark != null) c.setObject("#Hover.Anchor", markBox(mark));
    }

    private static Anchor markBox(Mark m) {
        return box((int) Math.round(m.x() - MARK_WIDTH / 2.0), (int) Math.round(m.y() - MARK_HEIGHT / 2.0), MARK_WIDTH, MARK_HEIGHT);
    }

    static Anchor box(int left, int top, int width, int height) {
        var a = new Anchor();
        a.setLeft(Value.of(left));
        a.setTop(Value.of(top));
        a.setWidth(Value.of(width));
        a.setHeight(Value.of(height));
        return a;
    }
}
