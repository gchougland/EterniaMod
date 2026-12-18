package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexClaimRules.Kind;
import com.hexvane.eterniamod.hexplots.HexClaimRules.Reason;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.HexShape;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hypixel.hytale.server.core.Message;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * What the claim map says and allows, worked out from the land, the player's account and what they clicked. Pure: no
 * world, no I/O, so the page, the tests and the pictures all go through this one class.
 */
public final class ClaimMapLogic {
    private ClaimMapLogic() {}

    /** Choosing a start plot, adding one hexagon to a plot, setting a packed home down again, or selling a hexagon back. */
    public enum Mode { CLAIM, EXPAND, PACKED, SELL }

    /**
     * Account facts loaded off the world thread when the page opens. {@code personal} and {@code estate} are the slot
     * states of the player's own plot and their guild's estate (null when none); {@code packedPersonal} and
     * {@code packedEstate} are the saved cells of a packed plot.
     */
    /**
     * What the player's own and their guild's plots allow. {@code personal} and {@code estate} sum up the owner's plots:
     * PACKED when one waits to be set down, ACTIVE when they hold the most plots allowed, another state while one is
     * moving, null while another plot can be claimed. {@code personalPlots} and {@code estatePlots} count them.
     */
    public record Account(UUID player, UUID guild, boolean mayClaimEstate, int members, boolean upgradedPersonal, boolean upgradedEstate,
                          HousingService.State personal, HousingService.State estate, PlotCells packedPersonal, PlotCells packedEstate,
                          int personalPlots, int estatePlots, UUID personalOperation, UUID estateOperation,
                          Set<String> vouchers, boolean productionBonus, long owedEstateCrowns,
                          UUID packedPersonalProperty, UUID packedEstateProperty) {
        public Account { vouchers = Set.copyOf(vouchers); }
        public Account(UUID player, UUID guild, boolean mayClaimEstate, int members, boolean upgradedPersonal, boolean upgradedEstate,
                       HousingService.State personal, HousingService.State estate, PlotCells packedPersonal, PlotCells packedEstate,
                       int personalPlots, int estatePlots) {
            this(player, guild, mayClaimEstate, members, upgradedPersonal, upgradedEstate, personal, estate, packedPersonal, packedEstate,
                personalPlots, estatePlots, null, null, Set.of(), false, 0, null, null);
        }
        public Account(UUID player, UUID guild, boolean mayClaimEstate, int members, boolean upgradedPersonal, boolean upgradedEstate,
                       HousingService.State personal, HousingService.State estate, PlotCells packedPersonal, PlotCells packedEstate) {
            this(player, guild, mayClaimEstate, members, upgradedPersonal, upgradedEstate, personal, estate, packedPersonal, packedEstate,
                personal == HousingService.State.ACTIVE ? com.hexvane.eterniamod.hexplots.PlotRules.current().player().maxPlots() : 0,
                estate == HousingService.State.ACTIVE ? com.hexvane.eterniamod.hexplots.PlotRules.current().guild().maxPlots() : 0);
        }
        public static Account newcomer(UUID player) { return new Account(player, null, false, 0, false, false, null, null, null, null); }

        /** Sums up an owner's plots as {@link #personal} and {@link #estate} do. */
        public static HousingService.State summary(java.util.List<HousingService.Slot> slots, int maxPlots) {
            for (var s : slots) if (s.state() != HousingService.State.ACTIVE && s.state() != HousingService.State.PACKED) return s.state();
            for (var s : slots) if (s.state() == HousingService.State.PACKED) return HousingService.State.PACKED;
            return slots.size() >= maxPlots ? HousingService.State.ACTIVE : null;
        }
    }

