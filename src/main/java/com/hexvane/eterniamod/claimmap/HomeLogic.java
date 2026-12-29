package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.claimmap.HomeAccount.Owned;
import com.hexvane.eterniamod.claimmap.HomeView.*;
import com.hexvane.eterniamod.domain.HexCounts;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.hexplots.HexClaimRules.Kind;
import com.hexvane.eterniamod.hexplots.HexClaimRules.Reason;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import com.hexvane.eterniamod.housing.relocation.HexRelocation;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hexvane.eterniamod.ui.ContentImages;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hypixel.hytale.server.core.Message;
import java.util.*;
import java.util.function.Function;

/**
 * What the Home screen says and allows for housing plots, worked out from what the player owns, the land on screen and
 * what they pressed. No world and no storage, so the page and the tests go through this one class.
 */
public final class HomeLogic {
    /** What houses and stations are called. Tests, which have no plugin to ask, use their own. */
    static java.util.function.UnaryOperator<String> naming = UiPresentation::contentName;

    private HomeLogic() {}

    /** What the right side is about. The last five belong to land in adventure worlds ({@link HomeWild}). */
    public enum Step { PLOT, PLACE, HEX, LOOK, BUY, NEW, DOWN, RENAME, MOVE, PACK, PACK_HOUSE, LAND, FRIENDS, FRIEND, ADD_FRIEND, GIVE_UP }

    /**
     * Everything on screen now. {@code plot} is the plot the right side is about, {@code selected} the pressed hex,
     * {@code option} which way a plot of several hexes is laid over it, {@code custom} hexes picked one by one for it.
     * {@code openWorlds} are the housing worlds that take plots now. {@code house} is the house being packed.
     * {@code here} is the world the player stands in and {@code adventure} its name when land is claimed there.
     */
    public record State(HomeAccount account, boolean guildTab, Step step, UUID plot, boolean production, HexCoord selected, int option,
                        Set<HexCoord> custom, int count, HomeLand land, String here, String adventure, boolean freeMoves, boolean localTesting,
                        boolean working, Message notice, boolean noticeGood, HomeWild.People people, Function<UUID, String> names,
                        Function<UUID, String> worldOf, Set<String> openWorlds, UUID house) {
        Owned owned() { return account.owned(guildTab); }

        HousingService.Property property() { return plot == null ? null : owned().plot(plot); }

        /** The chosen plot as it stands, when the land on screen holds it. */
        HomeLand.Plot standing() { return land == null || plot == null ? null : land.plots().get(plot); }

        HexLandView.PlotInfo info() { return land == null || land.view() == null || plot == null ? null : land.view().plots().get(plot); }

        State withLand(HomeLand next) {
            return new State(account, guildTab, step, plot, production, selected, option, custom, count, next, here, adventure, freeMoves, localTesting,
                working, notice, noticeGood, people, names, worldOf, openWorlds, house);
        }

        boolean guildPlots() { return guildTab && account.guild() != null; }
    }

    /** One way to lay a plot over the pressed hex, and what the rules say about it. */
    public record Option(Set<HexCoord> cells, HexClaimRules.Result result) {}

    // ------------------------------------------------------------------------------------------------------------
    // Rules
    // ------------------------------------------------------------------------------------------------------------

    static Kind kind(State s) { return s.guildPlots() ? Kind.GUILD_ESTATE : Kind.PUBLIC; }

    static PlotRules.Tier tier(State s) { return PlotRules.current().tier(s.guildPlots()); }

    static boolean inWorld(HexClaimRules.Result reason) { return reason.reason() == Reason.PLOT_IN_WORLD || reason.reason() == Reason.GUILD_PLOT_IN_WORLD; }

    /** Whether a new plot, or {@code packed} when it is set down, may stand in {@code world} beside the owner's others. */
    static boolean roomIn(Owned own, HousingService.Property packed, String world, Set<String> openWorlds) {
        int there = 0;
        for (var p : own.plots())
            if (p.slot().state() != HousingService.State.PACKED && p.location() != null && p.location().worldId().equals(world)) there++;
        var rules = PlotRules.current();
        if (packed == null || packed.location() == null) return rules.roomForNew(own.isGuild(), there);
        String from = packed.location().worldId();
        return rules.roomForPacked(own.isGuild(), there, world, from, openWorlds.contains(from));
    }

