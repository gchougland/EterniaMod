package com.hexvane.eterniamod.socialui;

import com.google.gson.*;
import com.hexvane.eterniamod.domain.OwnershipService.Kind;
import com.hexvane.eterniamod.domain.SeasonService.*;
import com.hexvane.eterniamod.ui.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/** A pass shaped like the Beta Season, and the commands the Journal sends for it, written out for ui_render. */
final class SeasonPassFixtures {
    private SeasonPassFixtures() {}

    static final String ID = "eternia:beta_season";
    private static final String[] FREE = {"prop/aqua_lamp", "title/wayfarer", "prop/potion_shelf", "prop/cacti", "currency/crowns", "prop/stone_hearth",
        "title/founder_of_the_realm", "prop/garden_lanterns", "wearable/citadel_jacket", "pet/corn_buddy"};
    private static final String[] PAID = {"currency/crowns", "voucher/house_hex", "title/lantern_keeper", "voucher/production_hex", "prop/rose_arbour", "currency/crowns",
        "outfit/citadel_traveler", "pet/moonmoth_fox", "currency/crowns", "house/golden_eaves_pagoda"};
    /** The shared names. Catalog content needs the running plugin, so here it takes the same last fallback. */
    static final Function<String, String> NAMES = id -> id.startsWith("eternia:voucher/") || id.startsWith("eternia:currency/") ? UiPresentation.contentName(id) : UiPresentation.friendlyId(id);
    static final Definition PASS = pass();

    private static Definition pass() {
        var levels = new ArrayList<Long>(); for (int i = 1; i <= 100; i++) levels.add(i * 700L);
        var rewards = new ArrayList<Reward>();
        for (int i = 0; i < 10; i++) { rewards.add(reward(Track.PAID, i, PAID[i])); rewards.add(reward(Track.FREE, i, FREE[i])); }
        return new Definition(ID, "Beta Season", levels, rewards, List.of(
            quest("mine", ActivityKind.MINE, "A miner's morning", 40, Cadence.DAILY), quest("hunt", ActivityKind.KILL, "On patrol", 12, Cadence.DAILY),
            quest("harvest", ActivityKind.HARVEST, "A fruitful week", 300, Cadence.WEEKLY), quest("fish", ActivityKind.FISH_TRAP, "The week's catch", 20, Cadence.WEEKLY)));
    }
    private static Reward reward(Track track, int i, String content) {
        boolean crowns = content.startsWith("currency"), many = crowns || content.startsWith("voucher");
        return new Reward(track, (i + 1) * 10, 0, "eternia:" + content, many ? Kind.QUANTITY : Kind.UNLOCK, crowns ? 100 : 1);
    }
    private static Quest quest(String id, ActivityKind kind, String name, long required, Cadence cadence) {
        return new Quest("eternia:quest/" + id, kind, ObjectiveKind.COUNT, Set.of(), required, 250, 0L, cadence, name, "");
    }

    static Progress progress(long xp, boolean paid) { return new Progress(ID, "Beta Season", xp, 70000, (int) Math.min(100, xp / 700), paid, true); }

    static Set<Reward> claimed(int upTo, boolean paid) {
        var set = new HashSet<Reward>();
        for (var reward : PASS.rewards()) if (reward.level() <= upTo && (paid || reward.track() == Track.FREE)) set.add(reward);
        return set;
    }

    static final long[][] RATES = {{1, 4, 100}, {1, 1, 500}, {10, 4, 1000}, {1, 3, 100}, {10, 5, 600}, {1, 25, 0}, {100, 2, 10000}, {1, 15, 25}, {1, 75, 5}, {1, 10, 25}, {1, 3, 100}};
    static final ActivityKind[] KINDS = {ActivityKind.KILL, ActivityKind.MINE, ActivityKind.HARVEST, ActivityKind.FISH_TRAP, ActivityKind.PLAYTIME, ActivityKind.DISCOVER,
        ActivityKind.TRAVEL, ActivityKind.ELITE, ActivityKind.BOSS, ActivityKind.TAME, ActivityKind.ANIMAL};
    static List<DailyXp> daily(long... counts) {
        var list = new ArrayList<DailyXp>();
        for (int i = 0; i < KINDS.length; i++) {
            long[] r = RATES[i]; long count = i < counts.length ? counts[i] : 0;
            list.add(new DailyXp(new XpRate(KINDS[i], r[0], r[1], r[2]), count, (r[2] == 0 ? count : Math.min(count, r[2])) / r[0] * r[1]));
        }
        return list;
    }

