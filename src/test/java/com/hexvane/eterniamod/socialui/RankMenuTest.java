package com.hexvane.eterniamod.socialui;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RankMenuTest {
    private static final String REWARDS = """
        {"Ranks":{
          "wanderer":[{"slot":"pet","content":"eternia:pet/moss_hedgehog","kind":"QUANTITY"},{"slot":"title1","content":"","kind":"UNLOCK"},{"slot":"house","content":"","kind":"UNLOCK"}],
          "starborn":[{"slot":"voucher_plot","content":"eternia:voucher/plot","kind":"QUANTITY","quantity":2},{"slot":"title1","content":"","kind":"UNLOCK"},{"slot":"prop1","content":"","kind":"QUANTITY"}],
          "eternal":[{"slot":"pet","content":"eternia:pet/aether_drakeling","kind":"QUANTITY","whileActive":true},{"slot":"guild","content":"eternia:voucher/guild_plot","kind":"QUANTITY","keepAfter":3}]
        }}""";

    @Test void aLadderRankListsItsOwnRewardsThenTheRanksBelow() {
        var rewards = RankRewards.parse(new java.io.StringReader(REWARDS));
        var entries = RankMenu.entries("starborn", rewards, Map.of(), id -> id);
        assertEquals(List.of("eternia:title/rank_starborn", "eternia:voucher/plot", "eternia:title/rank_wanderer", "eternia:pet/moss_hedgehog"),
            entries.stream().map(RankMenu.Entry::contentId).toList());
        assertEquals("Settler", entries.getFirst().name());
        assertEquals("+2 housing plots", entries.get(1).name());
        assertFalse(entries.get(1).detail().contains("From"));
        assertTrue(entries.getLast().detail().endsWith("From Wanderer"));
        assertEquals("2 titles, 1 decoration and 1 house", RankMenu.coming("starborn", rewards));
        assertEquals("", RankMenu.coming("eternal", rewards));
        assertTrue(RankMenu.summary("starborn", rewards, true).startsWith("You have this rank. It includes everything from Wanderer. 10% more"));
    }

    @Test void subscriptionRewardsSayHowLongTheyLast() {
        var entries = RankMenu.entries("eternal", RankRewards.parse(new java.io.StringReader(REWARDS)), Map.of(), id -> id);
        assertTrue(entries.get(0).detail().endsWith("While you are subscribed"));
        assertTrue(entries.get(1).detail().endsWith("While you are subscribed"));
        assertTrue(entries.get(2).detail().endsWith("Yours to keep after 3 months"));
    }

    @Test void everyShippedRewardHasAPictureAndANameAndEveryModelCanBeOpened(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        var catalog = new HashMap<String, CollectionService.Definition>();
        services.collection().definitions().forEach(d -> catalog.put(d.id(), d));
        var rewards = services.ranks().rewards();
        for (String rank : RankMenu.ORDER) {
            var entries = RankMenu.entries(rank, rewards, catalog, id -> id);
            assertTrue(entries.size() > 1, rank);
            for (var entry : entries) {
                assertFalse(entry.name().isBlank());
                assertNotEquals("EterniaMod/Icons/collection.png", com.hexvane.eterniamod.ui.ContentImages.path(entry.contentId(), false), entry.contentId());
                assertFalse(entry.detail().startsWith("Reward"), entry.contentId());
                if (entry.look().isEmpty()) continue;
                var look = RankMenu.parse(entry.look());
                assertEquals(entry.contentId(), look.contentId());
                assertEquals(!entry.contentId().startsWith("eternia:house/"), look.kind() != null);
            }
        }
        var founder = RankMenu.entries("founder", rewards, catalog, id -> id).stream().filter(e -> !e.look().isEmpty()).map(RankMenu.Entry::contentId).toList();
        assertTrue(founder.containsAll(List.of("eternia:wearable/founders_cape", "eternia:wearable/founders_crown", "eternia:mount/fafnir",
            "eternia:pet/corn_buddy_crowned", "eternia:house/founders_house")), founder.toString());
    }
}