    /** Why this owner cannot start another plot now, or null. The claim checks the same things again. */
    static HexClaimRules.Result newPlotReason(State s) {
        var own = s.owned();
        for (var p : own.plots())
            if (p.slot().state() != HousingService.State.ACTIVE && p.slot().state() != HousingService.State.PACKED) return HexClaimRules.Result.of(Reason.RECOVERY);
        if (own.packed()) return HexClaimRules.Result.of(Reason.PACKED);
        if (own.extraPlots() < 1 && own.plots().size() >= tier(s).maxPlots()) return HexClaimRules.Result.of(own.isGuild() ? Reason.GUILD_PLOT_LIMIT : Reason.PLOT_LIMIT, tier(s).maxPlots());
        // With a world on screen it is about that world, otherwise about every world that takes plots.
        String shown = s.land() == null || s.land().adventure() ? null : s.land().world();
        if (shown != null ? !roomIn(own, null, shown, s.openWorlds())
            : !own.plots().isEmpty() && s.openWorlds().stream().noneMatch(world -> roomIn(own, null, world, s.openWorlds())))
            return HexClaimRules.Result.inWorld(own.isGuild());
        if (!own.mayClaim()) return HexClaimRules.Result.of(Reason.PERMISSION);
        int needed = HexPlotSettings.current().requiredGuildMembers(s.localTesting());
        if (own.isGuild() && s.account().members() < needed) return HexClaimRules.Result.of(Reason.MEMBERS, needed);
        return s.land() != null && s.land().closed() ? HexClaimRules.Result.of(Reason.CLAIMS_CLOSED) : null;
    }

    /** Hexes where the chosen plot could take one of this kind now. */
    static Set<HexCoord> growth(State s, Role role) {
        var info = s.info();
        var plot = s.standing();
        if (info == null || plot == null || s.land().closed()) return Set.of();
        var out = new LinkedHashSet<HexCoord>();
        for (HexCoord cell : s.land().view().expansionOptions(s.plot(), HexLandView.kindOf(info), HexPlotSettings.current()))
            if (!s.land().wild().contains(cell) && plot.roles().canAddAs(cell, role, tier(s).houseMax()) == null) out.add(cell);
        return out;
    }

    static Role role(State s) { return s.production() ? Role.PRODUCTION : Role.HOUSE; }

    /** Ways to lay the new or packed plot over the pressed hex, those the rules allow first. */
    static List<Option> options(State s) {
        if (s.land() == null || s.land().view() == null || s.selected() == null && s.custom() == null) return List.of();
        List<Set<HexCoord>> layouts = new ArrayList<>();
        PlotCells packed = null;
        if (s.step() == Step.DOWN) {
            packed = packedCells(s);
            if (packed == null) return List.of();
            if (s.custom() != null) {
                if (s.custom().isEmpty()) return List.of();
                layouts.add(s.custom());
            } else for (HexCoord member : packed.cells()) {
                // It keeps its shape and turn: only slide it so one of its hexes sits on the pressed one.
                HexCoord shift = s.selected().minus(member);
                var placed = new HashSet<HexCoord>();
                for (HexCoord c : packed.cells()) placed.add(c.plus(shift));
                layouts.add(Set.copyOf(placed));
            }
        } else {
            var shape = HexPlotSettings.current().startShape(kind(s), s.owned().larger());
            layouts.addAll(shape == HexShape.SINGLE ? List.of(Set.of(s.selected())) : shape.placementsCovering(s.selected()));
        }
        List<Option> good = new ArrayList<>(), bad = new ArrayList<>();
        for (var cells : layouts) {
            var result = check(s, packed, cells);
            (result.valid() ? good : bad).add(new Option(cells, result));
        }
        good.addAll(bad);
        return good;
    }

    private static HexClaimRules.Result check(State s, PlotCells packed, Set<HexCoord> cells) {
        var land = s.land();
        if (land.roadWork()) return HexClaimRules.Result.of(Reason.ROAD_WORK);
        if (cells.stream().anyMatch(land.wild()::contains)) return HexClaimRules.Result.of(Reason.WILDERNESS);
        if (packed != null && !roomIn(s.owned(), s.property(), land.world(), s.openWorlds())) return HexClaimRules.Result.inWorld(s.guildPlots());
        if (packed != null) return cells.size() != packed.size() ? HexClaimRules.Result.of(Reason.SIZE, packed.size())
            : HexRelocation.check(land.view().land(), kind(s), packed, cells, Set.of());
        return HexClaimRules.claim(land.view().land(), new HexClaimRules.Candidate(kind(s), s.owned().larger(), s.account().members(), false, s.localTesting()),
            cells, Set.of(), HexPlotSettings.current());
    }

    /** The layout on show, or null before a hex is pressed. */
    static Option option(State s) {
        var options = options(s);
        return options.isEmpty() ? null : options.get(Math.floorMod(s.option(), options.size()));
    }

    static PlotCells packedCells(State s) {
        var property = s.property();
        return property == null || property.slot().state() != HousingService.State.PACKED || property.location() == null ? null : property.location().cells();
    }

    /** Why the pressed hex of the player's plot cannot be picked up or changed to the other kind, or null. */
    static String hexRefusal(State s, boolean up) {
        if (s.selected() == null) return "Press one of your hexes first.";
        var plot = s.standing();
        if (plot == null || !plot.roles().cells().contains(s.selected())) return "This hex is not part of your plot.";
        if (!s.owned().mayResize()) return "Your guild role cannot change the guild's hexes.";
        String rule = up ? plot.roles().canPickUp(s.selected()) : plot.roles().canChange(s.selected(), tier(s).houseMax());
        if (rule != null) return switch (rule) {
            case "roleLastHouse" -> "Every plot keeps one house hex.";
            case "houseApart", "swapHouseTouch" -> "Your house hexes have to stay joined together.";
            case "roleProductionFull" -> "This plot already has all the production hexes it can hold.";
            case "roleHouseFull" -> "This plot already has all the house hexes it can hold.";
            case "roleHouseTouch" -> "A house hex has to touch one of your house hexes.";
            default -> "This hex cannot change right now.";
        };
        if (up && plot.houses().containsKey(s.selected())) return "A house stands on this hex. Pack that house first.";
        boolean makes = plot.roles().of(s.selected()) == Role.HOUSE;
        if (!up && s.owned().hexes().of(makes) < 1) return "You need a " + (makes ? "production" : "house") + " hex to swap it for.";
        return null;
    }

