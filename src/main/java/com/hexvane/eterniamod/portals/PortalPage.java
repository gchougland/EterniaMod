package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.domain.AccountService;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.PortalService;
import com.hexvane.eterniamod.domain.PortalService.*;
import com.hexvane.eterniamod.portals.PortalScreen.*;
import com.hexvane.eterniamod.runtime.TravelLanding;
import com.hexvane.eterniamod.runtime.WorldDisplayNames;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.RotationTuple;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nonnull;
import org.joml.Vector3d;
import org.joml.Vector3i;

/**
 * The teleporter screen, opened by using or walking onto a Teleporter pad. {@link PortalScreen} draws it; this class
 * holds what the player chose and does the work. Everything it reads or saves goes through the menu worker.
 */
public final class PortalPage extends EterniaInteractiveCustomUIPage<PortalPage.Data> {
    /** How far from the pad a player may stand and still travel from it. */
    static final double REACH = 6;
    /** Players this close to a pad are there, in blocks. */
    private static final double THERE = 24;
    /** Typing in the search box waits this long before the list changes, so quick typing is never cut short. */
    private static final long TYPING_MILLIS = 300;

    private final EterniaServices services;
    private final UUID actor;
    private final boolean staff;
    private final Map<String, String> routes = new HashMap<>();
    private Loaded loaded;
    /** The pad whose settings are open: this one, or another of the player's own. */
    private String subject;
    /** Looks being edited, null until something changes. */
    private Looks draft;
    private Tab tab = Tab.TRAVEL;
    private Filter filter = Filter.ALL;
    private Sort sort = Sort.VISITED;
    private String search = "", selected = "", confirm = "", notice, allowName = "";
    private boolean mapView, busy;
    private int shown = PortalScreen.STEP;
    private long generation, typed;

