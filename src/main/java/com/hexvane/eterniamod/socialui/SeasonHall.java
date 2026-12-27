package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.PremiumService;
import com.hexvane.eterniamod.domain.RankRewards;
import com.hexvane.eterniamod.domain.SeasonService;
import com.hexvane.eterniamod.ui.ContentImages;
import com.hexvane.eterniamod.ui.CurrencyUi;
import com.hexvane.eterniamod.ui.UiAnchors;
import com.hypixel.hytale.server.core.ui.Anchor;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** The Banner Hall season screens: one hanging banner per pass, and a pass page with every level on one track. */
public final class SeasonHall {
    private SeasonHall() {}

    static final int TRACK_WIDTH = 1120, TILE_WIDTH = 100, TILE_HEIGHT = 96, TILE_GAP = 3;
    private static final String[] STYLES = {"Hearth", "Tide", "Ember", "Grove"};
    private static final Map<String, String> COLORS = Map.of("Hearth", "#d8b66b", "Tide", "#6fc3cf", "Ember", "#e58b5a", "Grove", "#93c47d");
    private static final Map<String, String> KNOWN = Map.of("eternia:foundations", "Hearth", "eternia:beta_season", "Hearth");

    public record Banner(String id, String name, String style, boolean active, boolean paid, int level, int maxLevel, long intoLevel, long levelSpan, long toNext,
                  String nextLabel, String nextName, String nextContent, int ready) {}
    record Tile(int level, boolean free, String name, String contentId, String state, String route) {}
    record Quest(String name, String goal, long count, long total, long xp) {}
    /** One way to earn XP and today's progress. {@code limit} is the most XP it gives in a day, 0 for no limit. */
    record Earn(String name, String item, String gives, long earned, long limit) {}
    /** {@code earn} is shown instead of the reward track when it is not empty. */
    record Screen(List<Banner> banners, Banner focus, List<Tile> tiles, List<Quest> quests, List<Earn> earn) {
        static Screen hall(List<Banner> banners) { return new Screen(banners, null, List.of(), List.of(), List.of()); }
    }

    /** The pass to open: the asked one while it is offered, else the only one there is, else "" for the hall of banners. */
    static String open(String asked, Collection<String> offered) {
        if (offered.contains(asked)) return asked;
        return offered.size() == 1 ? offered.iterator().next() : "";
    }

    static List<Earn> earn(List<SeasonService.DailyXp> daily) {
        var list = new ArrayList<Earn>();
        for (var today : daily) {
            var rate = today.rate();
            if (rate.xp() == 0) continue;
            list.add(new Earn(earnName(rate.activity()), earnItem(rate.activity()),
                CurrencyUi.amount(rate.per()) + " " + unit(rate.activity(), rate.per() == 1) + ": " + CurrencyUi.amount(rate.xp()) + " XP",
                today.earned(), rate.dailyMax() / rate.per() * rate.xp()));
        }
        return list;
    }

    private static String earnName(SeasonService.ActivityKind activity) {
        return switch (activity) {
            case HARVEST -> "Harvest crops"; case KILL -> "Defeat enemies"; case FISH_TRAP -> "Empty fish traps"; case MINE -> "Mine ore";
            case PLAYTIME -> "Spend time in Eternia"; case DISCOVER -> "Discover a new creature"; case TRAVEL -> "Travel"; case ELITE -> "Defeat an elite";
            case BOSS -> "Defeat a boss"; case TAME -> "Tame an animal"; case ANIMAL -> "Collect from animals"; case ACQUIRE -> "Gather resources";
            case MINIGAME -> "Play a minigame"; case INTEGRATION -> "Finish an activity";
        };
    }

    private static String unit(SeasonService.ActivityKind activity, boolean one) {
        return switch (activity) {
            case HARVEST -> one ? "crop" : "crops"; case KILL -> one ? "enemy" : "enemies"; case FISH_TRAP -> one ? "trap" : "traps"; case MINE -> "ore";
            case PLAYTIME -> one ? "minute" : "minutes"; case DISCOVER -> one ? "creature" : "creatures"; case TRAVEL -> one ? "block" : "blocks";
            case ELITE -> one ? "elite" : "elites"; case BOSS -> one ? "boss" : "bosses"; case TAME, ANIMAL -> one ? "animal" : "animals";
            case ACQUIRE -> one ? "resource" : "resources"; case MINIGAME -> one ? "game" : "games"; case INTEGRATION -> one ? "activity" : "activities";
        };
    }