    // ------------------------------------------------------------------------------------------------------------
    // The map
    // ------------------------------------------------------------------------------------------------------------

    /** Every hex on the map with its colour. Green spots only show while the player is choosing one of them. */
    static ClaimMapRenderer.Scene scene(State s, Double x, Double z) {
        var land = s.land();
        var viewer = new HexLandView.Viewer(s.account().player(), s.account().guildId(), s.step() == Step.NEW && newPlotReason(s) == null ? kind(s) : null);
        Set<HexCoord> green = switch (s.step()) {
            case PLACE -> growth(s, role(s));
            case DOWN -> roomIn(s.owned(), s.property(), land.world(), s.openWorlds()) ? land.spots() : Set.of();
            default -> null;
        };
        var states = new HashMap<HexCoord, CellState>();
        var plots = new HashMap<HexCoord, UUID>();
        for (HexCoord cell : land.map().visibleCells()) {
            var state = land.view().cell(cell, viewer, null).state();
            if (green != null && green.contains(cell)) state = CellState.FRONTAGE_FREE;
            else if (state == CellState.FRONTAGE_FREE && (green != null || land.wild().contains(cell))) state = CellState.FREE;
            states.put(cell, state);
            var info = land.view().plotAt(cell);
            if (info != null) plots.put(cell, info.plotId());
        }
        return new ClaimMapRenderer.Scene(land.map(), states, plots, land.roads(), x, z, chosen(s.step(), s.plot()));
    }

    /** The plot outlined in white: the one the right side is about. A pressed hex is outlined alone. */
    static UUID chosen(Step step, UUID plot) {
        return switch (step) { case NEW, DOWN, LOOK, BUY, HEX -> null; default -> plot; };
    }

    /** House and production marks for the player's and their guild's plots. */
    static Map<HexCoord, Role> kinds(HomeLand land) {
        var out = new HashMap<HexCoord, Role>();
        land.plots().values().forEach(p -> out.putAll(p.roles().all()));
        return out;
    }

    private static Marks marks(State s) {
        if (s.land() == null || s.land().view() == null) return Marks.NONE;
        Collection<HexCoord> picks = List.of();
        boolean good = true;
        HexCoord selected = s.selected();
        Map<HexCoord, Role> kinds = Map.of();
        if (s.step() == Step.NEW || s.step() == Step.DOWN) {
            var option = option(s);
            if (option != null) {
                picks = option.cells();
                good = option.result().valid() || s.custom() != null && s.custom().size() < packedSize(s);
                var packed = packedCells(s);
                if (s.step() == Step.DOWN && packed != null && packed.size() == picks.size())
                    kinds = com.hexvane.eterniamod.production.HexRoles.packedPreview(s.plot(), packed, PlotCells.of(s.land().view().lattice(), picks), s.guildPlots());
            }
            selected = null;
        } else if (s.step() == Step.PLACE) {
            if (selected != null) { picks = Set.of(selected); good = growth(s, role(s)).contains(selected); }
            selected = null;
        }
        return new Marks(picks, good, selected, kinds, chips(s));
    }

    private static int packedSize(State s) { var packed = packedCells(s); return packed == null ? 0 : packed.size(); }

    private static List<Chip> chips(State s) {
        var out = new ArrayList<Chip>();
        for (var own : s.account().guild() == null ? List.of(s.account().mine()) : List.of(s.account().mine(), s.account().guild()))
            for (var p : own.plots()) {
                var info = s.land().view().plots().get(p.slot().propertyId());
                if (info != null) out.add(new Chip(own.name(p), info.cells().cells(), info.plotId().equals(s.plot())));
            }
        var option = s.step() == Step.NEW || s.step() == Step.DOWN ? option(s) : null;
        if (option != null && option.result().valid())
            out.add(new Chip(s.step() == Step.DOWN ? s.owned().name(s.property()) : s.owned().plots().isEmpty() ? "Your first plot" : "Your new plot", option.cells(), true));
        if (s.step() == Step.PLACE && s.selected() != null && growth(s, role(s)).contains(s.selected())) out.add(new Chip("Place here", Set.of(s.selected()), true));
        return out;
    }

