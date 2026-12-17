package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.GuildService;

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
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.List;

/**
 * The station screen: what it makes, how full it is, the one big Upgrade button, and tabs for tools, talents, the
 * album and the plot's Estate. A talent choice that is owed takes over the right side until a card is kept.
 * Visitors see the same screen with nothing to press.
 */
final class ProductionStationPage extends EterniaInteractiveCustomUIPage<ProductionStationPage.Data> {
    /** Widths of the bar tracks in ProductionStation.ui. */
    static final int BAR = 756, BUILD_BAR = 620, RUSH_BAR = 286, PIPS = 10;
    private static final String[] PATH_NAMES = {"Bounty", "Fortune", "Vigor"};
    /** Vanilla items that picture the three paths: a full crate, a lump of gold, a pick in hand. */
    private static final String[] TOOL_ROLES = {"Loads come up sooner", "More in every load", "A larger stockpile and a higher collection bonus", "Better luck with veins and rare finds"};
    /** The luck tool at a Harvest Day station, where there are no veins. */
    private static final String HARVEST_LUCK_ROLE = "Richer Harvest Days and better luck with rare finds";
    private final ProductionRuntime runtime;
    private final Station station;
    private final World world;
    private boolean manages;
    private boolean collects;
    private String tab;
    private boolean firstBuild = true;
    /** The tier last shown, so a build that crosses a milestone while the screen is open gets its fanfare. */
    private int shownTier;

    /** A row on the right: text, and a button when there is something to buy or choose. */
    private record Row(String title, String text, String button, String action, boolean enabled, String item) {
        Row(String title, String text, String button, String action, boolean enabled) { this(title, text, button, action, enabled, ""); }
        static Row plain(String title, String text) { return new Row(title, text, "", "", false); }
        /** The same row with a vanilla item pictured beside it. */
        Row icon(String item) { return new Row(title, text, button, action, enabled, item == null ? "" : item); }
    }