    /** Everything the page is showing right now. {@code result} is the last commit's message. */
    public record Situation(Mode mode, HousingRules.Scope scope, UUID plotId, Account account, HexLandView view,
                            Function<UUID, String> names, ClaimMapGeometry shown, HexCoord selected, int option,
                            boolean confirming, boolean working, Message result, boolean resultOk,
                            String picture, boolean loading, HexPlotSettings settings, boolean localTesting,
                            Function<Set<HexCoord>, HexClaimRules.Result> packedRule, Set<HexCoord> packedSpots, long knownPrice, Set<HexCoord> customLayout,
                            java.util.function.Predicate<HexCoord> wild) {
        /** Packed mode: the move engine's check when wired, else the map's own same shape, same turn check.
         * {@code wild}: hexagons on land where homes may not go (mountains, beach, sea, rivers); none when null. */
        public Situation {
            customLayout = customLayout == null ? null : Set.copyOf(customLayout);
            packedSpots = packedSpots == null ? Set.of() : Set.copyOf(packedSpots);
            wild = wild == null ? cell -> false : wild;
        }
        public Situation(Mode mode, HousingRules.Scope scope, UUID plotId, Account account, HexLandView view,
                         Function<UUID, String> names, ClaimMapGeometry shown, HexCoord selected, int option,
                         boolean confirming, boolean working, Message result, boolean resultOk,
                         String picture, boolean loading, HexPlotSettings settings, boolean localTesting,
                         Function<Set<HexCoord>, HexClaimRules.Result> packedRule, Set<HexCoord> packedSpots, long knownPrice, Set<HexCoord> customLayout) {
            this(mode, scope, plotId, account, view, names, shown, selected, option, confirming, working, result, resultOk,
                picture, loading, settings, localTesting, packedRule, packedSpots, knownPrice, customLayout, null);
        }
        /** Without a price worked out by the page (tests): the plain settings price. */
        public Situation(Mode mode, HousingRules.Scope scope, UUID plotId, Account account, HexLandView view,
                         Function<UUID, String> names, ClaimMapGeometry shown, HexCoord selected, int option,
                         boolean confirming, boolean working, Message result, boolean resultOk,
                         String picture, boolean loading, HexPlotSettings settings, boolean localTesting,
                         Function<Set<HexCoord>, HexClaimRules.Result> packedRule, Set<HexCoord> packedSpots) {
            this(mode, scope, plotId, account, view, names, shown, selected, option, confirming, working, result, resultOk,
                picture, loading, settings, localTesting, packedRule, packedSpots, -1, null);
        }
    }

    /** One way to lay the start shape over the clicked cell, and what the rules say about it. */
    public record Option(Set<HexCoord> cells, HexClaimRules.Result result) {}

    public static Kind kind(HousingRules.Scope scope) {
        return switch (scope) {
            case PUBLIC -> Kind.PUBLIC;
            case GUILD_ROOT -> Kind.GUILD_ESTATE;
            case GUILD_MEMBER -> Kind.GUILD_MEMBER;
        };
    }

    /** Whether the plot this scope claims is the larger, upgraded one. */
    public static boolean upgraded(Account a, HousingRules.Scope scope) {
        return a != null && (scope == HousingRules.Scope.GUILD_ROOT ? a.upgradedEstate() : a.upgradedPersonal());
    }

    /** The shape a new plot of this scope must have. */
    public static HexShape startShape(Account a, HousingRules.Scope scope, HexPlotSettings settings) {
        return settings.startShape(kind(scope), upgraded(a, scope));
    }

    /** Account level reason this player cannot start a plot of this scope now, or null when they can. */
    public static HexClaimRules.Result accountReason(Account a, HousingRules.Scope scope) {
        if (a == null) return null;
        boolean estate = scope == HousingRules.Scope.GUILD_ROOT;
        if ((estate || scope == HousingRules.Scope.GUILD_MEMBER) && a.guild() == null) return HexClaimRules.Result.of(Reason.ANCHOR);
        HousingService.State slot = estate ? a.estate() : a.personal();
        if (scope == HousingRules.Scope.GUILD_MEMBER) return HexClaimRules.Result.of(Reason.ANCHOR);
        if (slot == HousingService.State.ACTIVE) {
            var rules = com.hexvane.eterniamod.hexplots.PlotRules.current();
            return HexClaimRules.Result.of(estate ? Reason.GUILD_PLOT_LIMIT : Reason.PLOT_LIMIT, rules.tier(estate).maxPlots());
        }
        if (slot == HousingService.State.PACKED) return HexClaimRules.Result.of(Reason.PACKED);
        if (slot != null) return HexClaimRules.Result.of(Reason.RECOVERY);
        if (estate && !a.mayClaimEstate()) return HexClaimRules.Result.of(Reason.PERMISSION);
        return null;
    }

