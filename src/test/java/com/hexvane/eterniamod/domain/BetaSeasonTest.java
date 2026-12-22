package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.domain.SeasonService.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** The Beta Season as shipped: Prowl's XP chart, daily limits, rewards and the single visible pass. */
class BetaSeasonTest {
    private static final String PASS = "eternia:beta_season";
    @TempDir Path data;
    private final UUID player = UUID.randomUUID();
    private Instant now = Instant.parse("2026-12-21T12:00:00Z");
    private EterniaServices services;

    @BeforeEach void load() {
        var clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        services = new EterniaServices(new InMemoryStore(), clock, UUID::randomUUID);
        GameplayContent.load(services, data);
        services.accounts().recordAuthenticatedLogin(player, "Tester");
        services.seasons().ensureSelected(player);
    }

    private long record(ActivityKind kind, long quantity, long xp) {
        long before = xp();
        services.seasons().recordActivity(new Activity(UUID.randomUUID(), player, kind, "no_quest_target", quantity, xp, UUID.randomUUID().toString(), true, now));
        return xp() - before;
    }
    private long xp() { return services.seasons().progress(player).getFirst().xp(); }

    @Test void onlyTheBetaSeasonIsOffered() {
        var passes = services.seasons().progress(player);
        assertEquals(List.of(PASS), passes.stream().map(Progress::id).toList());
        assertTrue(passes.getFirst().active());
        assertEquals(70_000, passes.getFirst().totalXp());
        var sold = services.premium().listed().stream().map(PremiumService::seasonOf).flatMap(Optional::stream).toList();
        assertEquals(List.of(PASS), sold);
    }

    @Test void aPlayerOnAnOldPassMovesToTheBetaSeason() {
        // Any other stored pass is hidden too, even one whose id sorts first.
        services.seasons().register(new Definition("eternia:a_draft", "Draft", List.of(1L), List.of(), List.of()));
        assertEquals(List.of(PASS), services.seasons().progress(player).stream().map(Progress::id).toList());
        services.seasons().select(player, "eternia:a_draft");
        services.seasons().ensureSelected(player);
        assertTrue(services.seasons().progress(player).getFirst().active());
    }

    @Test void everyActivityStopsAtItsDailyLimitAndStartsAgainTheNextDay() {
        var limits = Map.of(ActivityKind.HARVEST, 400L, ActivityKind.KILL, 400L, ActivityKind.FISH_TRAP, 300L, ActivityKind.MINE, 500L,
            ActivityKind.PLAYTIME, 300L, ActivityKind.TRAVEL, 200L, ActivityKind.ELITE, 375L, ActivityKind.BOSS, 375L, ActivityKind.TAME, 250L, ActivityKind.ANIMAL, 300L);
        for (int day = 0; day < 2; day++, now = now.plus(Duration.ofDays(1))) {
            long total = 0;
            for (var limit : limits.entrySet()) {
                assertEquals(limit.getValue(), record(limit.getKey(), 20_000, 1), limit.getKey().name());
                assertEquals(0, record(limit.getKey(), 20_000, 1), limit.getKey() + " after its limit");
                total += limit.getValue();
            }
            assertEquals(3_400, total);
        }
        assertEquals(1_000 * 25, record(ActivityKind.DISCOVER, 1_000, 1), "discoveries have no daily limit");
    }

    @Test void partialAmountsAddUp() {
        for (int crop = 1; crop < 10; crop++) assertEquals(0, record(ActivityKind.HARVEST, 1, 30));
        assertEquals(4, record(ActivityKind.HARVEST, 1, 30));
        var today = services.seasons().dailyXp(player, PASS).stream().filter(d -> d.rate().activity() == ActivityKind.HARVEST).findFirst().orElseThrow();
        assertEquals(10, today.count()); assertEquals(4, today.earned());
        now = now.plus(Duration.ofDays(1));
        assertTrue(services.seasons().dailyXp(player, PASS).stream().allMatch(d -> d.count() == 0));
    }

    @Test void aKillReportedForQuestsOnlyGivesNoXpAndUsesNoneOfTheLimit() {
        assertEquals(0, record(ActivityKind.KILL, 1, 0));
        assertEquals(400, record(ActivityKind.KILL, 100, 1));
    }