    /** A vanilla item that pictures the activity. */
    private static String earnItem(SeasonService.ActivityKind activity) {
        return switch (activity) {
            case HARVEST -> "Tool_Sickle_Iron"; case KILL -> "Weapon_Sword_Iron"; case FISH_TRAP -> "Tool_Fishing_Trap"; case MINE -> "Ore_Iron";
            case PLAYTIME -> "Deco_Lantern"; case DISCOVER -> "Deco_Kweebec_Plush"; case TRAVEL -> "Deco_Map"; case ELITE -> "Weapon_Battleaxe_Iron";
            case BOSS -> "Weapon_Sword_Doomed"; case TAME -> "Tool_Feedbag"; case ANIMAL -> "Food_Egg"; case ACQUIRE -> "Furniture_Ancient_Sack";
            case MINIGAME -> "Deco_Goblin_Plush"; case INTEGRATION -> "Deco_Scroll";
        };
    }

    /** "100 Crowns", "House hex x2", "Aqua Lamp". */
    static String rewardName(SeasonService.Reward reward, Function<String, String> names) {
        if (PremiumService.CROWNS.equals(reward.contentId())) return CurrencyUi.amount(reward.quantity()) + (reward.quantity() == 1 ? " Crown" : " Crowns");
        return names.apply(reward.contentId()) + (reward.quantity() > 1 ? " x" + reward.quantity() : "");
    }

    /** Each pass keeps the same look; unknown passes take one of the four styles from their id. */
    static String style(String seasonId) {
        return KNOWN.getOrDefault(seasonId, STYLES[Math.floorMod(seasonId.hashCode(), STYLES.length)]);
    }

    public static Banner banner(SeasonService.Definition season, SeasonService.Progress progress, Set<SeasonService.Reward> claimed, Function<String, String> names) {
        var thresholds = season.thresholds();
        int max = thresholds.size(), level = progress.level();
        long previous = level == 0 ? 0 : thresholds.get(level - 1), next = level < max ? thresholds.get(level) : previous;
        int ready = 0;
        SeasonService.Reward upcoming = null;
        for (var reward : season.rewards()) {
            boolean usable = reward.track() == SeasonService.Track.FREE || progress.paid();
            if (usable && reward.level() <= level && !claimed.contains(reward)) ready++;
            if (usable && reward.level() > level && (upcoming == null || reward.level() < upcoming.level()
                || reward.level() == upcoming.level() && reward.track() == SeasonService.Track.FREE && upcoming.track() != SeasonService.Track.FREE)) upcoming = reward;
        }
        return new Banner(season.id(), season.name(), style(season.id()), progress.active(), progress.paid(), level, max,
            progress.xp() - previous, next - previous, Math.max(0, next - progress.xp()),
            upcoming == null ? "Rewards" : "Next at level " + upcoming.level(),
            upcoming == null ? (ready > 0 ? "Ready to claim" : "All earned") : rewardName(upcoming, names),
            upcoming == null ? "" : upcoming.contentId(), ready);
    }

    static List<Tile> tiles(SeasonService.Definition season, SeasonService.Progress progress, Set<SeasonService.Reward> claimed, Function<String, String> names) {
        var rewards = new ArrayList<>(season.rewards());
        rewards.sort(Comparator.comparingInt(SeasonService.Reward::level).thenComparing(SeasonService.Reward::track).thenComparingInt(SeasonService.Reward::index));
        var tiles = new ArrayList<Tile>();
        for (var reward : rewards) {
            boolean free = reward.track() == SeasonService.Track.FREE, done = claimed.contains(reward);
            boolean ready = !done && progress.level() >= reward.level() && (free || progress.paid());
            String state = done ? "claimed" : ready ? "ready" : !free && !progress.paid() ? "premium" : "locked";
            tiles.add(new Tile(reward.level(), free, rewardName(reward, names), reward.contentId(), state, ready ? "reward:" + reward.track() + ":" + reward.level() + ":" + reward.index() : ""));
        }
        return tiles;
    }

    static Quest quest(SeasonService.QuestProgress progress, String name, String goal) {
        return new Quest(name, goal, Math.min(progress.count(), progress.quest().required()), progress.quest().required(), progress.quest().bonusXp());
    }