    /** Who is looking, with the kind of plot they could start now (null intent: just looking). */
    public static HexLandView.Viewer viewer(Situation s) {
        UUID player = s.account() == null ? null : s.account().player();
        UUID guild = s.account() == null ? null : s.account().guild();
        Kind intent = switch (s.mode()) {
            case CLAIM -> s.account() != null && accountReason(s.account(), s.scope()) == null ? kind(s.scope()) : null;
            case PACKED -> kind(s.scope());
            case EXPAND, SELL -> null;
        };
        return new HexLandView.Viewer(player, guild, intent);
    }

    /** True for the modes that work on one hexagon of an existing plot (adding one, or selling one). */
    static boolean oneCell(Situation s) { return s.mode() == Mode.EXPAND || s.mode() == Mode.SELL; }

    /**
     * Cells of the plot that could be sold now (sell mode), else empty. The map knows the plot's size and shape; a house
     * or a garden path on a hexagon is checked when the sale commits.
     */
    public static Set<HexCoord> sellable(Situation s) {
        if (s.mode() != Mode.SELL || s.plotId() == null) return Set.of();
        HexLandView.PlotInfo plot = s.view().plots().get(s.plotId());
        if (plot == null) return Set.of();
        Set<HexCoord> out = new LinkedHashSet<>();
        Set<HexCoord> cells = plot.cells().asSet();
        for (HexCoord c : plot.cells().cells())
            if (HexClaimRules.sell(cells, c, HexLandView.kindOf(plot), s.settings(), Set.of(), Set.of()).valid()) out.add(c);
        return out;
    }

    /** The cells a one-hexagon mode can act on now: room to grow, or hexagons that can be sold. */
    static Set<HexCoord> targets(Situation s) { return s.mode() == Mode.SELL ? sellable(s) : growth(s); }

    /** Cells a plot could grow into now (expand mode), else empty. */
    public static Set<HexCoord> growth(Situation s) {
        if (s.mode() != Mode.EXPAND || s.plotId() == null) return Set.of();
        HexLandView.PlotInfo plot = s.view().plots().get(s.plotId());
        if (plot == null) return Set.of();
        return s.view().expansionOptions(s.plotId(), HexLandView.kindOf(plot), s.settings());
    }

    /** The state of a cell as this page paints it: in expand mode only the plot's growth cells are green. */
    public static CellState state(Situation s, HexLandView.Viewer viewer, Set<HexCoord> growth, HexCoord cell) {
        CellState state = paintedState(s, viewer, growth, cell);
        // Wild land is never green: homes may not go there, whatever the road or the plot next to it says.
        return state == CellState.FRONTAGE_FREE && s.mode() != Mode.SELL && s.wild().test(cell) ? CellState.FREE : state;
    }

    private static CellState paintedState(Situation s, HexLandView.Viewer viewer, Set<HexCoord> growth, HexCoord cell) {
        CellState state = s.view().cell(cell, viewer, null).state();
        if (s.mode() == Mode.PACKED && !s.packedSpots().isEmpty()) {
            // Green only where the packed home fits as it is (the move engine's list of destinations).
            if (s.packedSpots().contains(cell)) return CellState.FRONTAGE_FREE;
            return state == CellState.FRONTAGE_FREE ? CellState.FREE : state;
        }
        if (s.mode() == Mode.SELL) {
            if (growth.contains(cell)) return CellState.FRONTAGE_FREE;
            return state == CellState.FRONTAGE_FREE ? CellState.FREE : state;
        }
        if (s.mode() != Mode.EXPAND) return state;
        if (growth.contains(cell)) return CellState.FRONTAGE_FREE;
        return state == CellState.FRONTAGE_FREE ? CellState.FREE : state;
    }

