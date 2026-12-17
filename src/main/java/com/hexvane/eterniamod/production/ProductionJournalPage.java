package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hexvane.eterniamod.ui.UiAnchors;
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
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The Production menu, opened from Home in the Journal: every station the player owns with its numbers kept live, the
 * plot's Estate, and today's orders. Players can check progress from anywhere and visit the station to make changes.
 */
public final class ProductionJournalPage extends EterniaInteractiveCustomUIPage<ProductionJournalPage.Data> {
    /** Width of a station row's stockpile bar. */
    private static final int BAR = 440;
    private final ProductionRuntime runtime;
    /** The stations shown, in the order of their rows. Live updates use the same row order. */
    private List<Station> stations = List.of();
    private List<Station> ownerMembership = List.of();

    private final com.hypixel.hytale.server.core.universe.world.World world;

    private ProductionJournalPage(ProductionRuntime runtime, PlayerRef player, com.hypixel.hytale.server.core.universe.world.World world) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.runtime = runtime;
        this.world = world;
    }

    /** Opens the menu for {@code player}. Returns false while production is not running. World thread. */
    public static boolean open(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        ProductionRuntime runtime = ProductionRuntime.get();
        Player component = store.getComponent(ref, Player.getComponentType());
        if (runtime == null || component == null) return false;
        var page = new ProductionJournalPage(runtime, player, store.getExternalData().getWorld());
        component.getPageManager().openCustomPage(ref, store, page);
        runtime.menus.register(player.getUuid(), page, page.world, page::current, page::refresh);
        return true;
    }

    private boolean current() {
        return runtime.running() && world.isAlive() && !isDismissed()
            && world.getWorldConfig().getUuid().equals(playerRef.getWorldUuid());
    }

    private void refresh() {
        if (!world.isInThread()) return;
        // PlotStations reuses the owner's immutable list until a station is placed or packed.
        if (!ownerMembership.equals(currentMembership())) {
            rebuild();
            return;
        }
        var update = new UICommandBuilder();
        numbers(update);
        sendUpdate(update, null, false);
    }

    private List<Station> currentMembership() {
        return runtime.stationsForOwner(Owner.player(playerRef.getUuid()).key());
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ProductionJournal.ui");
        c.set("#TrackerPreference.Text", "Station tracker: " + StationTrackerPreference.current(ref, store).label);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#TrackerPreference", new EventData().append("Action", "tracker"), false);
        var vacation = runtime.vacationQuote(playerRef.getUuid());
        long now = System.currentTimeMillis();
        c.set("#Vacation.Text", vacation.activeUntil() > now ? "On vacation for " + ProductionMath.duration((vacation.activeUntil() - now) / 1000.0)
            : "Plan a vacation  ·  " + ProductionMath.format(vacation.price()) + " Coins");
        e.addEventBinding(CustomUIEventBindingType.Activating, "#Vacation", new EventData().append("Action", "vacation"), false);
        ownerMembership = currentMembership();
        stations = ownerMembership.stream().sorted(Comparator.comparing((Station s) -> runtime.profession(s).station())
            .thenComparing(s -> s.row.id)).toList();
        for (int i = 0; i < stations.size(); i++) {
            c.append("#PjStations", "EterniaMod/ProductionJournalStation.ui");
        }
        if (stations.isEmpty()) {
            int index = 0;
            for (Profession p : runtime.professions.offered()) {
                c.append("#PjStations", "EterniaMod/ProductionRow.ui");
                plain(c, "#PjStations", index++, p.good(1).item(), p.station(), p.quirk());
            }
        }
        var estate = estate();
        int orders = estate == null ? 0 : orderCount(estate);
        for (int i = 0; i < Math.max(1, orders); i++) c.append("#PjOrders", "EterniaMod/ProductionRow.ui");
        shownOrders = Math.max(1, orders);
        numbers(c);
        bindHome(e);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#Leaders", new EventData().append("Action", "leaders"), false);
        // The same tabs as the Journal across the top, with Production lit.
        var sections = com.hexvane.eterniamod.socialui.EterniaServicesPage.journalSections();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            String tab = com.hexvane.eterniamod.ui.JournalChrome.navTab(c, i, com.hexvane.eterniamod.socialui.EterniaServicesPage.journalTabLabel(section),
                com.hexvane.eterniamod.socialui.EterniaServicesPage.journalTabIcon(section), false, false);
            e.addEventBinding(CustomUIEventBindingType.Activating, tab, new EventData().append("Action", "nav:" + section.name()), false);
        }
        e.addEventBinding(CustomUIEventBindingType.Activating, com.hexvane.eterniamod.ui.JournalChrome.navTab(c, sections.size(), "Records", "board", false, false),
            new EventData().append("Action", "records"), false);
        com.hexvane.eterniamod.ui.JournalChrome.navTab(c, sections.size() + 1, "Production", "storage", true, false);
        showWallet(c, ref, store);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#Close", new EventData().append("Action", "Close"), false);
    }

    private int shownOrders;
    /** Width of the season goal bar's track, inside the left panel. */
    static final int GOAL_BAR = 340;

    /** The season goal: the closest station's level against the goal, or the title once it is earned. Memory only. */
    private void goal(UICommandBuilder c, List<Station> stations) {
        int goal = runtime.idle.goalLevel(), best = runtime.seasonBest(playerRef.getUuid());
        Station closest = null;
        int closestLevel = -1;
        for (Station s : stations) {
            int level;
            synchronized (s) { level = Math.max(s.row.progress.seasonPeak, s.row.progress.level); }
            if (level > closestLevel) { closestLevel = level; closest = s; }
        }
        boolean done = best >= goal;
        c.set("#PjGoalItem.ItemId", "Ingredient_Bar_Gold");
        c.set("#PjGoalText.TextSpans", Message.raw(done ? "Goal reached! You earned the Tireless title."
            : "Get any station to level " + goal + " this season to earn the Tireless title."));
        c.set("#PjGoalWho.TextSpans", Message.raw(closest == null ? "Place a station to begin"
            : done ? runtime.profession(closest).station() + " made it" : runtime.profession(closest).station() + " is closest"));
        c.set("#PjGoalLevel.TextSpans", Message.raw(Math.min(best, goal) + " / " + goal));
        c.setObject("#PjGoalFill.Anchor", UiAnchors.size((int) Math.round(GOAL_BAR * Math.clamp(best / (double) goal, 0, 1)), 10));
    }

    private static int orderCount(ProductionRuntime.PlotState estate) { synchronized (estate) { return estate.plot().orders.size(); } }

    /** The Estate of the plot the player's stations stand on, or null when they have none placed. */
    private ProductionRuntime.PlotState estate() {
        if (stations.isEmpty()) return null;
        runtime.dealOrders(stations.getFirst());
        return runtime.plot(stations.getFirst().row.plot);
    }

    private static void plain(UICommandBuilder c, String list, int index, String item, String title, String text) {
        String row = list + "[" + index + "]";
        c.set(row + " #PRowTitle.TextSpans", Message.raw(title));
        c.set(row + " #PRowText.TextSpans", Message.raw(text));
        c.set(row + " #PRowItem.Visible", !item.isEmpty());
        c.set(row + " #PRowMark.Visible", item.isEmpty());
        if (!item.isEmpty()) c.set(row + " #PRowItem.ItemId", item);
        c.set(row + " #PRowAction.Visible", false);
    }

    /** Everything that changes while the menu is open. */
    private void numbers(UICommandBuilder c) {
        var r = runtime.rules;
        String headItem = "Tool_Pickaxe_Copper";
        int finds = 0, findsTotal = 0, full = 0;
        for (int i = 0; i < stations.size(); i++) {
            Station station = stations.get(i);
            Profession p = runtime.profession(station);
            String row = "#PjStations[" + i + "]";
            synchronized (station) {
                StationProgress s = station.row.progress;
                var mods = runtime.mods(station);
                int tier = ProductionMath.tier(r, s.level);
                double perMinute = ProductionMath.perMinute(r, p, s, mods), cap = ProductionMath.cap(r, p, s, mods);
                double fill = cap <= 0 ? 0 : Math.clamp(s.bucket / cap, 0, 1);
                if (i == 0) headItem = p.good(tier).item();
                finds += s.finds.size();
                findsTotal += p.finds().size();
                if (s.full) full++;
                c.set(row + " #SjItem.ItemId", p.good(tier).item());
                c.set(row + " #SjName.TextSpans", Message.raw(p.station()));
                c.set(row + " #SjRate.TextSpans", Message.raw(ProductionMath.format(perMinute) + " " + p.unit() + " each minute"));
                c.set(row + " #SjSub.TextSpans", Message.raw("Level " + s.level + "  ·  " + p.doing() + " " + ProductionMath.goodName(r, p, tier)
                    + (s.renown > 0 ? "  ·  " + s.renown + " Renown" : "")));
                c.setObject(row + " #SjFill.Anchor", UiAnchors.size((int) Math.round(BAR * fill), 18));
                c.set(row + " #SjStock.TextSpans", Message.raw(ProductionMath.format(s.bucket) + " waiting for a bonus. Full bucket at " + ProductionMath.format(cap)
                    + (s.full ? "" : "  ·  Full in " + ProductionMath.duration(ProductionMath.secondsToFull(r, p, s, mods)))));
                int owed = ProductionMath.talentPicksOwed(r, s);
                int afford = IdleMath.canQueue(s) && s.purse >= ProductionMath.levelCost(r, IdleMath.nextToBuy(s)) ? 1 : 0;
                String status = station.golden > 0 ? "Golden moment! Go and touch it before it fades."
                    : s.full ? "Collect your full bucket for a bonus."
                    : owed > 0 ? "Visit your station to choose a talent card."
                    : s.frenzySeconds > 0 ? "Frenzy: seven times the output."
                    : s.veinLeft > 0 && !p.harvest() ? "Vein struck: " + s.veinLeft + " rich loads to come."
                    : p.harvest() && ProductionMath.harvestIn(r, s, mods) <= 1 ? ProductionMath.quirkStatus(r, p, s, mods)
                    : s.upgradeEndsAt > 0 ? "Building level " + (s.level + 1) + "."
                    : afford > 0 ? "You can afford the next level."
                    : !station.running ? "Earning while you are away." : "Working.";
                c.set(row + " #SjStatus.TextSpans", Message.raw(status).color(station.golden > 0 || s.full || owed > 0 ? "#d8b66b" : "#85c5b3"));
            }
        }
        c.set("#PjHeadItem.ItemId", headItem);
        goal(c, stations);
        c.set("#PjKicker.TextSpans", Message.raw(stations.isEmpty() ? "No stations yet" : stations.size() == 1 ? "1 station at work" : stations.size() + " stations at work"));
        c.set("#PjCount.TextSpans", Message.raw(full > 0 ? full + (full == 1 ? " station is full" : " stations are full") : ""));
        c.set("#PjHint.TextSpans", Message.raw(stations.isEmpty()
            ? "Claim a production hexagon on the Claim Map. Stand on it, open Home, then choose Production stations to place one."
            : "Stations keep earning for three days after your last visit. Visit a station to collect."));

        var plot = stations.isEmpty() ? null : runtime.plot(stations.getFirst().row.plot);
        int streak = 0, energy = stations.stream().mapToInt(runtime::energyLeft).sum();
        var orders = new ArrayList<String[]>();
        if (plot != null) synchronized (plot) {
            var estate = plot.plot();
            streak = estate.streak;
            Station first = stations.getFirst();
            Profession p = runtime.profession(first);
            int tier;
            synchronized (first) { tier = ProductionMath.tier(r, first.row.progress.level); }
            for (var order : estate.orders) orders.add(new String[] {
                switch (order.kind) { case "collect" -> p.good(tier).item(); case "golden" -> "Ingredient_Bar_Gold"; case "levels" -> p.upgradeItem(tier); default -> "Tool_Pickaxe_Copper"; },
                (order.complete() ? "Done: " : "") + PlotProduction.orderText(order, p.unit()),
                ProductionMath.format(Math.min(order.done, order.goal)) + " of " + ProductionMath.format(order.goal)});
        }
        stat(c, 0, "Ingredient_Bar_Gold", streak > 0 ? "Day " + streak : "No streak", "Daily streak +" + Math.round(r.streakStep() * Math.min(streak, r.streakDays()) * 100) + "%");
        stat(c, 1, "Tool_Pickaxe_Copper", Integer.toString(energy), "Available hand work energy");
        stat(c, 2, "Deco_Lantern", findsTotal == 0 ? "None yet" : finds + " of " + findsTotal, "Rare finds");
        c.set("#PjOrdersNote.TextSpans", Message.raw(plot == null ? "Orders start once a station is placed." : "New orders arrive every day."));
        for (int i = 0; i < shownOrders; i++) {
            if (i < orders.size()) plain(c, "#PjOrders", i, orders.get(i)[0], orders.get(i)[1], orders.get(i)[2]);
            else plain(c, "#PjOrders", i, "", plot == null ? "Nothing yet" : "No orders today", plot == null ? "Place a station to get your first orders." : "New orders come tomorrow.");
        }
    }

    private static void stat(UICommandBuilder c, int slot, String item, String value, String label) {
        c.set("#PjStatItem" + slot + ".ItemId", item);
        c.set("#PjStatValue" + slot + ".TextSpans", Message.raw(value));
        c.set("#PjStatLabel" + slot + ".TextSpans", Message.raw(label));
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            String action = data.action;
            if (action.equals("tracker")) {
                StationTrackerPreference.cycle(ref, store);
                var update = new UICommandBuilder();
                update.set("#TrackerPreference.Text", "Station tracker: " + StationTrackerPreference.current(ref, store).label);
                sendUpdate(update, null, false);
                return;
            }
            if (action.equals("Close")) { close(); return; }
            if (action.equals("vacation")) { ProductionVacationPage.open(runtime, ref, store, playerRef); return; }
            if (action.startsWith("nav:")) {
                try { com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournal(ref, store, playerRef, com.hexvane.eterniamod.socialui.EterniaServicesPage.Section.valueOf(action.substring(4))); }
                catch (IllegalArgumentException unknown) { /* not a Journal section */ }
                return;
            }
            if (action.equals("records")) { com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournalTab(ref, store, playerRef,"RECORDS"); return; }
            if (action.equals("leaders")) {
                ProductionLeadersPage.open(runtime, ref, store, playerRef);
                return;
            }
        });
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        runtime.menus.dismiss(playerRef.getUuid(), this);
        super.onDismiss(ref, store);
    }

    public static final class Data {
        public String action;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
    }
}