    PortalPage(PlayerRef player, Loaded loaded, PortalService.Visit visit, boolean staff) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.services = PortalBootstrap.plugin().getServices();
        this.actor = player.getUuid(); this.loaded = loaded; this.staff = staff; this.subject = loaded.here().id();
        this.notice = visit == PortalService.Visit.ADDED ? loaded.here().name() + " is now on your list and your map." : "";
    }

    /** Closing the menu while standing on the pad should not open it again at the next step. */
    @Override public void onDismiss(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        super.onDismiss(ref, store);
        var here = loaded.here();
        PortalBootstrap.arrivals().arrived(actor, here.world(), new Vector3i(here.x(), here.y(), here.z()));
    }

    boolean showing(String portalId) { return !isDismissed() && loaded.here().id().equals(portalId); }

    // ------------------------------------------------------------------------------------------------ drawing

    @Override protected Object shownPart() { return tab + (tab == Tab.SETTINGS ? subject : ""); }

    @Override public void draw(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder ui, @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        routes.clear();
        if (tab == Tab.SETTINGS && loaded.settings() == null) tab = Tab.TRAVEL;
        PortalScreen.show(ui, state(ref, store), (selector, route) -> bind(events, CustomUIEventBindingType.Activating, selector, route));
        bindHome(events);
        bind(events, CustomUIEventBindingType.ValueChanged, "#Search", "typed");
        bind(events, CustomUIEventBindingType.Validating, "#Search", "search");
        bind(events, CustomUIEventBindingType.Validating, "#AllowName", "allow");
        contents("#CardScroll", List.of(filter, sort, search));
    }

    private State state(Ref<EntityStore> ref, Store<EntityStore> store) {
        World world = store.getExternalData().getWorld();
        var here = loaded.here();
        var where = store.getComponent(ref, TransformComponent.getComponentType());
        double x = where == null ? here.x() + .5 : where.getPosition().x, z = where == null ? here.z() + .5 : where.getPosition().z;
        var list = loaded.seen().stream().filter(s -> s.portal().world().equals(world.getName())).toList();
        int limit = PortalPlacement.limit(PortalBootstrap.plugin().getMemories().level(actor, world.getGameplayConfig()));
        var settings = loaded.settings();
        if (settings != null && draft != null) settings = new Settings(settings.portal(), draft, settings.allowed(), settings.visits(), settings.last());
        var state = new State(actor, tab, here, WorldDisplayNames.name(world.getName()), x, z, list, elsewhere(world.getName()), limit, filter, sort, search, mapView, shown,
            selected, List.of(), settings, PortalBootstrap.map(world, actor), confirm, notice, busy, Instant.now());
        var chosen = tab == Tab.TRAVEL ? PortalScreen.shown(state, PortalScreen.results(state)) : null;
        return chosen == null ? state : state.with(there(world, chosen.portal()));
    }

    /** Other players at a pad right now. */
    private List<String> there(World world, Portal p) {
        var out = new ArrayList<String>();
        for (var other : world.getPlayerRefs()) {
            if (other.getUuid().equals(actor) || playerRef.getHiddenPlayersManager().isPlayerHidden(other.getUuid())) continue;
            var at = other.getTransform().getPosition();
            if (Math.hypot(p.x() + .5 - at.x, p.z() + .5 - at.z) <= THERE && Math.abs(p.y() - at.y) <= THERE) out.add(other.getUsername());
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private String elsewhere(String world) {
        var worlds = new TreeSet<String>(); int count = 0;
        for (var s : loaded.seen()) if (!s.portal().world().equals(world)) { count++; worlds.add(s.portal().world()); }
        if (count == 0) return "";
        return "You can also use " + PortalText.count(count, "teleporter") + " in " + (worlds.size() == 1 ? WorldDisplayNames.name(worlds.first()) : "other worlds")
            + ". Go to that world to use " + (count == 1 ? "it." : "them.");
    }

    private void bind(UIEventBuilder events, CustomUIEventBindingType type, String selector, String route) {
        String key = generation + ":" + routes.size(); routes.put(key, route);
        var d = new EventData().append("Action", key);
        if (tab == Tab.TRAVEL) d = d.append("@Search", "#Search.Value");
        if (tab == Tab.SETTINGS) d = d.append("@Name", "#NameField.Value").append("@Note", "#NoteField.Value").append("@Allow", "#AllowName.Value");
        events.addEventBinding(type, selector, d, false);
    }

    // ------------------------------------------------------------------------------------------------ events

    @Override public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Data data) {
        if (isDismissed()) return;
        String route = routes.get(data.action); if (route == null) return;
        if (data.search != null) search = cut(data.search, 40);
        if (tab == Tab.SETTINGS && loaded.settings() != null) {
            var looks = looks();
            draft = new Looks(data.name == null ? looks.name() : cut(data.name, PortalService.NAME_MAX), data.note == null ? looks.note() : cut(data.note, PortalService.NOTE_MAX), looks.kind(), looks.item());
            if (data.allow != null) allowName = cut(data.allow, 32);
        }
        if (route.equals("typed")) { typing(store.getExternalData().getWorld()); return; }
        if (route.equals("close")) { close(); return; }
        if (busy) return;
        String was = confirm; confirm = ""; notice = "";
        int colon = route.indexOf(':');
        String verb = colon < 0 ? route : route.substring(0, colon), arg = colon < 0 ? "" : route.substring(colon + 1);
        switch (verb) {
            case "tab" -> openTab(Tab.valueOf(arg));
            case "view" -> { mapView = arg.equals("map"); redraw(); }
            case "filter" -> { filter = Filter.valueOf(arg); shown = PortalScreen.STEP; redraw(); }
            case "sort" -> { sort = Sort.values()[(sort.ordinal() + 1) % Sort.values().length]; shown = PortalScreen.STEP; redraw(); }
            case "search" -> { shown = PortalScreen.STEP; redraw(); }
            case "more" -> { shown += PortalScreen.STEP; redraw(); }
            case "pick" -> pick(arg);
            case "locate" -> { selected = arg; mapView = true; redraw(); }
            case "go" -> travel(ref, store, arg);
            case "save" -> act(() -> { services.portals().save(actor, arg); return null; }, v -> {}, "Saved. You can find it under My teleporters.");
            case "unsave" -> act(() -> { services.portals().unsave(actor, arg); return null; }, v -> {}, "Taken off your saved teleporters.");
            case "forget" -> {
                if (!was.equals(route)) { confirm = route; notice = "Press Sure? to take it off your list. Step onto it again to add it back."; redraw(); return; }
                act(() -> { services.portals().forget(actor, arg); return null; }, v -> PortalBootstrap.index().changed(), "Taken off your list.");
            }
            case "report" -> {
                if (!was.equals(route)) { confirm = route; notice = "Press Sure? to tell the staff something is wrong with this teleporter."; redraw(); return; }
                act(() -> services.portals().report(actor, arg), sent -> reported(arg, sent), "Thank you. The staff will take a look.");
            }
            case "settings" -> { subject = arg; draft = null; act(() -> null, v -> tab = Tab.SETTINGS, ""); }
            case "kind" -> { var looks = looks(); var kind = Kind.valueOf(arg); draft = new Looks(looks.name(), looks.note(), looks.kind() == kind ? null : kind, looks.item()); redraw(); }
            case "item" -> { var looks = looks(); draft = new Looks(looks.name(), looks.note(), looks.kind(), arg.equals(PortalScreen.PLAIN_ITEM) ? "" : arg); redraw(); }
            case "hand" -> {
                ItemStack held = InventoryComponent.getItemInHand(store, ref);
                if (ItemStack.isEmpty(held)) { notice = "Hold an item first."; redraw(); return; }
                var looks = looks(); draft = new Looks(looks.name(), looks.note(), looks.kind(), held.getItemId()); notice = "Press Save changes to keep it."; redraw();
            }
            case "looks" -> { var l = looks(); String id = subject; act(() -> services.portals().describe(actor, staff, id, l.name(), l.note(), l.kind(), l.item()), p -> { draft = null; PortalBootstrap.index().put(p); }, "Changes saved."); }
            case "who" -> { var who = Who.valueOf(arg); String id = subject; act(() -> services.portals().setWho(actor, staff, id, who), p -> PortalBootstrap.index().put(p), "Saved."); }
            case "allow" -> {
                String name = allowName.strip(), id = subject;
                if (name.isEmpty()) { notice = "Type a player's name first."; redraw(); return; }
                act(() -> {
                    var account = services.accounts().findByName(name).orElseThrow(() -> new IllegalArgumentException("Nobody called " + name + " has played here yet."));
                    return services.portals().allow(actor, staff, id, account.id());
                }, p -> PortalBootstrap.index().put(p), name + " can use this teleporter.");
            }
            case "disallow" -> { UUID other = UUID.fromString(arg); String id = subject; act(() -> services.portals().disallow(actor, staff, id, other), p -> PortalBootstrap.index().put(p), "Removed."); }
            default -> { }
        }
    }

    private Looks looks() { return draft != null ? draft : loaded.settings().looks(); }
    private static String cut(String text, int max) { return text.length() > max ? text.substring(0, max) : text; }

    private void typing(World world) {
        long mine = ++typed;
        CompletableFuture.delayedExecutor(TYPING_MILLIS, TimeUnit.MILLISECONDS).execute(() -> {
            try { world.execute(() -> { if (mine == typed && !isDismissed() && !busy && tab == Tab.TRAVEL) { shown = PortalScreen.STEP; redraw(); } }); }
            catch (RuntimeException closing) { /* World is closing. */ }
        });
    }

    private void pick(String id) {
        // From My teleporters this opens the pad on the Travel tab. The one underfoot has nowhere to go.
        if (tab == Tab.MINE) { if (id.equals(loaded.here().id())) return; tab = Tab.TRAVEL; filter = Filter.ALL; search = ""; }
        selected = id; redraw();
    }

    private void openTab(Tab wanted) {
        // The search box starts empty whenever the Travel tab is drawn afresh.
        search = ""; shown = PortalScreen.STEP;
        if (wanted != Tab.SETTINGS && !subject.equals(loaded.here().id())) { subject = loaded.here().id(); draft = null; tab = wanted; act(() -> null, v -> {}, ""); return; }
        tab = wanted; redraw();
    }

    private void reported(String id, boolean sent) {
        if (!sent) { notice = "You already reported this one. The staff will take a look."; return; }
        var seen = loaded.seen().stream().filter(s -> s.portal().id().equals(id)).findFirst().orElse(null); if (seen == null) return;
        var p = seen.portal();
        PortalBootstrap.plugin().getLogger().atInfo().log("%s reported teleporter %s (%s) by %s", playerRef.getUsername(), p.name(), p.id(), p.ownerName());
        for (var online : Universe.get().getPlayers()) if (PortalBootstrap.staff(online.getUuid()))
            online.sendMessage(Message.raw(playerRef.getUsername() + " reported the teleporter " + p.name() + " by " + p.ownerName() + ". See /e admin teleporters."));
    }

    /** Rechecks everything, then sends the player to the destination pad in this world. */
    private void travel(Ref<EntityStore> ref, Store<EntityStore> store, String destination) {
        World world = store.getExternalData().getWorld();
        var where = store.getComponent(ref, TransformComponent.getComponentType());
        if (where == null) return;
        var me = where.getPosition(); var here = loaded.here();
        if (!here.world().equals(world.getName()) || Math.hypot(here.x() + .5 - me.x, here.z() + .5 - me.z) > REACH || Math.abs(here.y() - me.y) > REACH) {
            notice = "Step back onto the teleporter to travel."; redraw(); return;
        }
        busy = true; long version = ++generation; rebuild();
        SocialUiBootstrap.supply(services, () -> services.portals().trip(actor, here.id(), destination)).whenComplete((to, error) -> world.execute(() -> {
            if (isDismissed() || version != generation) return;
            if (error != null) { refresh(message(error)); return; }
            var pad = new Vector3i(to.x(), to.y(), to.z());
            TravelLanding.load(world, new Vector3d(to.x() + .5, to.y(), to.z() + .5), 1).whenComplete((done, loadError) -> world.execute(() -> {
                if (isDismissed() || version != generation || !ref.isValid()) return;
                if (loadError != null || !PortalBootstrap.isPortalBlock(PortalBootstrap.blockId(world, pad))) {
                    // The pad was removed in a way the game did not report (an old pad, or an edit tool). Clean it up.
                    if (loadError == null) SocialUiBootstrap.supply(services, () -> { services.portals().remove(to.id()); return null; }).thenRun(() -> PortalBootstrap.index().removed(to.id()));
                    refresh(loadError == null ? "That teleporter is gone." : "That teleporter could not be reached. Try again in a moment."); return;
                }
                close();
                PortalBootstrap.arrivals().arrived(actor, world.getName(), pad);
                var at = new Transform(new Vector3d(to.x() + .5, to.y() + .65, to.z() + .5), new Rotation3f(Float.NaN, facing(world, pad), Float.NaN));
                PortalBootstrap.plugin().getTravel().place(playerRef, world, at).thenAccept(ok -> {
                    if (!ok) { playerRef.sendMessage(Message.raw("The teleporter could not send you. Try again.")); return; }
                    SocialUiBootstrap.supply(services, () -> { services.portals().arrived(actor, to.id()); return null; }).exceptionally(failed -> {
                        PortalBootstrap.plugin().getLogger().atFine().withCause(failed).log("Could not count a teleporter visit"); return null;
                    });
                });
            }));
        }));
    }

    /** Step off the pad facing the way it points, as vanilla's warps do. */
    private static float facing(World world, Vector3i p) {
        var sectionRef = world.getChunkStore().getChunkSectionReferenceAtBlock(p.x, p.y, p.z);
        var section = sectionRef == null || !sectionRef.isValid() ? null : world.getChunkStore().getStore().getComponent(sectionRef, BlockSection.getComponentType());
        if (section == null) return Float.NaN;
        var rotation = RotationTuple.get(section.getRotationIndex(p.x, p.y, p.z));
        return (float) (rotation.yaw().getRadians() + Math.PI);
    }

    // ------------------------------------------------------------------------------------------------ loading

    private void refresh(String text) { act(() -> null, v -> {}, text); }

    private <T> void act(Supplier<T> action, Consumer<T> after, String text) {
        busy = true; long version = ++generation; rebuild();
        var ref = playerRef.getReference(); if (ref == null || !ref.isValid()) return;
        var world = ref.getStore().getExternalData().getWorld();
        String here = loaded.here().id(), about = subject;
        SocialUiBootstrap.supply(services, () -> { T result = action.get(); return Map.entry(Optional.ofNullable(result), Optional.ofNullable(load(services, actor, staff, here, about))); })
            .whenComplete((pair, error) -> world.execute(() -> {
                if (isDismissed() || !ref.isValid() || version != generation) return;
                busy = false;
                if (error != null) { notice = message(error); redraw(); return; }
                if (pair.getValue().isEmpty()) { close(); playerRef.sendMessage(Message.raw("This teleporter is gone.")); return; }
                loaded = pair.getValue().get(); notice = text;
                if (loaded.settings() == null || !loaded.settings().portal().id().equals(subject)) { subject = here; draft = null; }
                after.accept(pair.getKey().orElse(null));
                redraw();
            }));
    }

    /** What the screen shows from storage. {@code settings} is null when the player may not change the pad. */
    record Loaded(Portal here, List<Seen> seen, Settings settings) {}

    /** Menu worker. Null when the pad the player stands on is gone. */
    static Loaded load(EterniaServices services, UUID actor, boolean staff, String here, String subject) {
        return services.batch(() -> {
            var portals = services.portals();
            var pad = portals.find(here).orElse(null);
            if (pad == null) return null;
            var about = subject.equals(here) ? pad : portals.find(subject).orElse(pad);
            if (!PortalService.mayManage(about, actor, staff)) about = pad;
            return new Loaded(pad, portals.listNow(actor), PortalService.mayManage(about, actor, staff) ? settings(services, about) : null);
        });
    }

    private static Settings settings(EterniaServices services, Portal p) {
        var visits = services.portals().visitsNow(p);
        var last = visits.last().stream().limit(3).toList();
        var ids = new LinkedHashSet<>(p.allowed()); last.forEach(v -> ids.add(v.player()));
        var accounts = services.accounts().findAll(new ArrayList<>(ids));
        java.util.function.Function<UUID, String> name = id -> Optional.ofNullable(accounts.get(id)).map(AccountService.Account::displayName).orElse("Unknown");
        var allowed = p.allowed().stream().map(id -> new Person(id, name.apply(id))).sorted(Comparator.comparing(v -> v.name().toLowerCase(Locale.ROOT))).toList();
        return new Settings(p, Looks.of(p), allowed, visits, last.stream().map(v -> new PortalScreen.Visitor(name.apply(v.player()), v.at())).toList());
    }

    private static String message(Throwable error) {
        Throwable cause = error; while (cause.getCause() != null) cause = cause.getCause();
        return cause instanceof DomainException || cause instanceof IllegalArgumentException ? cause.getMessage() : "That did not work. Try again in a moment.";
    }

    private void redraw() { generation++; rebuild(); }

    public static final class Data {
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("@Search", Codec.STRING), (d, v) -> d.search = v, d -> d.search).add()
            .append(new KeyedCodec<>("@Name", Codec.STRING), (d, v) -> d.name = v, d -> d.name).add()
            .append(new KeyedCodec<>("@Note", Codec.STRING), (d, v) -> d.note = v, d -> d.note).add()
            .append(new KeyedCodec<>("@Allow", Codec.STRING), (d, v) -> d.allow = v, d -> d.allow).add().build();
        public String action, search, name, note, allow;
    }
}