    /** The hex nearest the middle of a group. */
    static HexCoord middle(Collection<HexCoord> cells) {
        return cells.stream().min(java.util.Comparator.comparingInt((HexCoord c) -> cells.stream().mapToInt(c::distance).sum()).thenComparing(HexCoord.READING_ORDER)).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------------------
    // The sides
    // ------------------------------------------------------------------------------------------------------------

    /** What the page builds the right side from. */
    static final class Side {
        final List<Part> parts = new ArrayList<>();
        Button main;
        final List<Button> more = new ArrayList<>();
        String green = "Free spot";

        void add(Part part) { parts.add(part); }
        void more(String text, String action) { more.add(new Button(text, action)); }
    }

    public static HomeView view(State s) {
        var side = new Side();
        if (s.land() != null && s.land().adventure() && s.step() != Step.BUY) HomeWild.side(s, side);
        else switch (s.step()) {
            case PLACE -> place(s, side);
            case HEX -> hex(s, side);
            case LOOK -> look(s, side);
            case BUY -> buy(s, side);
            case NEW -> fresh(s, side);
            case DOWN -> down(s, side);
            case RENAME -> rename(s, side);
            case MOVE, PACK -> move(s, side);
            case PACK_HOUSE -> packHouse(s, side);
            default -> plot(s, side);
        }
        if (s.working()) {
            side.main = side.main == null ? null : new Button("Working on it...", side.main.action(), false);
            side.more.replaceAll(b -> new Button(b.text(), b.action(), false));
        }
        return frame(s, side, s.land() != null && s.land().adventure() ? HomeWild.marks(s) : marks(s));
    }

    /** Shown until what the player owns has been read. */
    static HomeView opening(Message notice) {
        return new HomeView(List.of(), "Your plots", "", false, false, "Your hexes", new HexCard(0, "house hexes", false, false, false),
            new HexCard(0, "production hexes", false, false, false), List.of(new Head("Home", "Opening your home", null), new Text("Your plots and the map will be here in a moment.")),
            null, List.of(), notice, false, Marks.NONE, "Free spot", false, false);
    }

    private static HomeView frame(State s, Side side, Marks marks) {
        var own = s.owned();
        boolean guild = own.isGuild(), wild = s.land() != null && s.land().adventure();
        var rows = new ArrayList<Row>();
        if (s.adventure() != null) rows.add(new Row("EterniaMod/Icons/worlds.png", guild ? "Guild land here" : "Your land here",
            s.adventure(), false, wild, "Land"));
        for (var p : own.plots()) {
            UUID id = p.slot().propertyId();
            boolean on = !wild && id.equals(s.plot()) && s.step() != Step.NEW && s.step() != Step.LOOK;
            rows.add(new Row(rowPicture(own, p), own.name(p), rowSub(s, own, p), id.equals(s.account().travelHome()), on, "Plot:" + id));
        }
        var reason = newPlotReason(s.withLand(null));
        if (reason == null) {
            boolean first = own.plots().isEmpty();
            long price = own.plotPrice();
            rows.add(new Row(HomeScreen.GREEN_HEX, first ? guild ? "Your guild's first plot" : "Your first plot" : guild ? "New guild plot" : "New plot",
                price == 0 ? first ? "Free. Pick a spot." : "Free, in another world" : "In another world, " + crowns(price, guild), false, !wild && s.step() == Step.NEW, "New"));
        } else if (own.extraPlots() > 0 && inWorld(reason)) {
            // They can have more, but every world open now has their plot: say so instead of hiding it.
            rows.add(new Row(HomeScreen.EMPTY_HEX, "+" + own.extraPlots() + (guild ? " guild plot" : " housing plot") + (own.extraPlots() == 1 ? "" : "s"), own.extraPlots() == 1 ? "For another housing world" : "For other housing worlds", false, false, ""));
        }
        boolean placing = !wild && s.step() == Step.PLACE;
        return new HomeView(rows, guild ? "Guild plots" : "Your plots", own.plots().size() + " of " + own.canHave(), s.account().guild() != null, s.guildPlots(),
            guild ? "Your guild's hexes" : "Your hexes", card(s, false, placing), card(s, true, placing), side.parts, side.main, side.more,
            s.notice(), s.noticeGood(), marks, side.green, wild, wild ? HomeWild.mine(s) != null : !own.plots().isEmpty());
    }

    private static HexCard card(State s, boolean production, boolean placing) {
        var own = s.owned();
        long count = own.hexes().of(production);
        boolean on = placing && s.production() == production;
        boolean active = own.plots().stream().anyMatch(p -> p.slot().state() == HousingService.State.ACTIVE);
        return new HexCard(count, (production ? "production hex" : "house hex") + (count == 1 ? "" : "es"), on,
            on || count > 0 && own.mayResize() && active && !s.working(), !s.working());
    }

    private static String rowPicture(Owned own, HousingService.Property p) {
        if (p.slot().state() == HousingService.State.PACKED) return "EterniaMod/Icons/parcel.png";
        var houses = own.houses(p.slot().propertyId());
        return houses.isEmpty() ? "EterniaMod/Icons/plot.png" : ContentImages.path(houses.getFirst().content(), false);
    }

    private static String rowSub(State s, Owned own, HousingService.Property p) {
        if (p.slot().state() == HousingService.State.PACKED) return "Packed. Pick to set down.";
        if (p.slot().state() != HousingService.State.ACTIVE) return "Still being set up";
        if (p.location() == null || p.location().cells() == null) return "Older plot";
        var standing = s.land() == null ? null : s.land().plots().get(p.slot().propertyId());
        var kinds = standing != null ? standing.roles().all()
            : com.hexvane.eterniamod.production.HexRoles.packedPreview(p.slot().propertyId(), p.location().cells(), p.location().cells(), own.isGuild());
        if (kinds.isEmpty()) return hexes(p.location().cells().size(), "");
        long production = kinds.values().stream().filter(r -> r == Role.PRODUCTION).count();
        return (kinds.size() - production) + " house, " + production + " production";
    }

    private static void plot(State s, Side side) {
        var own = s.owned();
        var p = s.property();
        if (p == null) {
            side.add(new Head(own.isGuild() ? "Guild plots" : "Your plots", own.plots().isEmpty() ? "No plot yet" : "Pick a plot", null));
            var reason = newPlotReason(s);
            side.add(new Text(!own.plots().isEmpty() ? "Choose one of your plots on the left, or press it on the map."
                : reason == null ? "Your first plot is free." : plain(reason)));
            if (own.plots().isEmpty() && reason == null) side.main = new Button("Pick a plot", "New");
            return;
        }
        UUID id = p.slot().propertyId();
        var state = p.slot().state();
        String kicker = (own.isGuild() ? "Guild plot " : "Plot ") + own.number(id);
        String world = p.location() == null ? "" : s.worldOf().apply(id);
        side.add(new Head(kicker, own.name(p), own.isGuild() ? null : new Button("Rename", "Rename", !s.working())));
        if (state != HousingService.State.ACTIVE) {
            side.add(new Warn("This plot is still being set up", "It finishes by itself. Fix it if it takes long.", new Button("Fix my plot", "Fix", !s.working())));
            return;
        }
        boolean home = id.equals(s.account().travelHome());
        boolean canMove = own.mayMove() && !own.unfinished() && !s.working();
        String cost = !own.mayMove() ? "Your role cannot do this" : s.freeMoves() ? "Free right now"
            : own.moves() > 0 ? "Uses 1 of your " + own.moves() + (own.moves() == 1 ? " move" : " moves") : "You need a move credit";
        canMove &= s.freeMoves() || own.moves() > 0;
        side.add(new Tiles(new Tile("EterniaMod/Icons/worlds.png", "Go there", own.isGuild() ? "Travel to its edge" : world.isEmpty() ? "Travel to this plot" : world, "Go", !s.working()),
            own.isGuild() ? new Tile("EterniaMod/Icons/path.png", "Guild roads", "Plan roads on this plot", "Roads", !s.working())
                : home ? new Tile("EterniaMod/Icons/housing.png", "This is home", "/home brings you here", "Home", false)
                : new Tile("EterniaMod/Icons/housing.png", "Make this home", "/home will bring you here", "Home", !s.working())));
        side.add(new Tiles(new Tile("EterniaMod/Icons/move.png", "Move plot", cost, "Move", canMove), new Tile("EterniaMod/Icons/parcel.png", "Pack plot", cost, "Pack", canMove)));
        if (own.unfinished() && !s.working())
            side.add(new Warn("Something is out of place", "Nothing is lost. Fix it to go on.", new Button("Fix my plot", "Fix")));
        var houses = own.houses(id);
        if (houses.isEmpty()) side.add(new Thing("EterniaMod/Icons/housing.png", "No house here yet", own.isGuild() ? "Pick one your guild owns" : "Pick one from your Collection",
            new Button("Choose a house", "House", !s.working())));
        for (var house : houses) side.add(new Thing(ContentImages.path(house.content(), false), naming.apply(house.content()), own.isGuild() ? "Your guild's house on this plot" : "Your house on this plot",
            new Button("Pack house", "PackHouse:" + house.instance(), !s.working())));
        if (!houses.isEmpty()) side.add(new Thing("EterniaMod/Icons/housing.png", "Add another house", "As many as fit on your house hexes",
            new Button("Choose a house", "House", !s.working())));
        if (own.isGuild()) side.add(new Thing("EterniaMod/Icons/furnishing.png", "Guild decorations and stations", "Place them while you stand here", new Button("Browse", "Decorations", !s.working())));
        size(s, side, null);
        if (own.isGuild()) side.add(new Hint("EterniaMod/Icons/guild.png", "Guild hexes are shared. Your guild role decides who can place or pick them up."));
        else side.add(new Hint("EterniaMod/ClaimMap/HexSelected.png", "Press one of your hexes on the map to pick it up or swap it."));
    }

    private static void size(State s, Side side, Role ghost) {
        var tier = tier(s);
        var plot = s.standing();
        if (plot == null) return;
        side.add(new Size(ghost == null ? "Size of this plot" : "Size after placing", plot.roles().count(Role.HOUSE), tier.houseMax(),
            plot.roles().count(Role.PRODUCTION), tier.productionMax(), ghost));
    }

    private static void place(State s, Side side) {
        var p = s.property();
        side.green = "Fits here";
        String kind = s.production() ? "production hex" : "house hex";
        long count = s.owned().hexes().of(s.production());
        side.add(new Head(p == null ? "Your hexes" : s.owned().name(p), "Place a " + kind, null));
        side.more("Stop placing", "Back");
        if (s.standing() == null) { side.add(new Text("Pick the plot to add it to, on the left or on the map.")); return; }
        var spots = growth(s, role(s));
        if (spots.isEmpty()) {
            side.add(new Text(full(s) ? "This plot already has all the " + kind + "es it can hold." : "There is no room for a " + kind + " around this plot."));
            size(s, side, null);
            return;
        }
        side.add(new Text("Green spots touch your plot. Press one, then place your hex. You can keep going until you run out."));
        side.add(new Fact("Your " + kind + "es", count + " now, " + Math.max(0, count - 1) + " after this"));
        side.add(new Fact("Cost", "Nothing. You own this hex.", HomeScreen.GOLD));
        size(s, side, role(s));
        boolean ready = s.selected() != null && spots.contains(s.selected());
        side.main = new Button(ready ? "Place it here" : "Press a green spot", "PlaceHere", ready && count > 0);
    }

    private static boolean full(State s) {
        return s.standing().roles().count(role(s)) >= (s.production() ? tier(s).productionMax() : tier(s).houseMax());
    }

    private static void hex(State s, Side side) {
        var p = s.property();
        var plot = s.standing();
        if (p == null || plot == null || !plot.roles().cells().contains(s.selected())) { plot(s, side); return; }
        boolean production = plot.roles().of(s.selected()) == Role.PRODUCTION;
        String kind = production ? "production hex" : "house hex", other = production ? "house hex" : "production hex";
        side.add(new Head(s.owned().name(p), production ? "Production hex" : "House hex", null));
        side.add(new Text("Pick it up to use it somewhere else, on this plot or another one."));
        var stations = plot.stations().getOrDefault(s.selected(), Map.of());
        var houses = plot.houses().getOrDefault(s.selected(), List.of());
        if (!houses.isEmpty() || !stations.isEmpty()) side.add(new Kicker("On this hex"));
        for (String house : houses) side.add(new Thing(ContentImages.path(house, false), naming.apply(house), "Pack it before you pick this hex up", null));
        int shown = 0;
        for (var station : stations.entrySet()) {
            if (++shown > 3) { side.add(new Text("And " + (stations.size() - 3) + " more.")); break; }
            side.add(new Thing(ContentImages.path(station.getKey(), false), naming.apply(station.getKey()) + (station.getValue() > 1 ? " x" + station.getValue() : ""),
                "Goes back to your collection", null));
        }
        long count = s.owned().hexes().of(production);
        side.add(new Fact("Your " + kind + "es", count + " now, " + (count + 1) + " after this"));
        side.add(new Fact("The ground here", "Goes back to how it was"));
        String up = hexRefusal(s, true), swap = hexRefusal(s, false);
        side.add(new Text(up != null ? up : "Anything you built here by hand is cleared away."));
        side.main = new Button("Pick up this hex", "PickUp", up == null);
        side.more.add(new Button("Swap for one of your " + other + "es", "Swap", swap == null));
        side.more("Leave it here", "Back");
        if (swap != null && !swap.equals(up)) side.add(new Text(swap));
    }

    private static void look(State s, Side side) {
        side.more("Back to your plot", "Back");
        if (s.land() == null || s.selected() == null) { plot(s, side); return; }
        var land = s.land();
        var info = land.view().plotAt(s.selected());
        if (info != null) {
            String name = s.names().apply(info.ownerId());
            boolean guild = info.ownerKind() == HexLandView.OwnerKind.GUILD;
            side.add(new Head(guild ? "Guild land" : "A neighbor", name == null || name.isBlank() ? guild ? "Another guild" : "Someone's plot" : name, null));
            side.add(new Text("This hex is already taken."));
            return;
        }
        var state = land.view().cell(s.selected(), HexLandView.Viewer.browsing(s.account().player(), s.account().guildId()), null).state();
        side.add(new Head("On the map", state == CellState.STREET ? "A street" : land.wild().contains(s.selected()) ? "Wild land" : "Open land", null));
        if (state == CellState.STREET) { side.add(new Text("Streets stay open to everyone.")); return; }
        if (land.wild().contains(s.selected())) { side.add(new Text(plain(HexClaimRules.Result.of(Reason.WILDERNESS)))); return; }
        boolean any = false;
        for (boolean production : new boolean[] {true, false}) {
            if (!growth(s, production ? Role.PRODUCTION : Role.HOUSE).contains(s.selected()) || !s.owned().mayResize()) continue;
            any = true;
            if (s.owned().hexes().of(production) < 1) continue;
            var button = new Button("Place a " + (production ? "production" : "house") + " hex here", "PlaceNow:" + (production ? "production" : "house"));
            if (side.main == null) side.main = button; else side.more.addFirst(button);
        }
        boolean start = newPlotReason(s) == null && land.view().isFrontage(s.selected()) && land.view().isFree(s.selected());
        if (start) {
            var button = new Button(s.owned().plots().isEmpty() ? "Start your first plot here" : "Start a new plot here", "NewHere");
            if (side.main == null) side.main = button; else side.more.addFirst(button);
        }
        side.add(new Text(any ? side.main == null || start && side.main.action().equals("NewHere") ? "This touches your plot. Get more hexes to use it." : "This touches your plot, so you can add a hex here."
            : start ? "This spot is beside a road, so a plot can start here." : "Plots start beside a road, and your hexes have to touch your plot."));
    }

    private static void buy(State s, Side side) {
        var own = s.owned();
        long each = HexCounts.price(own.owner(), s.production()), total = each * s.count(), have = own.hexes().of(s.production());
        side.add(new Head(own.isGuild() ? "Your guild's hexes" : "Your hexes", "Get more hexes", null));
        side.add(new Text("Hexes are " + (own.isGuild() ? "your guild's" : "yours") + " to keep. Place them on any plot, pick them up and place them again."));
        side.add(new Pick(s.production(), crowns(HexCounts.price(own.owner(), false), false), crowns(HexCounts.price(own.owner(), true), false)));
        side.add(new Stepper(s.count(), s.count() > 1, s.count() < HexCounts.MAX_PURCHASE));
        side.add(new Fact("Total", crowns(total, false), HomeScreen.GOLD));
        boolean enough = own.crowns() >= total;
        side.add(new Fact(own.isGuild() ? "Guild Crowns" : "Your Crowns", enough ? number(own.crowns()) + " now, " + number(own.crowns() - total) + " after this"
            : number(own.crowns()) + ". You need " + number(total - own.crowns()) + " more.", enough ? HomeScreen.TEXT : HomeScreen.ALERT));
        side.add(new Fact("Your " + (s.production() ? "production" : "house") + " hexes", have + " now, " + (have + s.count()) + " after this"));
        if (!own.mayBuy()) side.add(new Text("Your guild role cannot spend the guild's Crowns."));
        side.main = new Button("Buy " + s.count() + " for " + crowns(total, false), "Buy", enough && own.mayBuy());
        side.more("Not now", "Back");
    }

    private static void fresh(State s, Side side) {
        var own = s.owned();
        boolean first = own.plots().isEmpty();
        long price = own.plotPrice();
        var reason = newPlotReason(s);
        side.add(new Head(first && !own.isGuild() ? "Welcome home" : own.isGuild() ? "Guild plots" : "Your plots",
            first ? own.isGuild() ? "Pick your guild's first plot" : "Pick your first plot" : "New plot", null));
        if (reason != null) { side.add(new Text(plain(reason))); side.more("Not now", "Back"); return; }
        if (!first) side.add(new Text((own.isGuild() ? "Your guild" : "You") + " can have " + Math.max(own.canHave(), own.plots().size() + 1) + " plots, one in each housing world. This one goes in " + (s.land() == null ? "another world" : s.land().worldName()) + "."));
        side.add(new Text(first && !own.isGuild() ? "Press a green spot beside a road. Your first plot is free, and you can move it later." : "Press a green spot beside a road to choose where it starts."));
        side.add(new Fact("Cost", price > 0 ? crowns(price, own.isGuild()) : "Free", HomeScreen.GOLD));
        boolean enough = own.crowns() >= price;
        if (price > 0) side.add(new Fact(own.isGuild() ? "Guild Crowns" : "Your Crowns", enough ? number(own.crowns()) + " now, " + number(own.crowns() - price) + " after this"
            : number(own.crowns()) + ". You need " + number(price - own.crowns()) + " more.", enough ? HomeScreen.TEXT : HomeScreen.ALERT));
        if (first && !own.isGuild()) {
            side.add(new Fact("Later", "You can add more hexes around it"));
            side.add(new Kicker("What happens next"));
            side.add(new Next(1, "Claim this spot"));
            side.add(new Next(2, "Choose a free house from your Collection"));
            side.add(new Next(3, "Place your production hex and a station"));
        } else {
            int free = PlotRules.current().productionFree(own.isGuild(), false);
            side.add(new Kicker("Comes with"));
            int houses = HexPlotSettings.current().startShape(kind(s), own.larger()).size();
            side.add(new Pair(HomeScreen.HOUSE_HEX, hexes(houses, "house "), "Placed on this spot", HomeScreen.PRODUCTION_HEX, hexes(free, "production "), own.isGuild() ? "Added to your guild's hexes" : "Added to your hexes"));
        }
        var option = option(s);
        boolean ready = option != null && option.result().valid();
        if (option != null && !ready) side.add(new Text(plain(option.result())));
        side.main = new Button(!ready ? "Press a green spot" : price > 0 ? "Claim for " + crowns(price, false) : "Claim this spot for free", "Claim", ready && enough);
        side.more("Show me another free spot", "Another");
        if (options(s).size() > 1) side.more("Try another shape", "Turn");
        if (!first) side.more("Not now", "Back");
    }

    private static void down(State s, Side side) {
        var own = s.owned();
        var p = s.property();
        var packed = packedCells(s);
        if (p == null || packed == null) { plot(s, side); return; }
        side.green = "Fits here";
        side.add(new Head("Packed plot", own.name(p), own.isGuild() ? null : new Button("Rename", "Rename", !s.working())));
        side.add(new Text(s.custom() != null ? "Press " + packed.size() + " hexes that touch each other. You have picked " + s.custom().size() + "."
            : "Press a green spot beside a road to set it down." + (packed.size() > 1 ? " The rest of the plot is shown around it." : "")));
        side.add(new Fact("Cost", own.owed() > 0 ? crowns(own.owed(), true) : "Free", HomeScreen.GOLD));
        if (own.owed() > 0) side.add(new Text("This plot came with an Eternal rank that ended early, so the guild pays for it now."));
        var option = option(s);
        boolean ready = option != null && option.result().valid();
        side.add(new Fact("Fits here", option == null ? "Press a spot to see" : ready ? packed.size() == 1 ? "Yes" : packed.size() == 2 ? "Yes, both hexes" : "Yes, all " + packed.size() + " hexes" : "Not here",
            option != null && !ready ? HomeScreen.ALERT : HomeScreen.TEXT));
        if (option != null && !ready) side.add(new Text(plain(option.result())));
        for (var house : own.houses(s.plot())) side.add(new Thing(ContentImages.path(house.content(), false), naming.apply(house.content()), "Comes back with the plot", null));
        side.main = new Button(!ready ? "Press a green spot" : own.owed() > 0 ? "Pay " + crowns(own.owed(), false) + " and set it down" : "Set down " + own.name(p) + " here", "SetDown",
            ready && own.mayMove() && own.crowns() >= own.owed());
        if (packed.size() > 1) {
            if (s.custom() == null && options(s).size() > 1) side.more("Try another way to fit", "Turn");
            side.more(s.custom() == null ? "Pick the hexes myself" : "Keep its shape", "Custom");
        }
        side.more("Not now", "Back");
    }

    private static void rename(State s, Side side) {
        var p = s.property();
        if (p == null) { plot(s, side); return; }
        side.add(new Head(s.owned().name(p), "Name your plot", null));
        side.add(new Text("This name shows on the map and on the leaderboards. Leave it empty to use the plot's number."));
        side.add(new Name(p.name() == null ? "" : p.name()));
        side.main = new Button("Save this name", "SaveName");
        side.more("Keep the old name", "Back");
    }

    private static void move(State s, Side side) {
        var p = s.property();
        if (p == null) { plot(s, side); return; }
        boolean pack = s.step() == Step.PACK;
        String name = s.owned().name(p);
        side.add(new Head(name, pack ? "Pack this plot" : "Move this plot", null));
        side.add(new Text(pack ? "Everything on the plot is kept safe, houses too. Set it down again from here whenever you like."
            : "Everything on the plot is packed first, houses too. Then you choose the new spot on the map."));
        long moves = s.owned().moves();
        side.add(new Fact("Cost", s.freeMoves() ? "Free right now" : "1 move credit", HomeScreen.GOLD));
        if (!s.freeMoves()) side.add(new Fact("Your moves", moves + " now, " + Math.max(0, moves - 1) + " after this"));
        size(s, side, null);
        side.add(new Text("Anyone standing on the plot is moved to the road beside it."));
        side.main = new Button(pack ? "Pack " + name : "Pack it and pick a spot", pack ? "PackNow" : "MoveNow");
        side.more("Not now", "Back");
    }

    private static void packHouse(State s, Side side) {
        String house = s.plot() == null ? null : s.owned().houses(s.plot()).stream()
            .filter(h -> h.instance().equals(s.house())).map(HomeAccount.House::content).findFirst().orElse(null);
        if (house == null) { plot(s, side); return; }
        side.add(new Head(s.owned().name(s.property()), "Pack this house", null));
        side.add(new Thing(ContentImages.path(house, false), naming.apply(house), "Goes back to " + (s.owned().isGuild() ? "your guild's houses" : "your Collection"), null));
        side.add(new Text("Decorations inside are packed too. You can place this house again, or choose another one."));
        boolean here = s.land() != null && s.land().world().equals(s.here());
        if (!here) side.add(new Text("Go to this plot first, then pack the house."));
        side.main = here ? new Button("Pack house", "PackHouseNow") : new Button("Go there", "Go");
        side.more("Not now", "Back");
    }

    // ------------------------------------------------------------------------------------------------------------

    static String plain(HexClaimRules.Result result) { return result.message(); }

    static String number(long amount) { return String.format(Locale.ROOT, "%,d", amount); }

    static String crowns(long amount, boolean guild) { return number(amount) + (guild ? " guild" : "") + (amount == 1 ? " Crown" : " Crowns"); }

    static String hexes(int count, String kind) { return count + " " + kind + (count == 1 ? "hex" : "hexes"); }
}