    /** Fills #Hall or #PassView of ServicesSeason.ui. bind(selector, route) registers a click. */
    static void render(UICommandBuilder c, Screen screen, BiConsumer<String, String> bind, boolean busy) {
        boolean pass = screen.focus() != null;
        c.set("#Hall.Visible", !pass);
        c.set("#PassView.Visible", pass);
        c.set("#Rows.Visible", false);
        c.set("#SeasonProgress.Visible", false);
        if (!pass) {
            for (int i = 0; i < screen.banners().size(); i++) {
                Banner banner = screen.banners().get(i);
                String selector = "#Hall[" + i + "]";
                c.append("#Hall", "EterniaMod/SeasonBanner.ui");
                fillBanner(c, selector, banner);
                if (!busy) bind.accept(selector, "season_view:" + banner.id());
            }
            return;
        }
        Banner focus = screen.focus();
        c.append("#PassBanner", "EterniaMod/SeasonBanner.ui");
        fillBanner(c, "#PassBanner[0]", focus);
        boolean earn = !screen.earn().isEmpty();
        c.set("#PassRewards.Visible", !earn);
        c.set("#PassEarn.Visible", earn);
        if (earn) { earnLines(c, screen.earn()); return; }
        int levels = Math.max(1, focus.maxLevel());
        c.set("#TrackTitle.Text", "All " + levels + " levels");
        int width = trackWidth(screen.tiles());
        String hint = SeasonService.BETA_PASS.equals(focus.id()) ? "Every beta reward is free and yours to keep." : "Free above, premium below.";
        c.set("#TrackHint.Text", width > TRACK_WIDTH ? hint + " Scroll across to see more rewards." : hint);
        c.setObject("#TrackArea.Anchor", UiAnchors.size(width, 290));
        int markerCenter = center(Math.max(1, focus.level()), levels, width);
        bar(c, "#TrackFill", "#TrackRest", reached(focus, levels, width), width);
        c.setObject("#TrackMarker.Anchor", box(markerCenter - 14, 125, 28, 28));
        c.set("#TrackMarker.Visible", focus.level() > 0);
        int step = levels > 50 ? 10 : 5;
        for (int level = 1; level <= levels; level++) {
            if (level != 1 && level % step != 0 && level != levels) continue;
            String color = level <= focus.level() ? "#f0e8d5" : "#b5c3b8";
            c.appendInline("#TrackMarks", "Label { Anchor: (Left: " + (center(level, levels, width) - 20) + ", Top: 150, Width: 40, Height: 18); Text: \"" + level
                + "\"; Style: (FontSize: 12, TextColor: " + color + ", RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }");
        }
        int[] free = place(screen.tiles(), true, levels, width), paid = place(screen.tiles(), false, levels, width);
        int freeIndex = 0, paidIndex = 0;
        Tile spotlight = null, upcoming = null;
        for (int i = 0; i < screen.tiles().size(); i++) {
            Tile tile = screen.tiles().get(i);
            int left = tile.free() ? free[freeIndex++] : paid[paidIndex++], top = tile.free() ? 14 : 190;
            String line = tile.level() <= focus.level() ? "#d8b66b" : "#45615d";
            c.appendInline("#TrackMarks", "Group { Anchor: (Left: " + (left + TILE_WIDTH / 2 - 1) + ", Top: " + (tile.free() ? 110 : 170) + ", Width: 2, Height: " + (tile.free() ? 22 : 20) + "); Background: " + line + "; }");
            String selector = "#TrackTiles[" + i + "]";
            c.append("#TrackTiles", "EterniaMod/SeasonTile.ui");
            c.setObject(selector + ".Anchor", box(left, top, TILE_WIDTH, TILE_HEIGHT));
            ContentImages.row(c, selector, tile.contentId());
            c.set(selector + " #TileName.Text", tile.name());
            c.set(selector + " #TileTag.Text", switch (tile.state()) { case "claimed" -> "Claimed"; case "ready" -> "Claim"; case "premium" -> tile.level() <= focus.level() ? "Premium" : "Level " + tile.level(); default -> "Level " + tile.level(); });
            c.set(selector + " #TileLock.Visible", tile.state().equals("premium"));
            c.set(selector + " #TileGlow.Visible", tile.state().equals("ready"));
            c.set(selector + " #TileButton.Disabled", busy || tile.route().isEmpty());
            if (!tile.route().isEmpty()) bind.accept(selector + " #TileButton", tile.route());
            if (spotlight == null && tile.state().equals("ready")) spotlight = tile;
            if (upcoming == null && tile.state().equals("locked")) upcoming = tile;
        }
        Tile shown = spotlight != null ? spotlight : upcoming;
        c.set("#SpotClaim.Visible", spotlight != null);
        c.set("#SpotClaim.Disabled", busy);
        if (spotlight != null) bind.accept("#SpotClaim", spotlight.route());
        c.set("#SpotKicker.Text", shown == null ? "Rewards" : (spotlight != null ? "Ready to claim" : "Next reward") + " · Level " + shown.level() + " · " + (shown.free() ? "Free" : "Premium"));
        // Without the premium pass its rewards are never "next"; once the free ones are done, say what is left.
        long premium = screen.tiles().stream().filter(tile -> tile.state().equals("premium")).count();
        c.set("#SpotName.Text", shown != null ? shown.name() : premium > 0 ? "Every free reward claimed" : "Every reward claimed");
        ContentImages.row(c, "#SpotReward", shown == null ? "" : shown.contentId());
        c.set("#SpotDetail.Text", shown == null
            ? (premium > 0 ? "The premium pass unlocks " + premium + (premium == 1 ? " more reward." : " more rewards.") : "Well done. Your rewards are yours to keep.")
            : spotlight != null ? claimNote(shown.contentId())
            : (shown.level() - focus.level()) + (shown.level() - focus.level() == 1 ? " level to go." : " levels to go."));
        c.set("#QuestReset.Text", "Dailies reset at 00:00 UTC");
        var quests = screen.quests();
        if (quests.isEmpty()) c.appendInline("#QuestLines", "Label { Anchor: (Height: 24); Text: \"No quests for this pass yet.\"; Style: (FontSize: 14, TextColor: #b5c3b8); }");
        for (int i = 0; i < quests.size(); i++) {
            Quest quest = quests.get(i);
            String selector = "#QuestLines[" + i + "]";
            boolean done = quest.count() >= quest.total();
            c.append("#QuestLines", "EterniaMod/SeasonQuestLine.ui");
            c.set(selector + " #QstName.Text", quest.name());
            c.set(selector + " #QstGoal.Text", quest.goal());
            c.set(selector + " #QstCount.Text", quest.count() + "/" + quest.total());
            c.set(selector + " #QstReward.Text", done ? "Done" : "+" + CurrencyUi.amount(quest.xp()) + " XP");
            bar(c, selector + " #QstFill", selector + " #QstRest", quest.count(), quest.total());
        }
    }