    /** States and plot ids for every cell of a window, for the picture. */
    public static ClaimMapRenderer.Scene scene(Situation s, ClaimMapGeometry g, List<com.hexvane.eterniamod.housing.PlotRect> roads, Double px, Double pz) {
        HexLandView.Viewer viewer = viewer(s);
        Set<HexCoord> growth = targets(s);
        Map<HexCoord, CellState> states = new HashMap<>();
        Map<HexCoord, UUID> plots = new HashMap<>();
        for (HexCoord cell : g.visibleCells()) {
            states.put(cell, state(s, viewer, growth, cell));
            HexLandView.PlotInfo plot = s.view().plotAt(cell);
            if (plot != null) plots.put(cell, plot.plotId());
        }
        return new ClaimMapRenderer.Scene(g, states, plots, roads, px, pz);
    }

    /** The player's own plot in this view for this scope (their plot, or their guild's estate), or null. */
    public static HexLandView.PlotInfo ownPlot(HexLandView view, Account a, HousingRules.Scope scope) {
        if (a == null) return null;
        for (HexLandView.PlotInfo plot : view.plots().values()) {
            if (scope == HousingRules.Scope.GUILD_ROOT) {
                if (plot.ownerKind() == HexLandView.OwnerKind.GUILD && plot.ownerId() != null && plot.ownerId().equals(a.guild())) return plot;
            } else if (plot.ownerKind() == HexLandView.OwnerKind.PLAYER && a.player().equals(plot.ownerId())) return plot;
        }
        return null;
    }

    /** Ways to place the plot over the clicked cell, those the rules allow first. */
    public static List<Option> options(Situation s) {
        HexCoord cell = s.selected();
        if (cell == null || oneCell(s)) return List.of();
        HexLandView view = s.view();
        List<Set<HexCoord>> layouts = new ArrayList<>();
        if (s.mode() == Mode.PACKED) {
            PlotCells packed = packedCells(s);
            if (packed == null) return List.of();
            if (s.customLayout() != null) {
                var picked = s.customLayout();
                if (picked.isEmpty()) return List.of();
                var rule = picked.size() != packed.size() ? HexClaimRules.Result.of(Reason.SIZE, packed.size())
                    : s.packedRule() != null ? s.packedRule().apply(picked)
                    : com.hexvane.eterniamod.housing.relocation.HexRelocation.check(view.land(),kind(s.scope()),packed,picked,
                        s.scope() == HousingRules.Scope.GUILD_MEMBER ? view.guildLand(s.account().guild()) : Set.of());
                return List.of(new Option(picked, rule));
            }
            // The original layout keeps its exact shape and turn: only slide it so one of its cells sits on the click.
            for (HexCoord member : packed.cells()) {
                HexCoord shift = cell.minus(member);
                Set<HexCoord> placed = new LinkedHashSet<>();
                for (HexCoord c : packed.cells()) placed.add(c.plus(shift));
                layouts.add(Set.copyOf(placed));
            }
        } else {
            HexShape shape = startShape(s.account(), s.scope(), s.settings());
            layouts.addAll(shape == HexShape.SINGLE ? List.of(Set.of(cell)) : shape.placementsCovering(cell));
        }
        List<Option> valid = new ArrayList<>(), refused = new ArrayList<>();
        for (Set<HexCoord> layout : layouts) {
            HexClaimRules.Result r = s.mode() == Mode.PACKED ? (s.packedRule() != null ? s.packedRule().apply(layout) : packedCheck(s, layout)) : claimCheck(s, layout);
            (r.valid() ? valid : refused).add(new Option(layout, r));
        }
        // Keep a stable order inside each group so the arrows step predictably.
        valid.addAll(refused);
        return List.copyOf(valid);
    }

    static HexClaimRules.Result claimCheck(Situation s, Set<HexCoord> cells) {
        if (cells.stream().anyMatch(s.wild())) return HexClaimRules.Result.of(Reason.WILDERNESS);
        HexLandView view = s.view();
        Account a = s.account();
        UUID guild = a == null ? null : a.guild();
        if(s.scope()==HousingRules.Scope.GUILD_ROOT && a!=null && a.estate()==HousingService.State.ACTIVE)
            return accountReason(a,s.scope());
        // The account summary includes estates in every world and uses the configured plot limit.
        var candidate = new HexClaimRules.Candidate(kind(s.scope()), upgraded(a, s.scope()), a == null ? 0 : a.members(), false, s.localTesting());
        Set<HexCoord> anchors = s.scope() == HousingRules.Scope.GUILD_MEMBER ? view.guildLand(guild) : Set.of();
        return HexClaimRules.claim(view.land(), candidate, cells, anchors, s.settings());
    }

