package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.party.PartyActions;
import com.hexvane.eterniamod.party.PartyRuntime;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.protocol.packets.interface_.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.annotation.Nonnull;

/**
 * The Party screen: your party's members with who leads, who is online and their health; Create, Leave and Disband;
 * Kick and Make leader for the leader; invites waiting for you with Accept and Decline; and online friends and players
 * nearby to invite. Store work runs on the menu executor; changes go through {@link PartyActions}.
 */
public final class PartyPage extends EterniaInteractiveCustomUIPage<PartyPage.Data> {
    static final int NEARBY_BLOCKS = 48, PICK_ROWS = 7, INVITE_ROWS = 3;

    private final SocialUiBootstrap.Registration registration;
    private final EterniaServices services;
    private final UUID actor;
    private final Map<String, String> routes = new HashMap<>();
    private Snapshot snapshot = Snapshot.EMPTY;
    private boolean busy, initial = true, loaded;
    private String confirm = "", status = "";
    private long generation;

    PartyPage(PlayerRef player, SocialUiBootstrap.Registration registration) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.registration = registration; services = registration.services; actor = player.getUuid();
    }

    // ------------------------------------------------------------------------------------------------ drawing

    @Override public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder ui, @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        routes.clear();
        bindHome(events);
        journalTabs(ui, events);
        draw(ui, snapshot, actor, busy, loaded, confirm, status, health(), (selector, route) -> bind(events, selector, route));
        if (initial) { initial = false; refresh(""); }
    }

    /** Health readings for the members, from the party HUD's last pass. */
    private Map<UUID, PartyRuntime.Health> health() {
        var runtime = PartyRuntime.get();
        var out = new HashMap<UUID, PartyRuntime.Health>();
        if (runtime != null) for (var m : snapshot.members) { var h = runtime.health(m.id); if (h != null) out.put(m.id, h); }
        return out;
    }

    interface Binder { void bind(String selector, String route); }

    /** Everything the page shows for a state, after the top tabs. Package private so the render check sends exactly this. */
    static void draw(UICommandBuilder ui, Snapshot s, UUID me, boolean busy, boolean loaded, String confirm, String status,
                     Map<UUID, PartyRuntime.Health> health, Binder bind) {
        boolean inParty = !s.members.isEmpty();
        boolean leader = inParty && me.equals(s.leader);
        ui.set("#PartyTitle.TextSpans", Message.raw("Party"));
        ui.set("#PartyKicker.TextSpans", Message.raw(!inParty ? "Not in a party" : s.members.size() + " of " + PartyService.CAPACITY_LIMIT + (leader ? " · You lead" : "")));
        ui.set("#PartyAbout.TextSpans", Message.raw(!inParty
            ? "Play together with up to " + PartyService.CAPACITY_LIMIT + " friends. Party members share a chat channel and see each other's health."
            : leader ? "You lead this party. Invite players, hand over the lead or remove someone from the member list."
            : "Talk in the Party chat channel. Party members see each other's health on screen."));
        button(ui, bind, "#PartyCreate", "Create party", "create", !inParty, busy);
        button(ui, bind, "#PartyLeave", confirm.equals("leave") ? "Press again to leave" : "Leave party", "leave", inParty, busy);
        button(ui, bind, "#PartyDisband", confirm.equals("disband") ? "Press again to disband" : "Disband", "disband", leader, busy);
        ui.set("#PartyStatus.TextSpans", Message.raw(busy ? "Working…" : status));

        ui.set("#MembersHead.TextSpans", Message.raw(inParty ? "Members" : "Your party"));
        ui.set("#MembersCount.TextSpans", Message.raw(inParty ? s.members.size() + " / " + PartyService.CAPACITY_LIMIT : ""));
        ui.set("#Members.Visible", inParty);
        ui.set("#MembersEmpty.Visible", !inParty);
        ui.set("#EmptyTitle.TextSpans", Message.raw(!loaded ? "Opening your party…" : "You are not in a party"));
        ui.set("#EmptyText.TextSpans", Message.raw(!loaded ? "" : s.invites.isEmpty() ? "Press Create party, then invite friends or players nearby." : "Press Create party, or answer an invite on the right."));
        for (int i = 0; i < s.members.size(); i++) {
            Person p = s.members.get(i);
            String row = "#Members[" + i + "]";
            ui.append("#Members", "EterniaMod/PartyMember.ui");
            ui.set(row + " #PInitial.TextSpans", Message.raw(initial(p.name)));
            ui.set(row + " #PCrown.Visible", p.id.equals(s.leader));
            ui.set(row + " #PName.TextSpans", Message.raw(fit(p.name + (p.id.equals(me) ? " (you)" : ""), 22)));
            ui.setObject(row + " #PDot.Background", colour(p.online() ? "#6fd08c" : "#5a6b68"));
            ui.set(row + " #PWhere.TextSpans", Message.raw(p.online() ? fit(p.where, 26) : "Offline"));
            var h = p.online() ? health.get(p.id) : null;
            ui.set(row + " #PHealth.TextSpans", Message.raw(h == null ? (p.online() ? "Health unknown" : "Away") : "Health " + Math.round(h.value()) + " / " + Math.round(h.max())));
            int amount = h == null ? 0 : Math.round(h.fraction() * 1000);
            ui.set(row + " #PFill.Visible", amount > 0);
            ui.set(row + " #PRest.Visible", amount < 1000);
            ui.set(row + " #PFill.FlexWeight", Math.max(1, amount));
            ui.set(row + " #PRest.FlexWeight", Math.max(1, 1000 - amount));
            if (h != null) ui.setObject(row + " #PFill.Background", colour(h.fraction() > 0.5f ? "#6fd08c" : h.fraction() > 0.25f ? "#e3a83a" : "#e0604f"));
            boolean manage = leader && !p.id.equals(me);
            button(ui, bind, row + " #PLead", "Make leader", "promote:" + p.id, manage, busy);
            button(ui, bind, row + " #PKick", confirm.equals("kick:" + p.id) ? "Sure?" : "Kick", "kick:" + p.id, manage, busy);
        }

        // Invites to you, while you are free to take one.
        ui.set("#InvitesBox.Visible", !inParty);
        int shown = 0;
        if (!inParty) for (Invite in : s.invites) {
            if (shown >= INVITE_ROWS) break;
            String row = "#Invites[" + shown++ + "]";
            ui.append("#Invites", "EterniaMod/FriendRequest.ui");
            ui.set(row + " #QInitial.TextSpans", Message.raw(initial(in.leaderName)));
            ui.set(row + " #QName.TextSpans", Message.raw(fit(in.leaderName + "'s party", 26)));
            ui.set(row + " #QLine.TextSpans", Message.raw(in.members + (in.members == 1 ? " member" : " members") + "  ·  " + minutes(in.expires) + " left"));
            // Narrower buttons than the friend rows, so the line beside them fits.
            ui.setObject(row + " #QYes.Anchor", buttonAnchor(104, 8));
            ui.setObject(row + " #QNo.Anchor", buttonAnchor(112, 0));
            button(ui, bind, row + " #QYes", "Accept", "accept:" + in.party, true, busy);
            button(ui, bind, row + " #QNo", "Decline", "decline:" + in.party, true, busy);
        }
        ui.set("#InvitesNote.TextSpans", Message.raw(s.invites.isEmpty() ? "Nobody has invited you right now." : "Invites end after 15 minutes."));

        // Players to invite: online friends first, then anyone nearby.
        boolean canInvite = leader && s.members.size() < PartyService.CAPACITY_LIMIT;
        ui.set("#Pick.Visible", canInvite);
        ui.set("#PickNote.TextSpans", Message.raw(!inParty ? "Create a party first, then invite your online friends or players near you."
            : !leader ? "Only the party leader can invite players."
            : !canInvite ? "Your party is full."
            : s.candidates.isEmpty() ? "None of your friends are online and nobody is near you." : "Online friends and players within " + NEARBY_BLOCKS + " blocks."));
        if (canInvite) for (int i = 0; i < Math.min(PICK_ROWS, s.candidates.size()); i++) {
            Candidate c = s.candidates.get(i);
            String row = "#Pick[" + i + "]";
            ui.append("#Pick", "EterniaMod/FriendRequest.ui");
            ui.set(row + " #QInitial.TextSpans", Message.raw(initial(c.name)));
            ui.set(row + " #QName.TextSpans", Message.raw(fit(c.name, 24)));
            ui.set(row + " #QLine.TextSpans", Message.raw((c.friend ? "Friend" : "Nearby") + "  ·  " + fit(c.where, 26) + (c.inParty ? "  ·  In a party" : "")));
            button(ui, bind, row + " #QYes", c.invited ? "Invited" : "Invite", c.inParty || c.invited ? "" : "invite:" + c.id, true, busy);
            ui.set(row + " #QNo.Visible", false);
        }
    }

    private void journalTabs(UICommandBuilder ui, UIEventBuilder events) {
        ui.append("EterniaMod/PartyPage.ui");
        var sections = EterniaServicesPage.journalSections();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            boolean mine = section == EterniaServicesPage.Section.PARTY;
            String tab = com.hexvane.eterniamod.ui.JournalChrome.navTab(ui, i, EterniaServicesPage.journalTabLabel(section), EterniaServicesPage.journalTabIcon(section), mine, busy);
            if (!mine) bind(events, tab, "nav:" + section.name());
        }
        bind(events, "#Close", "close");
    }

    private static void button(UICommandBuilder ui, Binder bind, String selector, String label, String route, boolean visible, boolean busy) {
        ui.set(selector + ".TextSpans", Message.raw(label)); ui.set(selector + ".Visible", visible); ui.set(selector + ".Disabled", busy || route.isEmpty());
        if (visible && !route.isEmpty()) bind.bind(selector, route);
    }

    private void bind(UIEventBuilder events, String selector, String route) {
        String key = generation + ":" + routes.size(); routes.put(key, route);
        events.addEventBinding(CustomUIEventBindingType.Activating, selector, new EventData().append("Action", key), false);
    }

    private static com.hypixel.hytale.server.core.ui.Anchor buttonAnchor(int width, int right) {
        var anchor = com.hexvane.eterniamod.ui.UiAnchors.size(width, 42);
        anchor.setTop(Value.of(11));
        if (right > 0) anchor.setRight(Value.of(right));
        return anchor;
    }
    private static PatchStyle colour(String hex) { return new PatchStyle().setColor(Value.of(hex)); }
    private static String initial(String name) { return name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.ROOT); }
    private static String fit(String text, int max) { return text.length() <= max ? text : text.substring(0, max - 1).stripTrailing() + "…"; }
    private static String minutes(Instant at) {
        long m = Math.max(1, (Duration.between(Instant.now(), at).toSeconds() + 59) / 60);
        return m + " min";
    }

    // ------------------------------------------------------------------------------------------------ events

    @Override public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Data data) {
        if (isDismissed() || registration.closed) return;
        String route = routes.get(data.action); if (route == null) return;
        if (route.equals("close")) { close(); return; }
        if (busy) return;
        String was = confirm; confirm = "";
        int colon = route.indexOf(':');
        String verb = colon < 0 ? route : route.substring(0, colon), arg = colon < 0 ? "" : route.substring(colon + 1);
        switch (verb) {
            case "nav" -> { try { SocialUiBootstrap.openJournal(ref, store, playerRef, EterniaServicesPage.Section.valueOf(arg)); } catch (IllegalArgumentException unknown) { } }
            case "create" -> act(() -> PartyActions.create(playerRef), "Party created. Invite players on the right.");
            case "accept" -> act(() -> PartyActions.acceptParty(playerRef, UUID.fromString(arg)), null);
            case "decline" -> act(() -> PartyActions.decline(playerRef, UUID.fromString(arg)), null);
            case "invite" -> act(() -> PartyActions.invite(playerRef, UUID.fromString(arg)), null);
            case "promote" -> act(() -> PartyActions.promote(playerRef, UUID.fromString(arg)), null);
            case "leave", "disband" -> {
                if (!was.equals(verb)) { confirm = verb; status = ""; redraw(); return; }
                act(() -> verb.equals("leave") ? PartyActions.leave(playerRef) : PartyActions.disband(playerRef), null);
            }
            case "kick" -> {
                if (!was.equals(route)) { confirm = route; status = ""; redraw(); return; }
                act(() -> PartyActions.kick(playerRef, UUID.fromString(arg)), null);
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------------------------------------ loading

    private void refresh(String notice) { act(() -> CompletableFuture.completedFuture(notice), notice); }

    /** Runs a party action, then reloads. {@code notice} replaces the action's own line when given. */
    private void act(Supplier<CompletableFuture<String>> action, String notice) {
        busy = true; long version = ++generation; rebuild();
        var ref = playerRef.getReference(); if (ref == null || !ref.isValid()) return;
        var world = ref.getStore().getExternalData().getWorld();
        world.execute(() -> {
            // Positions are read here on the world thread; the store work runs on the executors.
            var nearby = nearby();
            var online = FriendNotices.onlineWorlds();
            action.get()
                .thenCompose(line -> CompletableFuture.supplyAsync(() -> new Object[] {line, load(online, nearby)}, registration.executor))
                .whenComplete((pair, error) -> world.execute(() -> {
                    if (isDismissed() || registration.closed || !ref.isValid() || version != generation) return;
                    busy = false;
                    if (error != null) { status = "That did not work. Try again in a moment."; redraw(); return; }
                    snapshot = (Snapshot) pair[1]; loaded = true;
                    status = notice != null ? notice : (String) pair[0];
                    redraw();
                }));
        });
    }

    private void redraw() { generation++; rebuild(); }

    /** Players in this world within {@link #NEARBY_BLOCKS}, nearest first, with how far. World thread. */
    private Map<UUID, Integer> nearby() {
        var out = new LinkedHashMap<UUID, Integer>();
        var ref = playerRef.getReference(); if (ref == null || !ref.isValid()) return out;
        var world = ref.getStore().getExternalData().getWorld();
        var here = playerRef.getTransform().getPosition();
        var found = new ArrayList<Map.Entry<UUID, Integer>>();
        for (PlayerRef other : List.copyOf(world.getPlayerRefs())) {
            if (other.getUuid().equals(actor)) continue;
            var there = other.getTransform().getPosition();
            double dx = there.x - here.x, dy = there.y - here.y, dz = there.z - here.z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance <= NEARBY_BLOCKS) found.add(Map.entry(other.getUuid(), (int) Math.round(distance)));
        }
        found.sort(Map.Entry.comparingByValue());
        for (var e : found) out.put(e.getKey(), e.getValue());
        return out;
    }

    private Snapshot load(Map<UUID, String> online, Map<UUID, Integer> nearby) {
        return services.batch(() -> {
            var parties = services.parties();
            var party = parties.find(actor).orElse(null);
            var invites = party == null ? parties.invites(actor) : List.<PartyService.Invite>of();
            var ids = new LinkedHashSet<UUID>();
            if (party != null) ids.addAll(party.members());
            invites.forEach(i -> ids.add(i.leader()));
            var friendIds = new LinkedHashSet<UUID>();
            for (var f : services.friends().friends(actor)) if (online.containsKey(f.id())) friendIds.add(f.id());
            var pickIds = new LinkedHashSet<UUID>(friendIds);
            pickIds.addAll(nearby.keySet());
            if (party != null) pickIds.removeAll(party.members());
            pickIds.remove(actor);
            ids.addAll(pickIds);
            var accounts = services.accounts().findAll(ids);
            java.util.function.Function<UUID, String> nameOf = id -> Optional.ofNullable(accounts.get(id)).map(AccountService.Account::displayName).orElse("Player");
            var members = new ArrayList<Person>();
            if (party != null) {
                for (UUID id : party.members()) members.add(new Person(id, nameOf.apply(id), online.get(id)));
                members.sort(Comparator.comparing((Person p) -> !p.id.equals(party.leader())).thenComparing(p -> !p.online()).thenComparing(p -> p.name.toLowerCase(Locale.ROOT)));
            }
            var in = invites.stream().map(i -> new Invite(i.party(), nameOf.apply(i.leader()), i.members(), i.expires())).toList();
            var candidates = new ArrayList<Candidate>();
            boolean leads = party != null && party.leader().equals(actor);
            if (leads) for (UUID id : pickIds) {
                if (candidates.size() >= PICK_ROWS) break;
                boolean friend = friendIds.contains(id);
                String where = nearby.containsKey(id) ? nearby.get(id) + " blocks away" : online.getOrDefault(id, "Online");
                boolean busyElsewhere = parties.find(id).isPresent();
                boolean invited = !busyElsewhere && parties.invites(id).stream().anyMatch(i -> i.party().equals(party.id()));
                candidates.add(new Candidate(id, nameOf.apply(id), where, friend, busyElsewhere, invited));
            }
            return new Snapshot(party == null ? null : party.leader(), List.copyOf(members), in, List.copyOf(candidates));
        });
    }

    record Person(UUID id, String name, String where) { boolean online() { return where != null; } }
    record Invite(UUID party, String leaderName, int members, Instant expires) {}
    record Candidate(UUID id, String name, String where, boolean friend, boolean inParty, boolean invited) {}
    record Snapshot(UUID leader, List<Person> members, List<Invite> invites, List<Candidate> candidates) {
        static final Snapshot EMPTY = new Snapshot(null, List.of(), List.of(), List.of());
    }

    public static final class Data {
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
        public String action;
    }
}