    private static String claimNote(String contentId) {
        return switch (contentId) {
            case PremiumService.CROWNS -> "The Crowns go straight to your balance.";
            case RankRewards.HOUSE_HEX -> "It is added to your house hexes. Place it from Home.";
            case RankRewards.PRODUCTION_HEX -> "It is added to your production hexes. Place it from Home.";
            default -> "It goes straight to your collection.";
        };
    }

    private static void earnLines(UICommandBuilder c, List<Earn> earn) {
        for (int i = 0; i < earn.size(); i++) {
            Earn line = earn.get(i);
            String column = i % 2 == 0 ? "#XpLeft" : "#XpRight", selector = column + "[" + i / 2 + "]";
            boolean limited = line.limit() > 0;
            c.append(column, "EterniaMod/SeasonXpLine.ui");
            c.set(selector + " #XplItem.ItemId", line.item());
            c.set(selector + " #XplName.Text", line.name());
            c.set(selector + " #XplGives.Text", line.gives());
            c.set(selector + " #XplToday.Text", limited ? CurrencyUi.amount(line.earned()) + " of " + CurrencyUi.amount(line.limit()) + " XP today"
                : CurrencyUi.amount(line.earned()) + " XP today");
            c.set(selector + " #XplNote.Text", !limited ? "No daily limit" : line.earned() >= line.limit() ? "Done for today" : "");
            c.set(selector + " #XplBar.Visible", limited);
            if (limited) bar(c, selector + " #XplFill", selector + " #XplRest", line.earned(), line.limit());
        }
    }