    /** A packed home's cells must all be free, and touch a road (or the guild's land for a member plot). */
    static HexClaimRules.Result packedCheck(Situation s, Set<HexCoord> cells) {
        var land = s.view().land();
        for (HexCoord c : cells) {
            if (land.street().contains(c)) return HexClaimRules.Result.of(Reason.STREET);
            if (land.owners().containsKey(c)) return HexClaimRules.Result.of(Reason.TAKEN);
            if (land.reserved().contains(c)) return HexClaimRules.Result.of(Reason.RESERVED);
            if (land.blocked().contains(c)) return HexClaimRules.Result.of(Reason.BLOCKED);
        }
        if (s.scope() == HousingRules.Scope.GUILD_MEMBER) {
            Set<HexCoord> anchors = s.view().guildLand(s.account() == null ? null : s.account().guild());
            boolean touches = cells.stream().anyMatch(c -> c.neighbors().stream().anyMatch(anchors::contains));
            return touches ? HexClaimRules.Result.of(Reason.ALLOWED) : HexClaimRules.Result.of(Reason.ANCHOR);
        }
        return cells.stream().anyMatch(land::frontage) ? HexClaimRules.Result.of(Reason.ALLOWED) : HexClaimRules.Result.of(Reason.ROAD);
    }

    static PlotCells packedCells(Situation s) {
        Account a = s.account();
        if (a == null) return null;
        return s.scope() == HousingRules.Scope.GUILD_ROOT ? a.packedEstate() : a.packedPersonal();
    }

    /** The cells a Claim press would commit now, or empty. */
    public static Set<HexCoord> chosen(Situation s) {
        if (s.selected() == null || s.mode() == Mode.SELL && s.knownPrice() < 0) return Set.of();
        if (oneCell(s)) return accountReason(s)==null && targets(s).contains(s.selected()) ? Set.of(s.selected()) : Set.of();
        List<Option> options = options(s);
        if (options.isEmpty()) return Set.of();
        Option o = options.get(Math.floorMod(s.option(), options.size()));
        return o.result().valid() && accountReason(s) == null ? o.cells() : Set.of();
    }

    private static HexClaimRules.Result accountReason(Situation s) {
        if (s.mode()!=Mode.SELL && s.scope()==HousingRules.Scope.GUILD_ROOT && s.account()!=null && s.account().members()<s.settings().guildEstateMembers()) return HexClaimRules.Result.of(Reason.MEMBERS,s.settings().guildEstateMembers());
        if (oneCell(s)) return null;
        HexClaimRules.Result r = accountReason(s.account(), s.scope());
        // In packed mode the packed slot is the point; any other account reason still stops the claim.
        if (s.mode() == Mode.PACKED && r != null && r.reason() == Reason.PACKED) return null;
        return r;
    }

    /** Cells to outline in the world: the picked layout, or (adding a hexagon) every cell the plot can grow into. */
    public static Set<HexCoord> focus(Situation s) {
        if (s.selected() != null) {
            if (oneCell(s)) return accountReason(s)==null && targets(s).contains(s.selected()) ? Set.of(s.selected()) : Set.of();
            List<Option> options = options(s);
            return options.isEmpty() ? Set.of() : options.get(Math.floorMod(s.option(), options.size())).cells();
        }
        return oneCell(s) ? targets(s) : Set.of();
    }

    /** Coins the commit will take (in sell mode, the coins it gives back). */
    public static long price(Situation s) {
        // The page knows the hexagon's role, what a sold one was bought for and how many plots the owner holds.
        if (s.knownPrice() >= 0) return s.knownPrice();
        if (s.mode() == Mode.SELL) return -1;
        if (s.mode() == Mode.EXPAND) {
            HexLandView.PlotInfo plot = s.plotId() == null ? null : s.view().plots().get(s.plotId());
            return plot == null ? 0 : s.settings().expansionPrice(plot.cells().size());
        }
        return s.mode() == Mode.PACKED ? 0 : s.settings().claimCoins();
    }