    private ProductionStationPage(ProductionRuntime runtime, PlayerRef player, Station station, World world, boolean manages) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.runtime = runtime;
        this.station = station;
        this.tab = "Tools";
        this.manages = manages;
        this.world = world;
        this.collects = runtime.canUse(world, station, player.getUuid(), GuildService.COLLECT_STATIONS);
    }

    /** Opens the station for a player: the talent choice first while a card is owed, else the station's screen. */
    static void open(ProductionRuntime runtime, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, Station station, boolean manages) {
        if (manages && ProductionTalentPage.owed(runtime, station)) { ProductionTalentPage.open(runtime, ref, store, player, station); return; }
        openScreen(runtime, ref, store, player, station, manages);
    }

    /** The station's own screen, whether or not a card is owed. */
    static void openScreen(ProductionRuntime runtime, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, Station station, boolean manages) {
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component == null) return;
        runtime.dealOrders(station);
        var world = store.getExternalData().getWorld();
        var page = new ProductionStationPage(runtime, player, station, world, manages);
        component.getPageManager().openCustomPage(ref, store, page);
        runtime.menus.register(player.getUuid(), page, page.world, page::current, page::refresh);
    }

    private boolean current() {
        return runtime.running() && world.isAlive() && !isDismissed()
            && world.getWorldConfig().getUuid().equals(playerRef.getWorldUuid());
    }

    private void refresh() {
        if (!world.isInThread() || isDismissed() || !world.getWorldConfig().getUuid().equals(playerRef.getWorldUuid())) return;
        if (!station.row.placed) { close(); return; }
        boolean mayManage = runtime.canUse(world, station, playerRef.getUuid(), "housing.prop.place");
        boolean mayCollect = runtime.canUse(world, station, playerRef.getUuid(), GuildService.COLLECT_STATIONS);
        if (manages != mayManage || collects != mayCollect) {
            manages = mayManage;
            collects = mayCollect;
            rebuild();
            return;
        }
        int tier;
        synchronized (station) { tier = ProductionMath.tier(runtime.rules, station.row.progress.level); }
        if (shownTier > 0 && tier > shownTier) milestone();
        shownTier = tier;
        var update = new UICommandBuilder();
        numbers(update);
        sendUpdate(update, null, false);
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ProductionStation.ui");
        synchronized (station) { shownTier = ProductionMath.tier(runtime.rules, station.row.progress.level); }
        numbers(c);
        List<Row> rows = rows(c);
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            String selector = "#TabRows[" + i + "]";
            c.append("#TabRows", "EterniaMod/ProductionRow.ui");
            c.set(selector + " #PRowTitle.TextSpans", Message.raw(row.title()));
            c.set(selector + " #PRowText.TextSpans", Message.raw(row.text()));
            c.set(selector + " #PRowItem.Visible", !row.item().isEmpty());
            c.set(selector + " #PRowMark.Visible", row.item().isEmpty());
            if (!row.item().isEmpty()) c.set(selector + " #PRowItem.ItemId", row.item());
            c.set(selector + " #PRowAction.Visible", !row.button().isEmpty());
            if (row.button().isEmpty()) continue;
            c.set(selector + " #PRowAction.Text", row.button());
            c.set(selector + " #PRowAction.Disabled", !row.enabled() || !(row.action().startsWith("SellOre") ? collects : manages));
            e.addEventBinding(CustomUIEventBindingType.Activating, selector + " #PRowAction", new EventData().append("Action", row.action()), false);
        }
        c.set("#TabOre.Visible", "miner".equals(runtime.profession(station).id()));
        for (String action : new String[] {"Close", "Collect", "Buy", "Cancel", "TabTools", "TabTalents", "TabAlbum", "TabOrders", "TabEstate", "TabOre"})
            e.addEventBinding(CustomUIEventBindingType.Activating, "#" + action, new EventData().append("Action", action), false);
    }

    /** Everything that changes while the screen is open: the left and middle panels and the quirk. */
    private void numbers(UICommandBuilder c) {
        var r = runtime.rules;
        var ir = runtime.idle;
        Profession p = runtime.profession(station);
        var estate = runtime.plot(station.row.plot);
        int streak;
        synchronized (estate) { streak = estate.plot().streak; }
        var view = runtime.view(station);
        StationProgress s = view.progress();
        var rate = view.rate();
        ProductionMath.Mods mods;
        boolean running;
        int golden;
        synchronized (station) { mods = runtime.mods(station); running = station.running; golden = (int) Math.ceil(station.golden); }
        long now = System.currentTimeMillis();
        int tier = ProductionMath.tier(r, s.level);
        String good = p.good(tier).item(), unit = p.unit();

        // Header
        c.set("#HeadItem.ItemId", good);
        c.set("#StationName.TextSpans", Message.raw(p.station()));
        c.set("#StationSub.TextSpans", Message.raw(p.name() + "  ·  Level " + s.level + (manages ? "" : "  ·  Visiting")));
        boolean earning = now < view.stopsAt();
        c.set("#AwayTitle.TextSpans", Message.raw(earning ? "Working while you are away" : "Resting until its owner comes back"));
        c.set("#AwayNote.TextSpans", Message.raw(running ? "Keeps going for " + Math.round(ir.stopDays()) + " days after you log off"
            : earning ? "Keeps going for another " + ProductionMath.duration((view.stopsAt() - now) / 1000.0) : "Visit it to start it again"));

        // Left: the purse and the rate
        c.set("#PurseKicker.TextSpans", Message.raw(unit + " on hand"));
        c.set("#Total.TextSpans", Message.raw(ProductionMath.format(s.purse)));
        c.set("#TotalNote.TextSpans", Message.raw(rate.perHour() > 0 ? "Counting up " + ProductionMath.format(rate.perHour() / 3600) + " every second" : "Not earning right now"));
        c.set("#RateItem.ItemId", good);
        c.set("#Rate.TextSpans", Message.raw(ProductionMath.format(rate.perHour()) + " an hour"));
        c.set("#RateNote.TextSpans", Message.raw("With every bonus below"));
        long onlineLeft = rate.onlineLeft();
        bonus(c, 0, "Deco_Lantern", "Online", running ? onlineLeft > 0 ? ProductionMath.duration(onlineLeft / 1000.0) + " left today" : "Used up for today"
            : "While you are online, up to " + Math.round(ir.onlineHoursDaily()) + " hours a day", rate.online() ? ir.onlineBonus() : 0);
        c.set("#Bonus1.Visible", rate.spies() > 0);
        bonus(c, 1, "Ingredient_Bar_Gold", "Spying", rate.spies() + (rate.spies() == 1 ? " boost" : " boosts"), rate.spyBonus());
        int presses = s.pressesOn(ProductionRuntime.today());
        bonus(c, 2, p.toolItems().get(0), "Hand work", presses + " of " + r.dailyEnergy() + " presses today", rate.presses());
        bonus(c, 3, "Deco_Lantern", "Album", s.finds.size() + (s.finds.size() == 1 ? " rare find kept" : " rare finds kept"), r.findBonus() * s.finds.size());
        bonus(c, 4, "Ingredient_Bar_Gold", "Renown", s.renown == 0 ? "No stars yet" : s.renown == 1 ? "1 star" : s.renown + " stars", r.renownBonus() * s.renown);
        c.set("#Season.TextSpans", Message.raw("Earned " + ProductionMath.format(s.lifetime) + " " + unit));
        c.set("#SeasonNote.TextSpans", Message.raw(s.bestHaul > 0 ? "Best haul " + ProductionMath.format(s.bestHaul) : "No haul collected yet"));

        // Middle: the bonus bucket
        double cap = view.cap(), fill = cap <= 0 ? 0 : Math.clamp(s.bucket / cap, 0, 1);
        c.setObject("#BucketFill.Anchor", UiAnchors.size((int) Math.round(BAR * fill), 32));
        c.set("#BucketTime.TextSpans", Message.raw(fill >= 0.999 ? "Full" : rate.perHour() > 0 ? "Full in " + ProductionMath.duration((cap - s.bucket) / rate.perHour() * 3600) : "Not filling"));
        c.set("#BucketAmount.TextSpans", Message.raw(ProductionMath.format(s.bucket) + " " + unit + " waiting for a bonus"));
        c.set("#BucketHours.TextSpans", Message.raw(ProductionMath.duration(rate.base() <= 0 ? 0 : s.bucket / rate.base() * 3600) + " of " + Math.round(ir.bucketHours()) + "h"));
        double low = ir.cartBase(), high = IdleMath.cartTop(ir, s);
        double streakBonus = r.streakStep() * Math.clamp(streak, 0, r.streakDays());
        c.set("#CartItem.ItemId", "Rail_Kart");
        c.set("#CartValue.TextSpans", Message.raw(Math.round(low * 100) + "% to " + Math.round(high * 100) + "%"));
        c.set("#StreakItem.ItemId", "Ingredient_Bar_Gold");
        c.set("#StreakValue.TextSpans", Message.raw("+" + Math.round(streakBonus * 100) + "%"));
        c.set("#StreakNote.TextSpans", Message.raw(streak > 0 ? streak + " day streak" : "Collect daily for a streak"));
        c.set("#PayItem.ItemId", good);
        double payLow = Math.floor(s.bucket * ((1 + low) * (1 + streakBonus) - 1)), payHigh = Math.floor(s.bucket * ((1 + high) * (1 + streakBonus) - 1));
        c.set("#PayValue.TextSpans", Message.raw(ProductionMath.format(payLow) + " to " + ProductionMath.format(payHigh)));
        c.set("#Collect.Disabled", !collects || (s.bucket < 1 && s.waitingFinds.isEmpty()));

        // Middle: levels
        boolean building = s.upgradeEndsAt > 0;
        c.set("#BuildItem.ItemId", p.upgradeItem(tier));
        if (building) {
            long total = IdleMath.buildMillis(ir, s.level), left = Math.max(0, s.upgradeEndsAt - now);
            c.set("#BuildTitle.TextSpans", Message.raw("Building level " + (s.level + 1)));
            c.set("#BuildLeft.TextSpans", Message.raw(ProductionMath.duration(left / 1000.0) + " left"));
            c.set("#BuildNote.TextSpans", Message.raw("Rate goes from " + ProductionMath.format(rate.base()) + " to "
                + ProductionMath.format(runtime.rates(station).perHour(s.level + 1)) + " an hour when it is done"));
            c.setObject("#BuildFill.Anchor", UiAnchors.size((int) Math.round(BUILD_BAR * Math.clamp(1 - left / (double) total, 0, 1)), 14));
        } else {
            c.set("#BuildTitle.TextSpans", Message.raw("Level " + s.level));
            c.set("#BuildLeft.TextSpans", Message.raw(""));
            c.set("#BuildNote.TextSpans", Message.raw("Nothing is building. Pay for the next level to start."));
            c.setObject("#BuildFill.Anchor", UiAnchors.size(0, 14));
        }
        int from = IdleMath.nextToBuy(s);
        double cost = ProductionMath.levelCost(r, from);
        boolean canQueue = IdleMath.canQueue(s);
        c.set("#QueueNote.TextSpans", Message.raw(!building ? "" : canQueue ? "1 more can wait in line" : "The line is full"));
        c.set("#Cancel.Visible", s.queuedLevels > 0);
        c.set("#Cancel.Disabled", !manages);
        if (canQueue) {
            c.set("#NextTitle.TextSpans", Message.raw((building ? "Next in line: level " : "Next: level ") + (from + 1)));
            c.set("#NextNote.TextSpans", Message.raw(ProductionMath.format(cost) + " " + unit + "  ·  builds in " + ProductionMath.duration(IdleMath.buildMillis(ir, from) / 1000.0)));
            c.set("#Buy.Text", building ? "Queue it" : "Build");
            c.set("#Buy.Disabled", !manages || s.purse < cost);
        } else {
            c.set("#NextTitle.TextSpans", Message.raw("Level " + (s.level + 2) + " is waiting"));
            c.set("#NextNote.TextSpans", Message.raw("It starts when the current build finishes"));
            c.set("#Buy.Text", "Queued");
            c.set("#Buy.Disabled", true);
        }
        int nextAt = ProductionMath.nextMilestone(r, s.level), prev = ProductionMath.previousMilestone(r, s.level);
        c.set("#NextGoodItem.ItemId", p.good(Math.min(tier + 1, p.goods().size())).item());
        if (nextAt > 0) {
            String next = tier < p.goods().size() ? p.good(tier + 1).name() + " unlocks and output doubles"
                : tier >= Math.max(r.tiers(), p.goods().size()) ? ProductionMath.goodName(r, p, tier + 1) + " and output doubles" : "output doubles";
            c.set("#MilestoneText.TextSpans", Message.raw("Level " + nextAt + ": " + next));
            c.setObject("#MilestoneFill.Anchor", UiAnchors.size((int) Math.round(BAR * Math.clamp((s.level - prev) / (double) (nextAt - prev), 0, 1)), 12));
        } else {
            c.set("#MilestoneText.TextSpans", Message.raw("Every milestone reached"));
            c.setObject("#MilestoneFill.Anchor", UiAnchors.size(BAR, 12));
        }

        // Middle: while you are here
        c.set("#RushItem.ItemId", p.toolItems().get(0));
        c.set("#RushValue.TextSpans", Message.raw(String.format(java.util.Locale.ROOT, "%.1fx speed", ProductionMath.speed(r, s))));
        c.setObject("#RushFill.Anchor", UiAnchors.size((int) Math.round(RUSH_BAR * Math.clamp(s.rush, 0, 1)), 10));
        c.set("#GoldenItem.ItemId", "Ingredient_Bar_Gold");
        c.set("#GoldenTitle.TextSpans", Message.raw(golden > 0 ? "Golden moment" : s.frenzySeconds > 0 ? "Frenzy" : "Golden moments"));
        c.set("#GoldenNote.TextSpans", Message.raw(golden > 0 ? "Touch the station! " + golden + "s left"
            : s.frenzySeconds > 0 ? "Seven times the output for " + (int) Math.ceil(s.frenzySeconds) + "s"
            : "Touch a sparkling station quickly"));

        quirk(c, r, p, s, mods, tier);
    }

    private static void bonus(UICommandBuilder c, int slot, String item, String name, String note, double value) {
        c.set("#BonusItem" + slot + ".ItemId", item);
        c.set("#BonusName" + slot + ".TextSpans", Message.raw(name));
        c.set("#BonusNote" + slot + ".TextSpans", Message.raw(note));
        c.set("#BonusValue" + slot + ".TextSpans", Message.raw("+" + percent(value)));
    }

    private static String percent(double fraction) {
        double pct = fraction * 100;
        return (pct >= 10 || pct == Math.rint(pct) ? Long.toString(Math.round(pct)) : String.format(java.util.Locale.ROOT, "%.1f", pct)) + "%";
    }

    /** The quirk panel: its name and story, pips that fill towards the next big moment, and the odds. */
    private static void quirk(UICommandBuilder c, ProductionRules r, Profession p, StationProgress s, ProductionMath.Mods m, int tier) {
        String text = p.quirk();
        int dot = text.indexOf(". ");
        c.set("#QuirkItem.ItemId", p.good(tier).item());
        c.set("#QuirkKicker.TextSpans", Message.raw("What makes this station different"));
        c.set("#QuirkName.TextSpans", Message.raw(dot > 0 ? text.substring(0, dot) : text));
        c.set("#QuirkText.TextSpans", Message.raw(dot > 0 ? text.substring(dot + 2) : ""));
        int slots = 0, lit = 0;
        String state = "", left, chance = "";
        if (p.harvest()) {
            int every = ProductionMath.harvestEvery(r, m), in = ProductionMath.harvestIn(r, s, m);
            slots = Math.min(PIPS, every);
            lit = (int) Math.round(slots * Math.clamp((every - in) / (double) every, 0, 1));
            left = in <= 1 ? "Harvest Day on the next load!" : "Harvest Day in " + in + " loads";
            state = in <= 1 ? "NEXT!" : "";
            chance = "Every " + every + " loads";
        } else if (p.bigCatch()) {
            left = "Every cast can land a big catch";
        } else if (p.timber()) {
            double cycle = ProductionMath.cycleSeconds(p, m);
            slots = PIPS;
            lit = (int) Math.floor(PIPS * Math.clamp(s.cycleSeconds / cycle, 0, 1));
            left = ProductionMath.quirkStatus(r, p, s, m);
        } else {
            slots = Math.min(PIPS, r.veinCycles() + m.veinCycles);
            lit = Math.min(slots, s.veinLeft);
            state = s.veinLeft > 0 ? "STRUCK!" : "";
            left = s.veinLeft > 0 ? s.veinLeft + " rich loads left" : "No vein right now";
            chance = percent(r.veinChance() * m.veinChance) + " chance a load";
        }
        c.set("#QuirkState.TextSpans", Message.raw(state));
        c.set("#Pips.Visible", slots > 0);
        for (int i = 0; i < PIPS; i++) {
            c.set("#PipOn" + i + ".Visible", i < slots && i < lit);
            c.set("#PipOff" + i + ".Visible", i < slots && i >= lit);
            c.set("#PipItem" + i + ".ItemId", p.good(tier).item());
        }
        c.set("#QuirkLeft.TextSpans", Message.raw(left));
        c.set("#QuirkChance.TextSpans", Message.raw(chance));
    }

    /** The right side for the current tab. Sets its title and note and returns its rows. */
    private List<Row> rows(UICommandBuilder c) {
        var r = runtime.rules;
        Profession p = runtime.profession(station);
        var rows = new ArrayList<Row>();
        String title, note;
        StationProgress s;
        synchronized (station) { s = station.progress().copy(); }
        int owed = manages ? ProductionMath.talentPicksOwed(r, s) : 0;
        if (owed > 0 && firstBuild) tab = "Talents";
        firstBuild = false;
        if (tab.equals("Ore") && "miner".equals(p.id())) {
            title = "Ore";
            note = "Each ore's share of the bonus bucket. Sell one on its own, or collect them all at once.";
            int open = ProductionMath.openOres(r, s);
            for (int i = 0; i < p.goods().size() && i < s.oreValue.length; i++) {
                var good = p.goods().get(i);
                if (i >= open && s.oreValue[i] < 1) { rows.add(Row.plain(good.name(), "Unlocks at level " + r.milestones()[i - 1] + ".").icon(good.item())); continue; }
                double value = s.oreValue[i];
                rows.add(new Row(good.name() + "   " + ProductionMath.format(value / ProductionMath.orePrice(i)) + " in the bucket",
                    "Worth " + ProductionMath.format(value) + " " + p.unit() + ". Sell it for its share of the bonus.", "Sell", "SellOre:" + i, value >= 1).icon(good.item()));
                if (i < open) {
                    int rank = s.oreRanks[i];
                    double cost = Math.ceil(ProductionMath.toolCost(r, rank));
                    rows.add(new Row(good.name() + " output   rank " + rank, "Each rank raises this ore's output, a little less each time.",
                        ProductionMath.format(cost), "RaiseOre:" + i, s.purse >= cost).icon(good.item()));
                }
            }
        } else if (owed > 0 && tab.equals("Talents")) {
            title = "Talents";
            note = owed == 1 ? "A talent card is waiting for you." : owed + " talent cards are waiting for you.";
            rows.add(new Row("Choose a talent", "A milestone was reached. Pick one of three cards.", "Choose", "Talent", true).icon("Ingredient_Bar_Gold"));
            for (String id : s.talents) { var card = p.card(id); if (card != null) rows.add(Row.plain(card.name() + "   " + pathName(card.path()), card.text()).icon(p.pathItem(card.path()))); }
        } else if (tab.equals("Talents")) {
            title = "Talents";
            note = "Bounty " + Professions.held(p, s, "bounty") + ", Fortune " + Professions.held(p, s, "fortune") + ", Vigor " + Professions.held(p, s, "vigor")
                + ". Three cards of one path give its set bonus.";
            for (String id : s.talents) { var card = p.card(id); if (card != null) rows.add(Row.plain(card.name() + "   " + pathName(card.path()), card.text()).icon(p.pathItem(card.path()))); }
            if (s.talents.isEmpty()) rows.add(Row.plain("No talents yet", "The first card is dealt at level " + r.milestones()[0] + "."));
            else { double cost = runtime.reshuffleCost(station); rows.add(new Row("Reshuffle", "Hand every card back and choose again.", ProductionMath.format(cost), "Reshuffle", s.purse >= cost).icon("Rail_Kart")); }
        } else if (tab.equals("Album")) {
            title = "Album   " + s.finds.size() + " of " + p.finds().size();
            note = "Rare finds turn up now and then and come out when you collect. Each one adds 1% output for good.";
            for (var find : p.finds()) rows.add(s.finds.contains(find.id()) ? Row.plain(find.name(), find.text()).icon(find.item()) : Row.plain("Not found yet", p.timber() ? "Keep chopping at the yard." : p.bigCatch() ? "Keep fishing at the pond." : p.harvest() ? "Keep the plot growing." : "Keep the mine working."));
        } else if (tab.equals("Orders")) {
            var plot = runtime.plot(station.row.plot);
            synchronized (plot) {
                var estate = plot.plot();
                long open = estate.orders.stream().filter(order -> !order.complete()).count();
                title = "Today's orders";
                note = "New orders arrive every day.";
                for (var order : estate.orders) rows.add(Row.plain((order.complete() ? "Done: " : "") + PlotProduction.orderText(order, p.unit()),
                    ProductionMath.format(Math.min(order.done, order.goal)) + " of " + ProductionMath.format(order.goal))
                    .icon(switch (order.kind) { case "collect" -> p.good(ProductionMath.tier(r, s.level)).item(); case "golden" -> "Ingredient_Bar_Gold"; case "levels" -> p.upgradeItem(ProductionMath.tier(r, s.level)); default -> "Tool_Pickaxe_Copper"; }));
                if (estate.orders.isEmpty()) rows.add(Row.plain("No orders today", "New orders come tomorrow."));
                else if (open == 0) rows.add(Row.plain("All done for today", "Come back tomorrow for new orders."));
                rows.add(Row.plain("Daily work boost", "+" + Math.round(IdleMath.pressBonus(runtime.idle, s, ProductionRuntime.today()) * 100)
                    + "% output until midnight UTC. " + runtime.energyLeft(station) + " of " + r.dailyEnergy() + " presses left today. Streak: day "
                    + estate.streak + ".").icon("Tool_Pickaxe_Copper"));
            }
        } else if (tab.equals("Estate")) {
            title = "Renown";
            note = "Each Renown star boosts this station until the production season ends.";
            if (ProductionMath.canRebuild(r, s)) rows.add(new Row("Rebuild for Renown", "Back to level 1 for a star worth +" + Math.round(r.renownBonus() * 100)
                + "% output this season. Rebuilding keeps your tools, talents and album.", "Rebuild", "Rebuild", true).icon("Ingredient_Bar_Gold"));
            else rows.add(Row.plain("Renown", "At level " + r.renownLevel() + ", rebuild from level 1 to earn a star.").icon("Ingredient_Bar_Gold"));
        } else {
            title = "Tools";
            note = handEnergyNote(s);
            for (int i = 0; i < 4; i++) {
                int rank = s.tools[i];
                double cost = ProductionMath.stationToolCost(r, rank);
                rows.add(new Row((i == ProductionRules.STORES ? "Cart" : p.tools().get(i)) + "   rank " + rank,
                    i == ProductionRules.STORES ? "Raises the top of the cart roll to " + Math.round(IdleMath.cartTop(runtime.idle, s) * 100) + "%." :
                    (i == ProductionRules.FORTUNE && (p.bigCatch() || p.timber()) ? "Better luck with rare finds" : i == ProductionRules.FORTUNE && p.harvest() ? HARVEST_LUCK_ROLE : TOOL_ROLES[i]) + ".",
                    ProductionMath.format(cost), "Tool:" + i, rank < Integer.MAX_VALUE && s.purse >= cost)
                    .icon(p.toolItems().get(i)));
            }
            String[] handNames = {"Hand yield", "Hand speed", "Firm Grip"};
            String[] handEffects = {"Earn more per press.", "Press again sooner.", "Each press raises today's output a little more, up to 1.5%."};
            for (int i = 0; i < handNames.length; i++) {
                int tool = StationProgress.HAND_YIELD + i;
                int rank = s.tools[tool];
                double cost = ProductionMath.stationToolCost(r, rank);
                rows.add(new Row(handNames[i] + "   rank " + rank, handEffects[i],
                    ProductionMath.format(cost), "Tool:" + tool, rank < Integer.MAX_VALUE && s.purse >= cost)
                    .icon(p.toolItems().get(0)));
            }
        }
        c.set("#TabTitle.TextSpans", Message.raw(title));
        c.set("#TabNote.TextSpans", Message.raw(note));
        return rows;
    }

    private static String handEnergyNote(StationProgress station) {
        return "Upgrades cost Silver Coins. Presses left today: "
            + Math.max(0, ProductionRules.DEFAULT.dailyEnergy() - station.pressesOn(ProductionRuntime.today())) + " of " + ProductionRules.DEFAULT.dailyEnergy() + ".";
    }

    /** Rows the goods ladder has room for. */
    private static final int TIER_ROWS = 8;

    private static String pathName(String path) { return PATH_NAMES[Math.max(0, Profession.PATHS.indexOf(path))]; }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            String action = data.action;
            if (action.equals("Close")) { close(); return; }
            if (action.startsWith("Tab") && java.util.Set.of("TabTools","TabAlbum","TabOrders","TabEstate","TabTalents","TabOre").contains(action)) { tab = action.substring(3); rebuild(); return; }
            if (action.equals("Collect")) {
                if (collects) { close(); ProductionActions.use(runtime, world, ref, store, playerRef, station, "COLLECT"); }
                return;
            }
            boolean selling = action.startsWith("SellOre:");
            int ore = action.startsWith("SellOre:") || action.startsWith("RaiseOre:") ? oreIndex(action.substring(action.indexOf(':') + 1)) : -1;
            if ((selling || action.startsWith("RaiseOre:")) && (!tab.equals("Ore") || ore < 0)) return;
            if (!(selling ? collects : manages)) return;
            String capability = selling ? GuildService.COLLECT_STATIONS : "housing.prop.place";
            runtime.checkUse(world, station, playerRef, capability, allowed -> {
                if (allowed && !isDismissed() && ref.isValid()) manage(ref, store, action, ore);
            });
        });
    }

    private static int oreIndex(String value) {
        if (value == null || value.length() != 1) return -1;
        int index = value.charAt(0) - '0';
        return index >= 0 && index < TIER_ROWS ? index : -1;
    }

    private void manage(Ref<EntityStore> ref, Store<EntityStore> store, String action, int ore) {
        var world = store.getExternalData().getWorld();
        if (action.startsWith("RaiseOre:")) {
            if (runtime.upgradeOre(station, ore)) ProductionActions.note(playerRef, 8);
        } else if (action.startsWith("SellOre:")) {
            var sold = runtime.collect(station, ore);
            playerRef.sendMessage(Message.raw(sold == null ? "There is nothing ready to sell yet." :
                "Sold " + runtime.profession(station).goods().get(ore).name() + " for " + ProductionMath.format(sold.haul().amount()) + " Silver Coins."));
        } else if (action.equals("Buy")) {
            if (runtime.upgrade(station, 1)[0] > 0) ProductionActions.note(playerRef, 4);
        } else if (action.equals("Cancel")) {
            if (runtime.cancelQueued(station)) ProductionActions.note(playerRef, 2);
        } else if (action.startsWith("Tool:")) {
            if (runtime.tool(station, Integer.parseInt(action.substring(5)))) ProductionActions.note(playerRef, 8);
        } else if (action.equals("Talent")) {
            if (ProductionTalentPage.owed(runtime, station)) { ProductionTalentPage.open(runtime, ref, store, playerRef, station); return; }
        } else if (action.equals("Reshuffle")) {
            runtime.reshuffle(station);
        } else if (action.equals("Rebuild")) {
            if (runtime.rebuild(station)) {
                ProductionActions.sound(playerRef, "SFX_Discovery_Z1_Medium");
                ProductionHud.banner(playerRef, "RENOWN", "Rebuilt from level 1 with a new star", 4);
                runtime.showTier(world, station, playerRef.getUuid());
            }
        }
        rebuild();
    }

    /** A new tier: the banner, the fanfare, and the station itself rebuilt in its richer look. */
    private void milestone() {
        Profession p = runtime.profession(station);
        int tier;
        synchronized (station) { tier = ProductionMath.tier(runtime.rules, station.row.progress.level); }
        ProductionActions.sound(playerRef, "SFX_Discovery_Z1_Medium");
        ProductionHud.banner(playerRef, p.station().toUpperCase() + " REACHED TIER " + tier, tier <= p.goods().size() ? p.good(tier).name() + " unlocked. Output doubled"
            : tier > Math.max(runtime.rules.tiers(), p.goods().size()) ? ProductionMath.goodName(runtime.rules, p, tier) + ". Output doubled" : "Output doubled", 5);
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        runtime.menus.dismiss(playerRef.getUuid(), this);
        super.onDismiss(ref, store);
    }

    public static final class Data {
        public String action;
        public String ore;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("Ore", Codec.STRING), (d, v) -> d.ore = v, d -> d.ore).add().build();
    }
}