    @Test void aLateEventFromYesterdayCannotReopenTheLimit() {
        var yesterday = now.minus(Duration.ofDays(1));
        assertEquals(500, record(ActivityKind.MINE, 500, 1));
        long before = xp();
        services.seasons().recordActivity(new Activity(UUID.randomUUID(), player, ActivityKind.MINE, "no_quest_target", 500, 1, "late", true, yesterday));
        assertEquals(before, xp());
        assertEquals(0, record(ActivityKind.MINE, 500, 1));
    }

    @Test void questXpIsOnTopOfTheLimit() {
        record(ActivityKind.MINE, 500, 1);
        var quest = services.seasons().quests(player, PASS).stream().map(QuestProgress::quest)
            .filter(q -> q.activity() == ActivityKind.MINE && q.cadence() == Cadence.DAILY).findFirst().orElseThrow();
        assertEquals(200, quest.bonusXp());
        String target = quest.targets().iterator().next();
        if (target.startsWith("ore:")) target = "Ore_" + target.substring(4) + "_Stone";
        long before = xp();
        services.seasons().recordActivity(new Activity(UUID.randomUUID(), player, ActivityKind.MINE, target, quest.required(), 1, "quest", true, now));
        assertEquals(200, xp() - before);
    }

    @Test void theRankBonusIsOnTopOfTheLimitAndSmallAwardsAreNotLost() {
        int percent = SupporterRanks.xpBonusPercent(Set.of("founder"));
        assertTrue(percent > 0);
        services.store().transaction(tx -> { tx.save(RankService.NAMESPACE, player.toString(), 0, Map.of("founder", "test")); return null; });
        for (int ore = 0; ore < 600; ore++) record(ActivityKind.MINE, 1, 1);
        assertEquals(500 + 500 * percent / 100, xp());
    }

    @Test void deliveredActivityLeavesTheQueueAndNeverPaysTwice() {
        var sources = services.activitySources();
        var trap = new ActivitySourceService.Counted(player, ActivityKind.FISH_TRAP, "trap", 1, "trap:1", now);
        assertTrue(sources.verifiedCount(trap));
        assertFalse(sources.verifiedCount(trap));
        assertEquals(1, sources.drain(25));
        assertEquals(3, xp());
        assertTrue(services.store().transaction(tx -> tx.scan("activity_outbox")).isEmpty());
        assertFalse(sources.verifiedCount(new ActivitySourceService.Counted(player, ActivityKind.FISH_TRAP, "trap", 1, "trap:1", now.plusSeconds(60))));
        assertEquals(0, sources.drain(25));
        assertEquals(3, xp());
    }

    @Test void rowsDeliveredByAnOlderVersionAreCleared() {
        var sources = services.activitySources();
        sources.verifiedDeath(player, UUID.randomUUID(), UUID.randomUUID(), "Skeleton", 100);
        var row = services.store().transaction(tx -> tx.scan("activity_outbox").getFirst());
        sources.drain(25);
        services.store().transaction(tx -> { var old = new TreeMap<>(row.fields()); old.put("state", "DELIVERED"); tx.save("activity_outbox", row.key(), 0, old); return null; });
        assertEquals(0, sources.drain(25));
        assertTrue(services.store().transaction(tx -> tx.scan("activity_outbox")).isEmpty());
    }

    @Test void everyRewardCanBeClaimedAndIsKnown() {
        services.premium().creditLocalExample(player, 700, "local-playground:beta");
        var item = services.premium().listed().stream().filter(i -> PremiumService.seasonOf(i).isPresent()).findFirst().orElseThrow();
        assertEquals(700, item.price());
        services.premium().purchase(player, item.id(), item.revision(), item.price(), "beta-pass");
        record(ActivityKind.DISCOVER, 2_800, 1);
        var season = services.seasons().definitions().stream().filter(d -> d.id().equals(PASS)).findFirst().orElseThrow();
        assertEquals(20, season.rewards().size());
        var collections = services.collection().definitions().stream().map(CollectionService.Definition::id).toList();
        for (var reward : season.rewards()) {
            services.seasons().claimReward(player, PASS, reward.track(), reward.level(), reward.index());
            if (reward.contentId().matches("eternia:(title|pet)/.*")) assertTrue(collections.contains(reward.contentId()), reward.contentId());
        }
        for (String voucher : List.of(RankRewards.PRODUCTION_HEX, RankRewards.HOUSE_HEX))
            assertEquals(1, services.ownership().available(Owner.player(player), voucher), voucher);
        assertEquals(400, services.premium().balance(player).available(), "100 free Crowns and 300 paid");
    }
}