    // ------------------------------------------------------------------------------------------------------------
    // The side panel
    // ------------------------------------------------------------------------------------------------------------

    public static ClaimMapScreen.Panel panel(Situation s) {
        ClaimMapGeometry g = s.shown();
        Message kicker = text(switch (s.mode()) {
            case EXPAND -> "kicker.expand";
            case SELL -> "kicker.sell";
            case PACKED -> "kicker.packed";
            case CLAIM -> switch (s.scope()) {
                case PUBLIC -> "kicker.claim";
                case GUILD_MEMBER -> "kicker.member";
                case GUILD_ROOT -> "kicker.estate";
            };
        });
        // Plots beside a guild are gone (2026-11-19): every player plot stands on its own, so there is no scope to pick.
        boolean tabs = false;
        boolean estate = s.scope() == HousingRules.Scope.GUILD_ROOT;

        long price = price(s);
        Message cost = s.mode() == Mode.SELL && price < 0 ? text("cost.selectRefund")
            : s.mode() == Mode.SELL ? text("cost.refund").param("coins", s.settings().priceText(price))
            : price <= 0 ? text("cost.free") : text("cost.coins").param("coins", s.settings().priceText(price));
        Message ownLabel = text(estate ? "own.labelGuild" : "own.label");
        Message own = ownText(s);

        Set<HexCoord> chosen = chosen(s);
        boolean ready = !chosen.isEmpty() && !s.working();
        Message claimText = text(switch (s.mode()) {
            case CLAIM -> s.confirming() ? "claim.confirm" : "claim";
            case EXPAND -> s.confirming() ? "claim.expandConfirm" : "claim.expand";
            case SELL -> s.confirming() ? "claim.sellConfirm" : "claim.sell";
            case PACKED -> s.confirming() ? "claim.packedConfirm" : "claim.packed";
        });
        if (s.working()) claimText = text("claim.working");

        Message status;
        if (s.working()) status = text("status.working");
        else if (s.result() != null) status = s.result();
        else if (s.confirming() && ready) status = confirmText(s, chosen.size(), price);
        else status = null;

        Message sideKicker, title, body = null, shapeName = null, shapeText = null;
        boolean bodyWarning = false;
        CellState swatch = null;
        boolean prev = false, next = false;
        List<ClaimMapScreen.Mark> picks = List.of();
        boolean picksValid = true;
        ClaimMapScreen.Mark selected = null;
        if (s.selected() == null || g == null) {
            sideKicker = text("side.start");
            title = text("hint.title");
            HexClaimRules.Result blocked = accountReason(s);
            bodyWarning = s.account() != null && blocked != null && s.mode() == Mode.CLAIM;
            body = bodyWarning ? HexLand.message(blocked) : text(switch (s.mode()) {
                case CLAIM -> s.scope() == HousingRules.Scope.GUILD_MEMBER ? "hint.member" : "hint.claim";
                case EXPAND -> "hint.expand";
                case SELL -> "hint.sell";
                case PACKED -> "hint.packed";
            });
            if (status == null && s.mode() == Mode.EXPAND && plotFull(s)) status = text("status.full");
            else if (status == null && s.mode() == Mode.SELL && sellable(s).isEmpty()) status = text("status.noSell");
            else if (status == null && s.mode() == Mode.CLAIM && g != null && s.account() != null
                    && accountReason(s) == null && !anyGreen(s, g)) status = text("status.noneHere");
        } else {
            sideKicker = text("side.selected");
            HexLandView.Viewer viewer = viewer(s);
            HexLandView.CellInfo info = s.view().cell(s.selected(), viewer, s.names());
            CellState state = state(s, viewer, targets(s), s.selected());
            swatch = state;
            var centre = g.centre(s.selected());
            selected = new ClaimMapScreen.Mark(centre.x(), centre.y());
            HexLandView.PlotInfo selling = s.mode() == Mode.SELL && s.plotId() != null ? s.view().plots().get(s.plotId()) : null;
            if (selling != null && selling.cells().contains(s.selected())) {
                // Selling: green hexagons can go; the others say why not.
                if (state == CellState.FRONTAGE_FREE) {
                    title = text("cell.sell");
                    body = text("body.sell");
                    picks = ClaimMapScreen.marks(g, List.of(s.selected()));
                } else {
                    title = text("cell.mine");
                    bodyWarning = true;
                    body = HexLand.message(HexClaimRules.sell(selling.cells().asSet(), s.selected(), HexLandView.kindOf(selling), s.settings(), Set.of(), Set.of()));
                }
            } else switch (state) {
                case MINE -> { title = text("cell.mine"); body = text("body.mine"); }
                case MY_GUILD -> { title = owner(info, "cell.guild", "cell.myGuild"); body = text("body.myGuild"); }
                case OTHER_PLAYER -> { title = owner(info, "cell.player", "cell.neighbour"); body = HexLand.message(HexClaimRules.Result.of(Reason.TAKEN)); bodyWarning = true; }
                case OTHER_GUILD -> { title = owner(info, "cell.guild", "cell.otherGuild"); body = HexLand.message(HexClaimRules.Result.of(Reason.TAKEN)); bodyWarning = true; }
                case RESERVED -> { title = text("cell.reserved"); body = HexLand.message(HexClaimRules.Result.of(Reason.RESERVED)); bodyWarning = true; }
                case STREET -> { title = text("cell.street"); body = HexLand.message(HexClaimRules.Result.of(Reason.STREET)); bodyWarning = true; }
                default -> {
                    if (s.mode() == Mode.SELL) {
                        title = text("cell.open");
                        body = HexLand.message(HexClaimRules.Result.of(Reason.NOT_OWNED));
                        bodyWarning = true;
                    } else if (s.mode() == Mode.EXPAND) {
                        HexLandView.PlotInfo plot = s.plotId() == null ? null : s.view().plots().get(s.plotId());
                        if (state == CellState.FRONTAGE_FREE) {
                            title = text("cell.grow");
                            body = text("body.grow");
                            picks = ClaimMapScreen.marks(g, List.of(s.selected()));
                        } else {
                            HexClaimRules.Result r = plot == null ? HexClaimRules.Result.of(Reason.NO_PLOT)
                                : HexClaimRules.expand(s.view().land(), HexLandView.kindOf(plot), plot.cells().asSet(), s.selected(), s.settings());
                            title = text(r.reason() == Reason.BLOCKED ? "cell.blocked" : r.reason() == Reason.TOUCH ? "cell.farPlot" : "cell.open");
                            body = HexLand.message(r);
                            bodyWarning = !r.valid();
                        }
                    } else {
                        List<Option> options = options(s);
                        Option o = options.isEmpty() ? null : options.get(Math.floorMod(s.option(), options.size()));
                        HexClaimRules.Result blocked = accountReason(s);
                        boolean guildSide = s.scope() == HousingRules.Scope.GUILD_MEMBER;
                        if (o != null && o.result().valid()) {
                            title = text(guildSide ? "cell.frontageGuild" : "cell.frontage");
                            body = blocked != null ? HexLand.message(blocked) : text(guildSide ? "body.frontageGuild" : "body.frontage");
                            bodyWarning = blocked != null;
                        } else {
                            Reason why = o == null ? Reason.ROAD : o.result().reason();
                            title = text(switch (why) {
                                case ROAD -> "cell.far";
                                case ANCHOR -> "cell.farGuild";
                                case BLOCKED, ROAD_WORK -> "cell.blocked";
                                default -> "cell.open";
                            });
                            body = o == null ? text(guildSide ? "body.openGuild" : "body.open") : HexLand.message(o.result());
                            bodyWarning = true;
                        }
                        int size = o == null ? 1 : o.cells().size();
                        if (size > 1) {
                            HexShape shape = s.mode() == Mode.PACKED ? null : startShape(s.account(), s.scope(), s.settings());
                            shapeName = shape == null ? text("shape.packed").param("count", size)
                                : text("shape.name").param("shape", Message.translation("eternia_hexplots.shape." + shape.name().toLowerCase(Locale.ROOT))).param("count", size);
                            shapeText = text("shape.option").param("index", Math.floorMod(s.option(), options.size()) + 1).param("count", options.size());
                            prev = next = options.size() > 1;
                        }
                        if (o != null) {
                            picks = ClaimMapScreen.marks(g, o.cells());
                            picksValid = o.result().valid();
                        }
                    }
                }
            }
        }
        if (s.customLayout() != null && g != null && packedCells(s) != null) {
            int need = packedCells(s).size();
            title = text("layout.count").param("picked", s.customLayout().size()).param("total", need);
            body = text("layout.pick");
            bodyWarning = false;
            if (s.customLayout().size() == need && !ready && !s.working()) {
                var options = options(s);
                if (!options.isEmpty() && !options.getFirst().result().valid()) {
                    body = HexLand.message(options.getFirst().result());
                    bodyWarning = true;
                }
            }
            picks = ClaimMapScreen.marks(g, s.customLayout());
            picksValid = !bodyWarning;
            shapeName = null;
            shapeText = null;
            prev = next = false;
        }
        boolean claimEnabled = ready && (s.result() == null || !s.resultOk());
        return new ClaimMapScreen.Panel(kicker, tabs, s.scope() == HousingRules.Scope.GUILD_MEMBER, text("scope.mine"), text("scope.guild"),
            sideKicker, swatch, title, body, shapeName, shapeText, prev, next, cost, ownLabel, own, status,
            claimText, claimEnabled, s.confirming() && ready ? text("back") : null,
            s.picture(), s.loading(), selected, picks, picksValid,
            s.mode() == Mode.EXPAND ? text("legend.grow") : s.mode() == Mode.SELL ? text("legend.sell") : HexLand.stateName(CellState.FRONTAGE_FREE),
            !s.working() && s.result() != null && !s.resultOk(), bodyWarning);
    }

