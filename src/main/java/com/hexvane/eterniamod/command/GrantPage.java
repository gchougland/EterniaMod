package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.CollectionService;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.ContentImages;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hexvane.eterniamod.ui.UiAnchors;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import com.hexvane.eterniamod.command.GrantCatalog.Entry;

/**
 * The admin's "give content" screen, {@code /e admin give}: a player's name on the left (typed, or picked from who is
 * online), a searchable catalog on the right, one Give button per thing. It records the same
 * audited grant as {@code /e admin grant}, without ids, kinds or receipts to type.
 */
final class GrantPage extends EterniaInteractiveCustomUIPage<GrantPage.Data> {
    private static final List<String> CATEGORIES = List.of("All", "Stations", "Decorations", "Housing", "Pets", "Mounts", "Wardrobe", "Outfits", "Titles");
    private static final int ONLINE_SLOTS = 6, PAGE_SIZE = 16;

    private List<Entry> catalog = List.of();
    private String category = "All", search = "", player, status = "Loading items...";
    private int page;

    private GrantPage(PlayerRef admin) {
        super(admin, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        player = admin.getUsername();
    }

    static void open(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef admin) {
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component == null) return;
        var menu = new GrantPage(admin);
        component.getPageManager().openCustomPage(ref, store, menu);
        var plugin = EterniaModPlugin.get();
        var services = plugin.getServices();
        var world = store.getExternalData().getWorld();
        var items = new ArrayList<Entry>();
        plugin.getBuildingCatalog().asMap().keySet().forEach(id -> {
            String key = "eternia:house/" + id;
            items.add(new Entry(key, UiPresentation.contentName(key), OwnershipService.Kind.UNLOCK, "Housing"));
        });
        items.add(new Entry(com.hexvane.eterniamod.domain.HousingService.MOVE_CREDIT, "Plot move credit", OwnershipService.Kind.QUANTITY, "Housing"));
        for (var def : plugin.getPropCatalog().asMap().values()) {
            String key = "eternia:prop/" + def.getId();
            String name = def.getDisplayName();
            items.add(new Entry(key, name == null || name.isBlank() ? UiPresentation.contentName(key) : name,
                OwnershipService.Kind.QUANTITY, "generator".equals(def.getCategory()) ? "Stations" : "Decorations"));
        }
        SocialUiBootstrap.supply(services, () -> services.collection().definitions()).whenComplete((defs, failure) -> world.execute(() -> {
            if (!ref.isValid() || menu.isDismissed()) return;
            if (failure == null) for (var def : defs) items.add(new Entry(def.id(), def.name(),
                def.kind() == CollectionService.Kind.PET ? OwnershipService.Kind.QUANTITY : OwnershipService.Kind.UNLOCK, GrantCatalog.tab(def.kind())));
            items.sort(Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::contentId));
            menu.catalog = List.copyOf(items);
            menu.status = failure == null ? "" : "Collection unavailable. Reopen the menu to try again.";
            menu.rebuild();
        }));
    }

    @Override protected Object shownPart() { return java.util.Arrays.asList(category, search, page); }
    @Override
    public void draw(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/GrantPage.ui");
        c.set("#GrantPlayer.Value", player);
        c.set("#GrantStatus.TextSpans", Message.raw(status));
        var online = new ArrayList<String>();
        Universe universe = Universe.get();
        if (universe != null) for (PlayerRef other : universe.getPlayers()) if (other.getWorldUuid() != null) online.add(other.getUsername());
        online.sort(String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < ONLINE_SLOTS; i++) {
            boolean on = i < online.size();
            c.set("#Online" + i + ".Visible", on);
            if (!on) continue;
            c.set("#Online" + i + ".Text", online.get(i));
            e.addEventBinding(CustomUIEventBindingType.Activating, "#Online" + i, new EventData().append("Action", "Pick:" + online.get(i)), false);
        }
        c.set("#SearchText.Value", search);
        List<Entry> results = GrantCatalog.matches(catalog, category, search);
        int pages = Math.max(1, (results.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<Entry> entries = results.subList(page * PAGE_SIZE, Math.min(results.size(), (page + 1) * PAGE_SIZE));
        c.set("#Prev.Visible", page > 0);
        c.set("#Next.Visible", page + 1 < pages);
        c.set("#Empty.Visible", entries.isEmpty() && !status.equals("Loading items..."));
        c.set("#GrantTitle.TextSpans", Message.raw(category));
        c.set("#GrantCount.TextSpans", Message.raw(results.size() + (results.size() == 1 ? " item" : " items") + (pages > 1 ? "   Page " + (page + 1) + " of " + pages : "")));
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            String selector = "#GrantRows[" + i + "]";
            c.append("#GrantRows", "EterniaMod/ServiceRow.ui");
            ContentImages.row(c, selector, entry.contentId());
            c.set(selector + " #RowText.Text", entry.name() + (entry.kind() == OwnershipService.Kind.QUANTITY ? "\nGives one each time" : "\nUnlocks it for good"));
            c.set(selector + " #RowAction.Text", "Give");
            c.setObject(selector + " #RowAction.Anchor", UiAnchors.serviceAction(120));
            c.setObject(selector + ".Anchor", UiAnchors.heightWithBottom(76, 8));
            e.addEventBinding(CustomUIEventBindingType.Activating, selector + " #RowAction",
                new EventData().append("Action", "Give:" + entry.contentId()).append("@Player", "#GrantPlayer.Value"), false);
        }
        for (String name : CATEGORIES) {
            c.set("#Cat" + name + ".Disabled", name.equals(category));
            e.addEventBinding(CustomUIEventBindingType.Activating, "#Cat" + name, new EventData().append("Action", "Cat:" + name)
                .append("@Player", "#GrantPlayer.Value").append("@Search", "#SearchText.Value"), false);
        }
        for (String action : List.of("Search", "Clear", "Prev", "Next"))
            e.addEventBinding(CustomUIEventBindingType.Activating, "#" + action, new EventData().append("Action", action)
                .append("@Player", "#GrantPlayer.Value").append("@Search", "#SearchText.Value"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#Close", new EventData().append("Action", "Close"), false);
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            if (data.player != null) player = data.player.trim();
            String action = data.action;
            if (action.equals("Close")) { close(); return; }
            if (action.startsWith("Pick:")) { player = action.substring(5); status = ""; rebuild(); return; }
            if (action.startsWith("Cat:") && CATEGORIES.contains(action.substring(4))) {
                category = action.substring(4); search = data.search == null ? search : data.search.strip();
                page = 0; status = ""; rebuild(); return;
            }
            if (action.equals("Search") || action.equals("Clear")) {
                search = action.equals("Clear") || data.search == null ? "" : data.search.strip();
                page = 0; rebuild(); return;
            }
            if (action.equals("Next") || action.equals("Prev")) {
                page = Math.max(0, page + (action.equals("Next") ? 1 : -1)); rebuild(); return;
            }
            if (!action.startsWith("Give:")) return;
            if (player.isBlank()) { status = "Choose a player first."; rebuild(); return; }
            GrantCatalog.matches(catalog, category, search).stream().skip((long)page * PAGE_SIZE).limit(PAGE_SIZE)
                .filter(entry -> entry.contentId().equals(action.substring(5))).findFirst()
                .ifPresent(entry -> give(world, ref, entry, player));
        });
    }

    /** Looks the name up and records the grant away from the world thread, then says what happened. */
    private void give(com.hypixel.hytale.server.core.universe.world.World world, Ref<EntityStore> ref, Entry entry, String name) {
        var plugin = EterniaModPlugin.get();
        var services = plugin.getServices();
        String receipt = "admin:give:" + UUID.randomUUID();
        SocialUiBootstrap.supply(services, () -> {
            var account = services.accounts().findByName(name).orElseThrow(() -> new IllegalArgumentException("No player called " + name + " has joined Eternia."));
            services.ownership().grant(new OwnershipService.GrantRequest(receipt, Owner.player(account.id()), entry.contentId(), entry.kind(), 1, null));
            plugin.getLogger().atInfo().log("Administrator %s gave %s to %s (%s)", playerRef.getUsername(), entry.contentId(), account.displayName(), receipt);
            return account.displayName();
        }).whenComplete((given, failure) -> world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            Throwable cause = failure;
            while (cause != null && cause.getCause() != null && (cause instanceof java.util.concurrent.CompletionException || cause instanceof java.util.concurrent.ExecutionException)) cause = cause.getCause();
            status = cause == null ? "Gave " + entry.name() + " to " + given + "."
                : cause instanceof IllegalArgumentException || cause instanceof DomainException ? cause.getMessage() : "That could not be given. Try again in a moment.";
            if (cause != null && !(cause instanceof IllegalArgumentException) && !(cause instanceof DomainException)) plugin.getLogger().atWarning().withCause(cause).log("Give failed: %s", receipt);
            rebuild();
        }));
    }

    public static final class Data {
        public String action;
        public String player;
        public String search;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("@Search", Codec.STRING), (d, v) -> d.search = v, d -> d.search).add()
            .append(new KeyedCodec<>("@Player", Codec.STRING), (d, v) -> d.player = v, d -> d.player).add().build();
    }
}
