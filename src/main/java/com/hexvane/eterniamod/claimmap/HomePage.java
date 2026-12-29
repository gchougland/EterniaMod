package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.boundary.BorderVisibility;
import com.hexvane.eterniamod.boundary.HexBorderFocus;
import com.hexvane.eterniamod.claimmap.HomeLogic.State;
import com.hexvane.eterniamod.claimmap.HomeLogic.Step;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.HexCounts;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.WildLandService;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.housing.HexCommitResult;
import com.hexvane.eterniamod.housing.HousingInventory;
import com.hexvane.eterniamod.housing.PlotRepair;
import com.hexvane.eterniamod.housing.PlayerReasons;
import com.hexvane.eterniamod.placement.BuildingPickupCommit;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.runtime.WorldDisplayNames;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hexvane.eterniamod.wildland.*;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.common.plugin.PluginIdentifier;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Home: every plot a player or their guild owns, the hexes they have in hand, the map, and everything they can do with
 * them, on one screen. The Journal, the housing deed and the housing commands all open this page.
 *
 * <p>Threads: every field belongs to the thread of the world the player stands in ({@link #here}). The land shown may be
 * in another world; it is read there once as a {@link HomeLand}. Storage is read on the menu workers and pictures are
 * painted on a small pool of their own. Both come back through {@link #back}.
 */
public final class HomePage extends EterniaInteractiveCustomUIPage<HomePage.Data> {
    private static final WorkerPools.Key<ExecutorService> PAINTERS =
        new WorkerPools.Key<>("HomePage", () -> Executors.newFixedThreadPool(2, Thread.ofPlatform().daemon(true).name("eternia-home-map-", 0).factory()));
    private static final Set<Step> LAND_STEPS = EnumSet.of(Step.LAND, Step.FRIENDS, Step.FRIEND, Step.ADD_FRIEND, Step.GIVE_UP);

    private static final long GLOW_MILLIS = 10 * 60 * 1000L;

    /** Where the page opens. {@code housing} shows plots even where land is claimed the adventure way. */
    public record Focus(boolean guild, boolean housing, Step step, UUID plot) {
        public static final Focus HOME = new Focus(false, false, null, null), GUILD = new Focus(true, true, null, null),
            GUILD_LAND = new Focus(true, false, null, null);
        static Focus setDown(boolean guild, UUID plot) { return new Focus(guild, true, Step.DOWN, plot); }
    }

    private final EterniaModPlugin plugin;
    private final World here;
    private final Focus focus;
    private final String adventure;
    private final Map<String, Predicate<HexCoord>> allowed = new ConcurrentHashMap<>();
    private final Set<HexCoord> seen = new HashSet<>();

    private HomeAccount account;
    private boolean started, settled, loading, loadAgain, working, finishing, good;
    private boolean guildTab, production = true;
    private Step step = Step.PLOT;
    private UUID plot, wantedPlot, house;
    private HexCoord selected;
    private int option, count = 1;
    private Set<HexCoord> custom;
    private Message notice;
    private HomeWild.People people = HomeWild.People.NONE;

    private volatile String viewed;
    private ClaimMapGeometry wanted, tilesAsked;
    private HomeLand land;
    private String picture;
    private int pictureSlot;
    private boolean painting, paintAgain;
    private List<Object> painted;
    private List<Runnable> stopListening = List.of();

    private HomePage(PlayerRef player, EterniaModPlugin plugin, World here, Focus focus) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.plugin = plugin;
        this.here = here;
        this.focus = focus;
        this.guildTab = focus.guild();
        this.adventure = WildProtection.covered(plugin, here) ? WorldDisplayNames.name(here.getName()) : null;
    }

    /** World thread. Finishes an open house placement first, as Home always has. */
    public static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, Focus focus) {
        if (HousingInventory.prepare(plugin, ref, store, player)) return;
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref, store, new HomePage(player, plugin, store.getExternalData().getWorld(), focus));
    }

    public static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) { open(plugin, ref, store, player, Focus.HOME); }

    /** A plot was packed to be moved. Shows where it can go, unless Home is open and already does. Any thread. */
    public static void packed(EterniaModPlugin plugin, PlayerRef player, boolean guild, UUID plot) {
        var ref = player.getReference();
        if (ref == null || !ref.isValid()) return;
        var store = ref.getStore();
        store.getExternalData().getWorld().execute(() -> {
            if (!ref.isValid()) return;
            Player component = store.getComponent(ref, Player.getComponentType());
            if (component != null && !(component.getPageManager().getCustomPage() instanceof HomePage)) open(plugin, ref, store, player, Focus.setDown(guild, plot));
        });
    }

    public void closeHome() { close(); }

    // ------------------------------------------------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------------------------------------------------

    @Override
    public void draw(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        var view = account == null ? HomeLogic.opening(notice) : HomeLogic.view(state());
        HomeScreen.Bind bind = (selector, action, slot) -> {
            var data = new EventData().append("Action", action);
            if (slot != null) data.append("Slot", slot);
            if (action.equals("SaveName")) for (int i = 0; i < view.side().size(); i++)
                if (view.side().get(i) instanceof HomeView.Name) data.append("@Name", HomeScreen.SIDE + "[" + i + "] #HNameField.Value");
            e.addEventBinding(CustomUIEventBindingType.Activating, selector, data, false);
        };
        var grid = wanted != null ? wanted : ClaimMapGeometry.centredOn(WildLandIndex.lattice(), 0, 0);
        HomeScreen.open(c, grid, bind);
        SocialUiBootstrap.journalTabs(c, "HOUSING", false, (selector, action) -> bind.on(selector, action, null));
        bindHome(e);
        showWallet(c, ref, store);
        contents(HomeScreen.SIDE, Arrays.asList(step, guildTab, plot, people.editing()));
        contents(HomeScreen.ROWS, guildTab);
        boolean waiting = account == null || wanted != null && (land == null || !land.map().equals(wanted) || !land.world().equals(viewed));
        HomeScreen.show(c, view, land == null ? null : land.map(), picture, viewed == null ? "" : WorldDisplayNames.name(viewed), waiting, BorderVisibility.of(ref, store), bind);
        // The spot being chosen also glows in the world when the player is there to see it.
        if (here.getName().equals(viewed) && view.marks().good() && !view.marks().picks().isEmpty())
            HexBorderFocus.show(playerRef.getUuid(), viewed, Set.copyOf(view.marks().picks()), GLOW_MILLIS);
        else HexBorderFocus.clear(playerRef.getUuid());
        if (!started) {
            started = true;
            stopListening = List.of(HexLandEvents.listen(this::landChanged), WildLand.listen(this::claimsChanged));
            load();
        }
    }

    private State state() {
        return new State(account, guildTab, step, plot, production, selected, option, custom == null ? null : Set.copyOf(custom), count, land, here.getName(), adventure,
            plugin.getFreeMoves().on(), plugin.getRuntimeConfig().local(), working, notice, good, people, HexLand.names(), this::worldOf, plugin.getTravel().openHousingWorlds(), house);
    }

    private String worldOf(UUID id) {
        var p = account.owned(guildTab).plot(id);
        return p == null || p.location() == null ? "" : WorldDisplayNames.name(p.location().worldId());
    }

    /** Hands back to the player's world, and drops the work when they closed the page or left. Any thread. */
    private void back(Runnable work) {
        try {
            here.execute(() -> {
                var ref = playerRef.getReference();
                if (isDismissed() || ref == null || !ref.isValid() || ref.getStore().getExternalData().getWorld() != here) return;
                work.run();
            });
        } catch (RuntimeException closing) {
            // The world is shutting down.
        }
    }

    private void say(String text, boolean ok) { say(Message.raw(text), ok); }
    private void say(Message text, boolean ok) { notice = text; good = ok; }

    /** Draws again, and paints again when the colours on the map changed meaning. */
    private void refresh() {
        if (account != null && wanted != null) {
            var key = paintKey();
            if (!key.equals(painted)) look();
        }
        rebuild();
    }

    private List<Object> paintKey() {
        Object green = step == Step.PLACE ? production : step == Step.DOWN ? plot : step == Step.NEW;
        return Arrays.asList(viewed, wanted, guildTab, green, HomeLogic.chosen(step, plot));
    }

    // ------------------------------------------------------------------------------------------------------------
    // Presses
    // ------------------------------------------------------------------------------------------------------------

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        back(() -> {
            try {
                if (act(ref, store, data)) refresh();
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Home action %s failed", data.action);
                working = finishing = false;
                say("That did not work. Try again.", false);
                refresh();
            }
        });
    }

    /** False when another page opened or nothing changed. */
    private boolean act(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        String action = data.action, arg = "";
        if (action.startsWith("nav:")) { SocialUiBootstrap.openJournalTab(ref, store, playerRef, action.substring(4)); return false; }
        int colon = action.indexOf(':');
        if (colon > 0) { arg = action.substring(colon + 1); action = action.substring(0, colon); }
        if (action.equals("Close")) { close(); return false; }
        if (action.equals("Borders")) {
            var mode = BorderVisibility.Mode.parse(arg);
            if (mode == null || mode == BorderVisibility.of(ref, store)) return false;
            BorderVisibility.set(ref, store, mode);
            return true;
        }
        if (account == null) return false;
        switch (action) {
            case "PanNorth" -> { return pan(0, -ClaimMapGeometry.PAN_ROWS); }
            case "PanSouth" -> { return pan(0, ClaimMapGeometry.PAN_ROWS); }
            case "PanWest" -> { return pan(-ClaimMapGeometry.PAN_COLUMNS, 0); }
            case "PanEast" -> { return pan(ClaimMapGeometry.PAN_COLUMNS, 0); }
            case "Recentre" -> { recentre(ref, store); return true; }
            case "FindPlot" -> { findPlot(); return true; }
            default -> { }
        }
        // Looking around is fine while something is being saved. Changing what is saved is not.
        if (working) return false;
        notice = null;
        var own = account.owned(guildTab);
        var property = plot == null ? null : own.plot(plot);
        switch (action) {
            case "Cell" -> { return press(parse(data.slot)); }
            case "Mine", "Guild" -> {
                boolean next = action.equals("Guild") && account.guild() != null;
                if (next == guildTab) return false;
                guildTab = next;
                if (showsAdventure()) land(); else chooseDefault();
            }
            case "Plot" -> choose(UUID.fromString(arg));
            case "Land" -> land();
            case "New" -> startNew();
            case "NewHere" -> { step = Step.NEW; option = 0; }
            case "Place" -> {
                boolean kind = arg.equals("production");
                if (step == Step.PLACE && production == kind) { overview(); break; }
                production = kind;
                if (property == null || property.slot().state() != HousingService.State.ACTIVE || showsAdventure()) {
                    var active = own.plots().stream().filter(p -> p.slot().state() == HousingService.State.ACTIVE)
                        .min(Comparator.comparing(p -> !p.location().worldId().equals(viewed))).orElse(null);
                    if (active == null) { say("Claim a plot first, then place your hexes around it.", false); break; }
                    choose(active.slot().propertyId());
                } else if (!property.location().worldId().equals(viewed)) choose(plot);
                step = Step.PLACE;
                selected = null;
            }
            case "PlaceNow" -> {
                production = arg.equals("production");
                step = Step.PLACE;
                placeHex();
            }
            case "PlaceHere" -> placeHex();
            case "PickUp" -> { if (HomeLogic.hexRefusal(state(), true) == null) hexChange(plugin.getClaims().pickUpHex(playerRef, world(property), plot, selected)); }
            case "Swap" -> { if (HomeLogic.hexRefusal(state(), false) == null) hexChange(plugin.getClaims().swapHex(playerRef, world(property), plot, selected)); }
            case "Get", "Kind" -> { production = arg.equals("production"); count = action.equals("Get") ? 1 : count; step = Step.BUY; }
            case "Less" -> count = Math.max(1, count - 1);
            case "More" -> count = Math.min(HexCounts.MAX_PURCHASE, count + 1);
            case "Buy" -> buy(ref, store);
            case "Another" -> seek();
            case "Turn" -> option++;
            case "Claim" -> claim(ref, store);
            case "Custom" -> { custom = custom == null ? new LinkedHashSet<>() : null; selected = null; option = 0; }
            case "SetDown" -> setDown(ref, store);
            case "Rename" -> step = Step.RENAME;
            case "SaveName" -> saveName(data.name);
            case "Move" -> step = Step.MOVE;
            case "Pack" -> step = Step.PACK;
            case "PackHouse" -> {
                try { house = UUID.fromString(arg); } catch (IllegalArgumentException unknown) { return true; }
                step = Step.PACK_HOUSE;
            }
            case "MoveNow", "PackNow" -> pack(action.equals("MoveNow"));
            case "PackHouseNow" -> packHouse(ref, store);
            case "Go" -> {
                close();
                if (guildTab) plugin.getTravel().visitPlot(playerRef, plot); else plugin.getTravel().goToOwnPlot(playerRef, plot);
                return false;
            }
            case "Home" -> run(plugin.getTravel().setTravelHome(playerRef, plot), ok -> {
                if (ok) say("This is your home now. Type /home to come back here.", true); else say("Your home could not be set. Try again.", false);
            });
            case "Roads" -> {
                if (!here.getName().equals(viewed)) { say("Go to your guild plot first, then plan its roads.", false); break; }
                com.hexvane.eterniamod.guildroads.GuildRoads.open(ref, store, playerRef);
                return false;
            }
            case "House" -> {
                if (guildTab) HousingInventory.guildHouses(plugin, ref, store, playerRef, own.owner());
                else SocialUiBootstrap.openHouses(ref, store, playerRef);
                return false;
            }
            case "Decorations" -> { if (guildTab) HousingInventory.guildDecorations(plugin, ref, store, playerRef, own.owner()); return false; }
            case "Fix" -> run(PlotRepair.fix(plugin, own.owner(), own.plots().stream().map(p -> p.slot().propertyId()).toList(), playerRef.getUuid()), ok -> {
                if (ok) say("Your plot is fixed. Nothing was lost.", true); else say(PlotRepair.AGAIN, false);
            });
            case "Back" -> { if (showsAdventure()) land(); else if (property == null) chooseDefault(); else overview(); }
            case "Add", "Release", "Abandon" -> wildChange(action);
            case "Friends", "AddFriend" -> { step = action.equals("Friends") ? Step.FRIENDS : Step.ADD_FRIEND; loadPeople(); }
            case "GiveUp" -> step = Step.GIVE_UP;
            case "Person" -> { people = people.edit(arg); step = Step.FRIEND; }
            case "Perm", "Unshare", "Share" -> trust(action, arg);
            default -> { return false; }
        }
        return true;
    }

    private boolean showsAdventure() { return adventure != null && here.getName().equals(viewed) && !focusHousing; }

    /** Set once a plot is opened, so the adventure land is only shown when the player asks for it. */
    private boolean focusHousing;

    private World world(HousingService.Property property) {
        World world = property == null || property.location() == null ? null : Universe.get().getWorld(property.location().worldId());
        if (world == null) throw new IllegalStateException("The plot's world is not open");
        return world;
    }

    private boolean press(int slot) {
        if (land == null || !land.world().equals(viewed)) return false;
        HexCoord cell = land.map().cellOfSlot(slot);
        if (cell == null) return false;
        if (land.adventure()) { step = Step.LAND; selected = cell; return true; }
        switch (step) {
            case NEW -> { selected = cell; option = 0; return true; }
            case DOWN -> {
                if (custom != null) {
                    var packed = HomeLogic.packedCells(state());
                    if (!custom.remove(cell)) { if (packed == null || custom.size() >= packed.size()) return false; custom.add(cell); }
                } else { selected = cell; option = 0; }
                return true;
            }
            default -> { }
        }
        var info = land.view().plotAt(cell);
        UUID id = info == null ? null : info.plotId();
        boolean mine = id != null && account.mine().plot(id) != null, theirs = id != null && account.guild() != null && account.guild().plot(id) != null;
        if (step == Step.PLACE) {
            if (mine != theirs && theirs == guildTab && !id.equals(plot)) { plot = id; selected = null; } else selected = cell;
            return true;
        }
        selected = cell;
        if (mine || theirs) { guildTab = theirs; plot = id; step = Step.HEX; return true; }
        step = Step.LOOK;
        // Open land beside any of these plots can join it, so the offer is about the plot it touches.
        for (var p : account.owned(guildTab).plots()) {
            UUID before = plot;
            plot = p.slot().propertyId();
            var s = state();
            if (HomeLogic.growth(s, com.hexvane.eterniamod.production.PlotRoles.Role.PRODUCTION).contains(cell)
                || HomeLogic.growth(s, com.hexvane.eterniamod.production.PlotRoles.Role.HOUSE).contains(cell)) break;
            plot = before;
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Where the page is
    // ------------------------------------------------------------------------------------------------------------

    /** The chosen plot, or the map to set it down when it is packed. */
    private void overview() {
        var p = plot == null ? null : account.owned(guildTab).plot(plot);
        step = p != null && p.slot().state() == HousingService.State.PACKED && step != Step.DOWN ? Step.DOWN : Step.PLOT;
        if (step == Step.PLOT && p != null && p.slot().state() == HousingService.State.PACKED) {
            var other = account.owned(guildTab).plots().stream().filter(o -> o.slot().state() == HousingService.State.ACTIVE).findFirst();
            plot = other.map(o -> o.slot().propertyId()).orElse(null);
            if (plot != null) centreOn(other.get());
        }
        selected = null;
        custom = null;
        option = 0;
    }

    private void land() {
        focusHousing = false;
        step = Step.LAND;
        selected = null;
        if (!here.getName().equals(viewed)) {
            var mine = mineHere();
            if (mine != null) viewAt(here.getName(), WildLandIndex.lattice(), HomeLogic.middle(mine.cells()));
            else { var at = position(); view(here.getName(), WildLandIndex.lattice(), at[0], at[1]); }
        }
    }

    private WildLandIndex.Land mineHere() {
        var owner = account.owned(guildTab).owner();
        for (var claim : WildLandIndex.world(here.getName()).values()) if (claim.owner().equals(owner)) return claim;
        return null;
    }

    private void choose(UUID id) {
        var p = account.owned(guildTab).plot(id);
        if (p == null) { chooseDefault(); return; }
        focusHousing = true;
        plot = id;
        selected = null;
        custom = null;
        option = 0;
        if (p.slot().state() == HousingService.State.PACKED) {
            step = Step.DOWN;
            String world = housingWorld(p.location() == null ? null : p.location().worldId(), p);
            if (world == null || !world.equals(viewed) || wanted == null) { viewSomewhere(world); seek(); }
        } else {
            step = Step.PLOT;
            centreOn(p);
        }
    }

    /** The plot to open with: the one they stand on, else home, else one in this world, else the first. */
    private void chooseDefault() {
        focusHousing = true;
        var own = account.owned(guildTab);
        var at = position();
        HousingService.Property best = null;
        int bestScore = -1;
        for (var p : own.plots()) {
            boolean inWorld = p.location() != null && p.location().worldId().equals(here.getName());
            int score = p.slot().state() != HousingService.State.ACTIVE ? 0
                : inWorld && p.location().containsColumn((int) Math.floor(at[0]), (int) Math.floor(at[1])) ? 4
                : p.slot().propertyId().equals(account.travelHome()) ? 3 : inWorld ? 2 : 1;
            if (score > bestScore) { best = p; bestScore = score; }
        }
        if (best != null) { choose(best.slot().propertyId()); return; }
        plot = null;
        startNew();
    }

    private void startNew() {
        focusHousing = true;
        step = Step.NEW;
        selected = null;
        option = 0;
        String world = housingWorld(viewed, null);
        if (world == null) {
            step = Step.PLOT;
            var refused = HomeLogic.newPlotReason(state().withLand(null));
            say(refused == null ? "No new plots can be claimed right now. Try again later."
                : HomeLogic.inWorld(refused) ? (account.owned(guildTab).isGuild() ? "Your guild has" : "You have") + " a plot in every housing world. You can add another when a new world opens."
                : HomeLogic.plain(refused), false);
            return;
        }
        if (!world.equals(viewed) || wanted == null) viewSomewhere(world);
        seek();
    }

    /**
     * The world the player is in, else {@code first}, else home's, else any, where a new plot (or {@code packed}) has room
     * beside the owner's others. Null without one.
     */
    private String housingWorld(String first, HousingService.Property packed) {
        var worlds = new LinkedHashSet<String>();
        if (HexLand.isHexWorld(here.getName())) worlds.add(here.getName());
        if (first != null) worlds.add(first);
        for (var p : account.mine().plots()) if (p.location() != null) worlds.add(p.location().worldId());
        worlds.addAll(new TreeSet<>(plugin.getTravel().housingWorlds()));
        var open = plugin.getTravel().openHousingWorlds();
        var own = account.owned(guildTab);
        // Closed worlds come last: they are only shown when nothing else is left, and say so themselves.
        var ordered = new ArrayList<>(worlds);
        ordered.sort(Comparator.comparing(world -> !open.contains(world)));
        for (String world : ordered) if (HomeLogic.roomIn(own, packed, world, open) && HexLand.isHexWorld(world) && HexLand.lattice(world).isPresent() && Universe.get().getWorld(world) != null) return world;
        return null;
    }

    private void viewSomewhere(String world) {
        if (world == null) return;
        var at = world.equals(here.getName()) ? position() : new double[] {0, 0};
        view(world, HexLand.lattice(world).orElseThrow(), at[0], at[1]);
    }

    private void centreOn(HousingService.Property p) {
        var place = p.location();
        if (place == null || HexLand.lattice(place.worldId()).isEmpty()) {
            viewed = place == null ? null : place.worldId();
            wanted = null;
            land = null;
            picture = null;
            return;
        }
        // The plot stays where it is on screen when all of it already shows.
        if (place.worldId().equals(viewed) && wanted != null && place.cells() != null && place.cells().cells().stream().allMatch(wanted::shows)) return;
        view(place.worldId(), HexLand.lattice(place.worldId()).get(), place.minX() + place.width() / 2.0, place.minZ() + place.depth() / 2.0);
    }

    private void viewAt(String world, HexLattice lattice, HexCoord cell) { view(world, lattice, lattice.centerX(cell), lattice.centerZ(cell)); }

    private void view(String world, HexLattice lattice, double x, double z) {
        // Land from another world must not answer for this one while its map loads.
        if (!world.equals(viewed)) { land = null; picture = null; }
        viewed = world;
        wanted = ClaimMapGeometry.centredOn(lattice, x, z);
    }

    private boolean pan(int columns, int rows) {
        if (wanted == null) return false;
        wanted = wanted.panned(columns, rows);
        return true;
    }

    private void recentre(Ref<EntityStore> ref, Store<EntityStore> store) {
        if (here.getName().equals(viewed) && wanted != null) { var at = position(); view(viewed, wanted.lattice(), at[0], at[1]); }
        else findPlot();
    }

    private void findPlot() {
        if (showsAdventure()) { var mine = mineHere(); if (mine != null) viewAt(viewed, WildLandIndex.lattice(), HomeLogic.middle(mine.cells())); return; }
        var own = account.owned(guildTab);
        var p = plot == null ? null : own.plot(plot);
        if (p == null || p.slot().state() != HousingService.State.ACTIVE) p = own.plots().stream().filter(o -> o.slot().state() == HousingService.State.ACTIVE).findFirst().orElse(null);
        if (p == null || p.location() == null || HexLand.lattice(p.location().worldId()).isEmpty()) return;
        view(p.location().worldId(), HexLand.lattice(p.location().worldId()).get(), p.location().minX() + p.location().width() / 2.0, p.location().minZ() + p.location().depth() / 2.0);
    }

    /** Finds the next free spot beside a street, here first and then in the other housing worlds, and shows it. */
    private void seek() {
        if (viewed == null || wanted == null) return;
        var worlds = new LinkedHashSet<String>();
        worlds.add(viewed);
        if (step == Step.NEW) {
            var open = plugin.getTravel().openHousingWorlds();
            worlds.addAll(new TreeSet<>(open));
            worlds.removeIf(world -> !HomeLogic.roomIn(account.owned(guildTab), null, world, open));
        }
        var lattice = wanted.lattice();
        var middle = wanted.cellAtPixel(wanted.pixelWidth() / 2.0, wanted.pixelHeight() / 2.0);
        seek(new ArrayDeque<>(worlds), step, lattice.centerX(middle), lattice.centerZ(middle), Set.copyOf(seen));
    }

    private void seek(Deque<String> worlds, Step asked, double x, double z, Set<HexCoord> skip) {
        String name = worlds.poll();
        if (name == null) {
            if (seen.isEmpty()) say("There is no free spot beside a road right now. Check again later.", false);
            else say("Those are all the free spots right now. Press this again to go through them once more.", true);
            seen.clear();
            refresh();
            return;
        }
        World target = HexLand.isHexWorld(name) ? Universe.get().getWorld(name) : null;
        Runnable next = () -> seek(worlds, asked, 0, 0, skip);
        if (target == null) { back(next); return; }
        on(target, () -> {
            var view = HexLand.view(plugin, target).orElse(null);
            HexCoord spot = view == null ? null : HomeLand.freeSpot(view, allowed(target, view.lattice()), x, z, skip);
            back(() -> {
                if (step != asked) return;
                if (spot == null) { next.run(); return; }
                seen.add(spot);
                viewAt(name, view.lattice(), spot);
                selected = asked == Step.NEW ? spot : null;
                option = 0;
                refresh();
            });
        }, next);
    }

    private Predicate<HexCoord> allowed(World target, HexLattice lattice) {
        return allowed.computeIfAbsent(target.getName() + lattice.id(), key -> HomeLand.allowed(target, lattice));
    }

    /** Runs {@code work} on {@code target}'s thread; {@code failed} on the page's own when that does not work out. */
    private void on(World target, Runnable work, Runnable failed) {
        try {
            target.execute(() -> {
                try { work.run(); }
                catch (RuntimeException failure) {
                    plugin.getLogger().atWarning().withCause(failure).log("Home could not read the land in %s", target.getName());
                    back(failed);
                }
            });
        } catch (RuntimeException closing) { back(failed); }
    }

    private double[] position() {
        var ref = playerRef.getReference();
        var at = ref == null || !ref.isValid() ? null : ref.getStore().getComponent(ref, TransformComponent.getComponentType());
        return at == null ? new double[] {0, 0} : new double[] {at.getPosition().x, at.getPosition().z};
    }

    // ------------------------------------------------------------------------------------------------------------
    // What the player owns
    // ------------------------------------------------------------------------------------------------------------

    private void load() {
        if (loading) { loadAgain = true; return; }
        loading = true;
        loadAgain = false;
        var worlds = plugin.getTravel().housingWorlds();
        UUID me = playerRef.getUuid();
        SocialUiBootstrap.supply(plugin.getServices(), () -> HomeAccount.load(plugin.getServices(), me, worlds)).whenComplete((loaded, failure) -> back(() -> {
            loading = false;
            if (loadAgain) load();
            else if (finishing) { finishing = false; working = false; }
            if (failure != null) {
                plugin.getLogger().atWarning().withCause(failure).log("Home could not load");
                say("Your home could not be loaded. Close this and open it again in a moment.", false);
            } else { account = loaded; settle(); }
            refresh();
        }));
    }

    /** Keeps the page on something that still exists after what the player owns was read again. */
    private void settle() {
        if (account.guild() == null) guildTab = false;
        if (wantedPlot != null && account.owned(guildTab).plot(wantedPlot) != null) { UUID id = wantedPlot; wantedPlot = null; choose(id); }
        if (!settled) {
            settled = true;
            focusHousing = focus.housing() || adventure == null;
            if (!focusHousing) { land(); if (focus.step() != null && LAND_STEPS.contains(focus.step()) && mineHere() != null) { step = focus.step(); loadPeople(); } }
            else if (focus.plot() != null && account.owned(guildTab).plot(focus.plot()) != null) choose(focus.plot());
            else chooseDefault();
            return;
        }
        if (LAND_STEPS.contains(step) || step == Step.NEW || step == Step.BUY) return;
        var p = plot == null ? null : account.owned(guildTab).plot(plot);
        if (p == null) { if (plot != null) chooseDefault(); return; }
        boolean packed = p.slot().state() == HousingService.State.PACKED;
        if (packed != (step == Step.DOWN) && step != Step.RENAME) choose(plot);
        if (step == Step.PLACE && account.owned(guildTab).hexes().of(production) < 1) overview();
    }

    private void landChanged(HexLandEvents.Change change) {
        if (isDismissed() || !change.world().equals(viewed)) return;
        back(() -> {
            if (land == null || land.adventure()) return;
            var ours = new HashSet<HexCoord>();
            for (var own : account == null ? List.<HomeAccount.Owned>of() : account.guild() == null ? List.of(account.mine()) : List.of(account.mine(), account.guild()))
                for (var p : own.plots()) if (p.location() != null && p.location().worldId().equals(change.world()) && p.location().cells() != null) ours.addAll(p.location().cells().cells());
            if (change.wholeWorld() || change.cells().stream().anyMatch(ours::contains)) load();
            if (change.wholeWorld() || change.cells().stream().anyMatch(new HashSet<>(land.map().visibleCells())::contains)) look();
        });
    }

    private void claimsChanged(String world) {
        if (isDismissed() || world != null && !world.equals(viewed)) return;
        back(() -> { if (land != null && land.adventure()) { load(); look(); } });
    }

    // ------------------------------------------------------------------------------------------------------------
    // The map
    // ------------------------------------------------------------------------------------------------------------

    /** Reads the land in view and paints it. At most one at a time, plus one waiting. */
    private void look() {
        if (account == null || wanted == null || viewed == null) return;
        painted = paintKey();
        if (painting) { paintAgain = true; return; }
        World target = Universe.get().getWorld(viewed);
        if (target == null) { say("That world is not open right now. Try again in a moment.", false); return; }
        painting = true;
        paintAgain = false;
        var g = wanted;
        var asked = state();
        UUID me = playerRef.getUuid(), guild = account.guildId();
        boolean wild = showsAdventure();
        var packedCells = step == Step.DOWN ? HomeLogic.packedCells(asked) : null;
        var packed = packedCells == null ? null : new HomeLand.Packed(packedCells, HomeLogic.kind(asked));
        double[] at = target == here ? position() : null;
        Runnable failed = () -> { painting = false; if (paintAgain) look(); };
        on(target, () -> {
            var view = wild ? null : HexLand.view(plugin, target).orElse(null);
            if (!wild && (view == null || !view.lattice().equals(g.lattice()))) { back(failed); return; }
            var read = wild ? HomeLand.adventure(plugin, target, g) : HomeLand.housing(plugin, target, view, g, me, guild, allowed(target, view.lattice()), packed);
            var maps = target.getWorldMapManager();
            var tiles = ClaimMapTiles.inMemory(maps, g);
            PAINTERS.get().execute(() -> {
                byte[] png = null;
                var next = wild ? read.withSharedLand(target) : read;
                try {
                    var s = asked.withLand(next);
                    Double x = at == null ? null : at[0], z = at == null ? null : at[1];
                    var image = ClaimMapRenderer.render(wild ? HomeWild.scene(s, x, z) : HomeLogic.scene(s, x, z), tiles.source());
                    if (!wild) ClaimMapRoleArt.paint(image, g, HomeLogic.kinds(next));
                    png = ClaimMapRenderer.png(image);
                } catch (RuntimeException failure) {
                    plugin.getLogger().atWarning().withCause(failure).log("Home map picture failed");
                }
                byte[] done = png;
                back(() -> show(next, done, maps, tiles));
            });
        }, failed);
    }

    private void show(HomeLand next, byte[] png, com.hypixel.hytale.server.core.universe.world.worldmap.WorldMapManager maps, ClaimMapTiles.Snapshot tiles) {
        painting = false;
        var g = next.map();
        boolean current = g.equals(wanted) && next.world().equals(viewed) && next.adventure() == showsAdventure();
        if (current && png != null) {
            // The same ground is already on screen: its facts count at once, its new picture a moment later.
            if (land != null && land.map().equals(g) && land.world().equals(next.world())) land = next;
            String path = ClaimMapAssets.assetPath(playerRef.getUuid(), ++pictureSlot);
            ClaimMapAssets.push(packId(), playerRef, path, png);
            back(() -> {
                if (!g.equals(wanted) || !next.world().equals(viewed)) return;
                land = next;
                picture = path;
                names(next);
                refresh();
            });
        }
        if (paintAgain || !current) { look(); return; }
        if (!tiles.missing().isEmpty() && !g.equals(tilesAsked)) {
            tilesAsked = g;
            ClaimMapTiles.request(maps, tiles.missing()).whenComplete((ignored, error) -> back(() -> { if (g.equals(wanted)) look(); }));
        }
    }

    /** Reads the names of neighbours the server has not met yet, so pressing their land can say whose it is. */
    private void names(HomeLand next) {
        if (next.view() == null) return;
        var unknown = new HashSet<UUID>();
        for (var info : next.view().plots().values()) if (HexLand.nameOf(info.ownerId()) == null) unknown.add(info.ownerId());
        if (!unknown.isEmpty()) SocialUiBootstrap.supply(plugin.getServices(), () -> { HexLand.loadNames(plugin.getServices(), unknown); return true; });
    }

    private String packId() { return new PluginIdentifier(plugin.getManifest()).toString(); }

    // ------------------------------------------------------------------------------------------------------------
    // Changes
    // ------------------------------------------------------------------------------------------------------------

    /** Runs one change: buttons wait for it, then everything is read again. {@code done} says how it went. */
    private <T> void run(CompletableFuture<T> change, Consumer<T> done) {
        working = true;
        change.whenComplete((result, failure) -> back(() -> {
            // Buttons stay held until what the player owns was read again, so nothing acts on the old counts.
            finishing = true;
            if (failure == null) done.accept(result);
            else say(reason(failure), false);
            load();
            look();
            refresh();
        }));
    }

    private String reason(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
        if ((cause instanceof DomainException || cause instanceof IllegalStateException) && cause.getMessage() != null) return PlayerReasons.plain(cause.getMessage());
        plugin.getLogger().atWarning().withCause(cause).log("A Home change did not finish");
        return "That did not finish. Try again in a moment.";
    }

    private void hexChange(CompletableFuture<HexCommitResult> change) {
        run(change, done -> {
            say(done.message(), done.ok());
            if (!done.ok()) return;
            selected = null;
            if (step == Step.HEX) step = Step.PLOT;
        });
    }

    private void placeHex() {
        var s = state();
        if (selected == null || s.owned().hexes().of(production) < 1 || !HomeLogic.growth(s, HomeLogic.role(s)).contains(selected)) return;
        hexChange(plugin.getClaims().placeHex(playerRef, world(s.property()), plot, selected, production));
    }

    private void claim(Ref<EntityStore> ref, Store<EntityStore> store) {
        var s = state();
        var choice = HomeLogic.option(s);
        long price = s.owned().plotPrice();
        if (step != Step.NEW || choice == null || !choice.result().valid() || HomeLogic.newPlotReason(s) != null) return;
        land(ref, store, choice, plugin.getClaims().claimCells(playerRef, viewedWorld(), PlotCells.of(land.view().lattice(), choice.cells()), HomeLogic.kind(s), price));
    }

    private void setDown(Ref<EntityStore> ref, Store<EntityStore> store) {
        var s = state();
        var choice = HomeLogic.option(s);
        if (step != Step.DOWN || choice == null || !choice.result().valid()) return;
        land(ref, store, choice, plugin.getClaims().claimCells(playerRef, viewedWorld(), PlotCells.of(land.view().lattice(), choice.cells()), HomeLogic.kind(s),
            s.property().slot().operationId()));
    }

    private World viewedWorld() {
        World world = viewed == null ? null : Universe.get().getWorld(viewed);
        if (world == null) throw new IllegalStateException("The world is not open");
        return world;
    }

    private void land(Ref<EntityStore> ref, Store<EntityStore> store, HomeLogic.Option choice, CompletableFuture<HexCommitResult> change) {
        run(change, done -> {
            say(done.message(), done.ok());
            if (!done.ok()) return;
            seen.clear();
            custom = null;
            selected = null;
            step = Step.PLOT;
            if (done.plotId() != null) wantedPlot = UUID.fromString(done.plotId());
            refreshWallet(ref, store);
        });
    }

    private void buy(Ref<EntityStore> ref, Store<EntityStore> store) {
        var own = account.owned(guildTab);
        long total = HexCounts.price(own.owner(), production) * count;
        if (step != Step.BUY || !own.mayBuy() || own.crowns() < total) return;
        UUID receipt = UUID.randomUUID(), me = playerRef.getUuid();
        boolean kind = production;
        int many = count;
        run(SocialUiBootstrap.supply(plugin.getServices(), () -> plugin.getServices().hexes().buy(own.owner(), me, kind, many, total, receipt)), now -> {
            count = 1;
            long have = now.of(kind);
            say((own.isGuild() ? "Your guild has " : "You have ") + have + (kind ? " production " : " house ") + (have == 1 ? "hex" : "hexes") + " now. Press Place to use " + (have == 1 ? "it." : "them."), true);
            refreshWallet(ref, store);
        });
    }

    private void saveName(String name) {
        var p = plot == null ? null : account.owned(guildTab).plot(plot);
        if (p == null || name == null || guildTab) return;
        UUID me = playerRef.getUuid(), id = plot;
        String before = p.name() == null ? "" : p.name();
        run(SocialUiBootstrap.supply(plugin.getServices(), () -> { plugin.getServices().housing().renamePersonalPlot(me, id, before, name); return true; }), ok -> {
            say("Your plot has its new name.", true);
            overview();
        });
    }

    private void pack(boolean move) {
        var p = plot == null ? null : account.owned(guildTab).plot(plot);
        if (p == null || p.slot().state() != HousingService.State.ACTIVE) return;
        World target = world(p);
        UUID id = plot;
        var asked = new CompletableFuture<Void>();
        on(target, () -> plugin.getPlotMover().request(target, id, playerRef, move).whenComplete((ok, failure) -> {
            if (failure == null) asked.complete(null); else asked.completeExceptionally(failure);
        }), () -> asked.completeExceptionally(new IllegalStateException("Your plot could not be packed. Try again in a moment.")));
        run(asked, ok -> {
            say(move ? "Your plot is packed. Now choose its new spot." : "Your plot is packed with everything on it. Set it down again whenever you like.", true);
            wantedPlot = id;
        });
    }

    private void packHouse(Ref<EntityStore> ref, Store<EntityStore> store) {
        if (plot == null || house == null || !here.getName().equals(viewed)) return;
        run(BuildingPickupCommit.pickup(ref, store, plot, house, plugin), packed -> {
            say("That house is packed." + (packed == 0 ? "" : packed == 1 ? " 1 decoration inside was packed too." : " " + packed + " decorations inside were packed too."), true);
            com.hexvane.eterniamod.hub.HubPlotVisibilityOverlay.refreshIfEnabled(playerRef, here, plugin);
            step = Step.PLOT;
        });
    }

    // ------------------------------------------------------------------------------------------------------------
    // Adventure land
    // ------------------------------------------------------------------------------------------------------------

    private void wildChange(String action) {
        if (land == null || !land.adventure()) return;
        var v = HomeWild.land(state());
        var mine = v.mine();
        UUID me = playerRef.getUuid();
        String world = here.getName();
        boolean add = action.equals("Add");
        if (add ? WildMapLogic.action(v) != WildMapLogic.Action.ADD || WildMapLogic.addReason(v) != null : mine == null) return;
        if (action.equals("Release") && WildMapLogic.action(v) != WildMapLogic.Action.RELEASE) return;
        var change = add ? WildLand.add(plugin, world, v.owner(), me, selected)
            : action.equals("Release") ? WildLand.release(plugin, world, mine.id(), me, selected) : WildLand.abandon(plugin, world, mine.id(), me);
        run(change, done -> {
            if (!done.ok()) { say(done.message(), false); return; }
            String coins = done.coins() == 0 ? null : WildMapLogic.coins(done.coins());
            say(add ? "This land is yours now." + (coins == null ? "" : " You paid " + coins + ".") : "You gave it up" + (coins == null ? "." : " and got back " + coins + "."), true);
            selected = null;
            step = Step.LAND;
        });
    }

    private void trust(String action, String arg) {
        var mine = land == null || !land.adventure() ? null : HomeWild.mine(state());
        String who = action.equals("Share") ? arg : people.editing();
        if (mine == null || who == null) return;
        var has = mine.trust().getOrDefault(who, Set.of());
        Set<WildPerm> next = EnumSet.noneOf(WildPerm.class);
        if (action.equals("Share")) next = WildPerm.DEFAULT_FRIEND;
        else if (action.equals("Perm")) {
            next.addAll(has);
            var perm = WildPerm.valueOf(arg);
            if (!next.remove(perm)) next.add(perm);
        }
        boolean stop = action.equals("Unshare");
        run(WildLand.trust(plugin, mine.id(), playerRef.getUuid(), who, Set.copyOf(next)), ok -> {
            if (stop) step = Step.FRIENDS; else { people = people.edit(who); step = Step.FRIEND; }
            loadPeople();
        });
    }

    /** Names of the friends of this land, then of friends and players online who could be added. */
    private void loadPeople() {
        var mine = mineHere();
        if (mine == null) return;
        UUID me = playerRef.getUuid();
        var trusted = mine.trust().keySet().stream().filter(who -> !who.equals(WildLandService.EVERYONE)).map(UUID::fromString).toList();
        var online = new LinkedHashMap<String, String>();
        for (PlayerRef other : Universe.get().getPlayers()) if (!other.getUuid().equals(me)) online.put(other.getUuid().toString(), other.getUsername());
        var services = plugin.getServices();
        SocialUiBootstrap.supply(services, () -> {
            var ids = services.friends().friendsNow(me).stream().map(com.hexvane.eterniamod.domain.FriendService.Friend::id).toList();
            var all = new HashSet<>(ids);
            all.addAll(trusted);
            var accounts = services.accounts().findAll(all);
            var friends = new HashMap<String, String>();
            for (UUID id : trusted) if (accounts.containsKey(id)) friends.put(id.toString(), accounts.get(id).displayName());
            var others = new LinkedHashMap<String, String>();
            for (UUID id : ids) others.put(id.toString(), accounts.containsKey(id) ? accounts.get(id).displayName() : "A friend");
            online.forEach(others::putIfAbsent);
            return new HomeWild.People(Map.copyOf(friends), Collections.unmodifiableMap(others), null);
        }).whenComplete((loaded, failure) -> back(() -> {
            if (failure != null) { say("Your friends could not be loaded. Try again in a moment.", false); }
            else people = loaded.edit(people.editing());
            refresh();
        }));
    }

    // ------------------------------------------------------------------------------------------------------------

    private static int parse(String slot) {
        try { return slot == null ? -1 : Integer.parseInt(slot.trim()); } catch (NumberFormatException bad) { return -1; }
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        stopListening.forEach(Runnable::run);
        stopListening = List.of();
        HexBorderFocus.clear(playerRef.getUuid());
        ClaimMapAssets.forget(packId(), playerRef.getUuid());
        super.onDismiss(ref, store);
    }

    public static final class Data {
        String action, slot, name;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("Slot", Codec.STRING), (d, v) -> d.slot = v, d -> d.slot).add()
            .append(new KeyedCodec<>("@Name", Codec.STRING), (d, v) -> d.name = v, d -> d.name).add().build();
    }
}