    /** True when some hexagon on screen is green (claimable, or room to grow). */
    static boolean anyGreen(Situation s, ClaimMapGeometry g) {
        HexLandView.Viewer viewer = viewer(s);
        Set<HexCoord> growth = targets(s);
        for (var slot : g.slots()) if (state(s, viewer, growth, slot.cell()) == CellState.FRONTAGE_FREE) return true;
        return false;
    }

    private static boolean plotFull(Situation s) {
        HexLandView.PlotInfo plot = s.plotId() == null ? null : s.view().plots().get(s.plotId());
        return plot != null && plot.cells().size() >= s.settings().maxCells(HexLandView.kindOf(plot));
    }

    private static Message ownText(Situation s) {
        HexLandView.PlotInfo plot = oneCell(s) && s.plotId() != null ? s.view().plots().get(s.plotId()) : ownPlot(s.view(), s.account(), s.scope());
        if (plot != null) {
            int max = s.settings().maxCells(HexLandView.kindOf(plot));
            int count = plot.cells().size();
            return count == 1 ? text("own.one").param("max", max) : text("own.cells").param("count", count).param("max", max);
        }
        if (s.mode() == Mode.PACKED || accountReasonIs(s, Reason.PACKED)) return text("own.packed");
        return text("own.none");
    }