    /** Fills one appended SeasonBanner.ui; the Gatehouse desk shares it with the Journal. */
    public static void fillBanner(UICommandBuilder c, String selector, Banner banner) {
        boolean complete = banner.level() >= banner.maxLevel();
        c.set(selector + " #BanArt.AssetPath", "EterniaMod/SeasonArt/Banner" + banner.style() + (banner.active() ? "Active" : "") + ".png");
        c.set(selector + " #BanStatus.Text", (banner.active() ? "Active" : "Paused") + " · " + (banner.paid() ? "Premium" : "Free"));
        c.set(selector + " #BanName.Text", banner.name());
        c.set(selector + " #BanLevel.Text", String.valueOf(banner.level()));
        c.set(selector + " #BanMax.Text", "/ " + banner.maxLevel());
        c.setObject(selector + " #BanFill.Background", new PatchStyle().setColor(Value.of(COLORS.get(banner.style()))));
        bar(c, selector + " #BanFill", selector + " #BanRest", complete ? 1 : banner.intoLevel(), complete ? 1 : banner.levelSpan());
        c.set(selector + " #BanLine.Text", complete ? "Every level reached" : CurrencyUi.amount(banner.toNext()) + " XP to level " + (banner.level() + 1));
        c.set(selector + " #BanNextLabel.Text", banner.nextLabel());
        c.set(selector + " #BanNextName.Text", banner.nextName());
        ContentImages.row(c, selector + " #BanNext", banner.nextContent());
        c.set(selector + " #BanBadge.Visible", banner.ready() > 0);
        c.set(selector + " #BanBadge.Text", banner.ready() + " to claim");
    }

    static int trackWidth(List<Tile> tiles) {
        int free = (int) tiles.stream().filter(Tile::free).count();
        int largestRow = Math.max(free, tiles.size() - free);
        return Math.max(TRACK_WIDTH, largestRow * (TILE_WIDTH + TILE_GAP) - TILE_GAP);
    }

    /** Where each tile of one track sits: under its level, nudged apart so tiles never overlap. */
    static int[] place(List<Tile> tiles, boolean free, int levels, int width) {
        var lefts = new ArrayList<Integer>();
        for (Tile tile : tiles) if (tile.free() == free) lefts.add(Math.max(0, Math.min(width - TILE_WIDTH, center(tile.level(), levels, width) - TILE_WIDTH / 2)));
        int[] result = lefts.stream().mapToInt(Integer::intValue).toArray();
        for (int i = 1; i < result.length; i++) result[i] = Math.max(result[i], result[i - 1] + TILE_WIDTH + TILE_GAP);
        for (int i = result.length - 1; i >= 0; i--) {
            int limit = i == result.length - 1 ? width - TILE_WIDTH : result[i + 1] - TILE_WIDTH - TILE_GAP;
            result[i] = Math.max(0, Math.min(result[i], limit));
        }
        return result;
    }

    /** The first and last level sit half a tile in, so a tile on either end is still centred on its level. */
    static int center(int level, int levels, int width) {
        return levels <= 1 ? width / 2 : TILE_WIDTH / 2 + Math.round((level - 1) * (float) (width - TILE_WIDTH) / (levels - 1));
    }

    /** How far along the track the filled part ends: the player's level plus the part of the next one already earned. */
    static int reached(Banner banner, int levels, int width) {
        if (banner.level() >= levels) return width;
        int from = banner.level() == 0 ? 0 : center(banner.level(), levels, width), to = center(banner.level() + 1, levels, width);
        return from + (int) (banner.levelSpan() <= 0 ? 0 : (to - from) * banner.intoLevel() / banner.levelSpan());
    }

    private static Anchor box(int left, int top, int width, int height) {
        var anchor = UiAnchors.size(width, height);
        anchor.setLeft(Value.of(left));
        anchor.setTop(Value.of(top));
        return anchor;
    }

    private static void bar(UICommandBuilder c, String fill, String rest, long value, long total) {
        int amount = total <= 0 ? 0 : (int) Math.max(0, Math.min(1000, (double) value / total * 1000));
        c.set(fill + ".Visible", amount > 0);
        c.set(rest + ".Visible", amount < 1000);
        c.set(fill + ".FlexWeight", Math.max(1, amount));
        c.set(rest + ".FlexWeight", Math.max(1, 1000 - amount));
    }
}