    static SeasonHall.Screen screen(long xp, boolean paid, Set<Reward> claimed, List<DailyXp> earn) {
        var progress = progress(xp, paid);
        long[] counts = {18, 12, 120, 0};
        var quests = new ArrayList<SeasonHall.Quest>();
        for (int i = 0; i < PASS.quests().size(); i++) {
            var q = PASS.quests().get(i);
            quests.add(SeasonHall.quest(new QuestProgress(q, xp == 0 ? 0 : counts[i], false), UiPresentation.questTitle(q), UiPresentation.questGoal(q)));
        }
        return new SeasonHall.Screen(List.of(), SeasonHall.banner(PASS, progress, claimed, NAMES), SeasonHall.tiles(PASS, progress, claimed, NAMES), quests, SeasonHall.earn(earn));
    }

    /** What EterniaServicesPage.build sends for the Journal's season section with this screen. Keep the two in step. */
    static UICommandBuilder page(SeasonHall.Screen screen, boolean paid) {
        var c = new UICommandBuilder();
        c.append("EterniaMod/ServicesPage.ui");
        c.append("#CurrencyWallet", "EterniaMod/Wallet.ui");
        CurrencyUi.wallet(c, 1250L, 700L);
        JournalChrome.header(c, "Journal", "Journal", null);
        c.set("#JournalShortcut.Visible", false);
        c.set("#HintJournal.Visible", false);
        c.set("#HintCloseText.TextSpans", Message.raw("Close"));
        c.set("#Return.Visible", false);
        String[][] nav = {{"Collection", "collection"}, {"Quests", "quests"}, {"Seasons", "season"}, {"Guild", "guild"}, {"Friends", "members"}, {"Party", "party"},
            {"Home", "housing"}, {"Crown Store", "crown"}, {"Records", "board"}, {"Production", "storage"}};
        for (int i = 0; i < nav.length; i++) JournalChrome.navTab(c, i, nav[i][0], nav[i][1], i == 2, false);
        c.append("#ServicesBody", "EterniaMod/ServicesSeason.ui");
        JournalChrome.section(c, "Season Passes", "season", "Every pass stays yours forever.");
        MenuPagination.sidebar(c, 0, 6);
        c.set("#Previous.Disabled", true);
        c.set("#Next.Disabled", true);
        c.set("#Pagination.Text", "Page 1 / 1");
        c.set("#TrackerSetting.Visible", false);
        c.set("#Tabs.Visible", true);
        boolean earn = !screen.earn().isEmpty();
        JournalChrome.sideTab(c, 0, "Rewards", "season", !earn, false);
        JournalChrome.sideTab(c, 1, "Quests", "quests", false, false);
        JournalChrome.sideTab(c, 2, "Ways to earn XP", "StatsJourney", earn, false);
        String description = "This is your active pass." + (paid ? " Both tracks are yours." : " The premium pass unlocks the second track.");
        c.set("#SectionTitle.TextSpans", Message.raw("Beta Season"));
        c.set("#Description.TextSpans", Message.raw(description));
        c.setObject("#Description.Anchor", UiAnchors.heightWithBottom(Math.max(50, UiPresentation.wrappedHeight(description, 1400, 24)), 8));
        c.set("#Status.TextSpans", Message.raw(""));
        c.set("#Fields.Visible", false);
        c.setObject("#Fields.Anchor", UiAnchors.heightWithBottom(0, 10));
        c.set("#SeasonProgress.Visible", true);
        c.set("#ProgressLabel.Text", "");
        c.set("#ProgressFill.Visible", false);
        c.set("#ProgressRest.Visible", true);
        c.set("#ProgressFill.FlexWeight", 1);
        c.set("#ProgressRest.FlexWeight", 1000);
        SeasonHall.render(c, screen, (selector, route) -> {}, false);
        for (String id : List.of("One", "Two", "Three")) {
            c.set("#Field" + id + "Group.Visible", false);
            c.set("#Field" + id + "Label.TextSpans", Message.raw(""));
            c.set("#Field" + id + ".Value", "");
        }
        for (String id : List.of("#Primary", "#Secondary", "#Tertiary")) {
            c.set(id + ".TextSpans", Message.raw(""));
            c.set(id + ".Visible", false);
            c.set(id + ".Disabled", true);
        }
        c.set("#Status.Visible", false);
        c.set("#Actions.Visible", false);
        return c;
    }

    static void write(String name, UICommandBuilder c) throws Exception {
        var out = new JsonArray();
        for (var command : c.getCommands()) {
            var o = new JsonObject();
            o.addProperty("type", command.type.name());
            if (command.selector != null) o.addProperty("selector", command.selector);
            if (command.text != null) o.addProperty("text", command.text);
            if (command.data != null) o.add("data", JsonParser.parseString(command.data));
            out.add(o);
        }
        var dir = Path.of("build/season-ui");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + ".json"), new Gson().toJson(out));
    }
}