    private static boolean accountReasonIs(Situation s, Reason reason) {
        HexClaimRules.Result r = accountReason(s.account(), s.scope());
        return r != null && r.reason() == reason;
    }

    private static Message confirmText(Situation s, int count, long price) {
        return switch (s.mode()) {
            case EXPAND -> text("status.confirmExpand").param("coins", s.settings().priceText(price));
            case SELL -> text(s.view().plots().get(s.plotId()).cells().size() == 1 ? "status.confirmFinalSale" : "status.confirmSell").param("coins", s.settings().priceText(price));
            case PACKED -> text("status.confirmPacked").param("count", count);
            case CLAIM -> price > 0 ? (count == 1 ? text("status.confirmOneCoins").param("coins", s.settings().priceText(price)) : text("status.confirmCoins").param("count", count).param("coins", s.settings().priceText(price)))
                : count == 1 ? text("status.confirmOne") : text("status.confirmFree").param("count", count);
        };
    }

    private static Message owner(HexLandView.CellInfo info, String named, String unnamed) {
        String name = info.ownerName();
        return name == null || name.isBlank() ? text(unnamed) : text(named).param("name", name);
    }

    static String coins(long amount) { return String.format(Locale.ROOT, "%,d", amount); }

    static Message text(String key) { return ClaimMapScreen.text(key); }
}
