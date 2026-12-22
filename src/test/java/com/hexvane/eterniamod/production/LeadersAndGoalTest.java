package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Boards built from memory (each owner's best station) and the season goal's title. */
class LeadersAndGoalTest {
    private static ProductionStore.StationRow station(String owner, String profession, int level, double lifetime) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = UUID.randomUUID();
        row.owner = owner;
        row.world = "housing";
        row.placed = false;
        row.progress.profession = profession;
        row.progress.level = row.progress.peakLevel = level;
        row.progress.lifetime = lifetime;
        return row;
    }

    @Test void boardsRankEachOwnersBestStation() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var memory = new InMemoryStore();
        memory.transaction(tx -> { tx.save("account", a.toString(), 0, java.util.Map.of("name", "Ostra")); return null; });
        var store = new ProductionStore(memory);
        store.save(station(Owner.player(a).key(), "miner", 40, 500));
        store.save(station(Owner.player(a).key(), "miner", 20, 900));
        store.save(station(Owner.player(b).key(), "miner", 30, 700));
        store.save(station(Owner.player(b).key(), "fisher", 30, 50));
        // Owner rows name them; the runtime makes one for every station owner at load.
        for (UUID id : List.of(a, b)) { var o = new ProductionStore.OwnerRow(); o.key = Owner.player(id).key(); store.save(o); }
        try (var runtime = new ProductionRuntime(null, store, null)) {
            var miners = runtime.standings().get("miner");
            assertEquals(2, miners.size(), "one line per owner");
            assertEquals("Ostra", miners.get(0).name());
            assertEquals(900, miners.get(0).goods(), 1e-9, "the best station, not the sum");
            assertEquals(20, miners.get(0).level());
            assertEquals(700, miners.get(1).goods(), 1e-9);
            assertEquals(1, runtime.standings().get("fisher").size());
            assertTrue(runtime.standings().get("farmer").isEmpty());
        }
    }

    @Test void theViewerAlwaysSeesTheirOwnLine() {
        var board = new ArrayList<ProductionRuntime.Standing>();
        for (int i = 0; i < 12; i++) board.add(new ProductionRuntime.Standing("PLAYER:" + i, "P" + i, "Mine", "Ore_Copper", 10, 0, 1000 - i));
        board.set(3, new ProductionRuntime.Standing("PLAYER:3", "P3", "Mine", "Ore_Copper", 10, 0, 998)); // ties with place 3
        var top = BoardLines.lines(board, "PLAYER:nobody");
        assertEquals(BoardLines.SHOWN, top.size());
        assertEquals(3, top.get(3).place(), "tied scores share a place");
        var far = BoardLines.lines(board, "PLAYER:10");
        assertEquals(BoardLines.SHOWN, far.size());
        assertTrue(far.getLast().you());
        assertEquals(11, far.getLast().place());
        var near = BoardLines.lines(board, "PLAYER:2");
        assertTrue(near.get(2).you());
        assertEquals(BoardLines.SHOWN, near.size());
        assertTrue(BoardLines.lines(List.of(), "PLAYER:x").isEmpty());
    }

    @Test void boardsSurviveStationsPastTheLastGoodAndNameOwnersOnFirstBoot() throws Exception {
        UUID a = UUID.randomUUID();
        var memory = new InMemoryStore();
        memory.transaction(tx -> {
            tx.save("account", a.toString(), 0, java.util.Map.of("name", "Ostra"));
            tx.save("guild", "g1", 0, java.util.Map.of("name", "Builders"));
            return null;
        });
        var store = new ProductionStore(memory);
        store.save(station(Owner.player(a).key(), "miner", 250, 5));
        store.save(station("GUILD:g1", "miner", 30, 9));
        // No owner rows saved yet, as on the first boot of this build.
        try (var runtime = new ProductionRuntime(null, store, null)) {
            var miners = runtime.standings().get("miner");
            assertEquals(List.of("Builders", "Ostra"), miners.stream().map(ProductionRuntime.Standing::name).toList());
            assertEquals(250, miners.get(1).level());
        }
    }

    @Test void theTitleIsGrantedOnceAndAgainNextSeason() throws Exception {
        UUID player = UUID.randomUUID();
        var memory = new InMemoryStore();
        var services = new com.hexvane.eterniamod.domain.EterniaServices(memory);
        var store = new ProductionStore(services.store());
        store.save(station(Owner.player(player).key(), "miner", 100, 10));
        List<RuntimeException> failures = new ArrayList<>();
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertEquals(List.of(player), runtime.giveSeasonTitles(services.ownership(), (who, failure) -> failures.add(failure)));
            assertTrue(services.ownership().owns(Owner.player(player), ProductionRuntime.GOAL_TITLE));
            assertTrue(runtime.giveSeasonTitles(services.ownership(), (who, failure) -> failures.add(failure)).isEmpty(), "once a season");
        }
        // Next season the same player reaches it again: already owned, given again without a failure.
        memory.transaction(tx -> tx.save("production_season", "current", 0, java.util.Map.of("season", "2")));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertEquals(2, runtime.season);
            assertEquals(List.of(player), runtime.giveSeasonTitles(services.ownership(), (who, failure) -> failures.add(failure)));
            assertTrue(runtime.giveSeasonTitles(services.ownership(), (who, failure) -> failures.add(failure)).isEmpty());
        }
        assertEquals(List.of(), failures);
        assertTrue(services.ownership().owns(Owner.player(player), ProductionRuntime.GOAL_TITLE));
    }

    @Test void theSeasonGoalIsGivenOncePerSeason() throws Exception {
        UUID close = UUID.randomUUID(), reached = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(station(Owner.player(close).key(), "miner", 99, 10));
        var rebuilt = station(Owner.player(reached).key(), "farmer", 3, 10);
        rebuilt.progress.peakLevel = 104; // rebuilt for Renown after passing the goal, before seasonPeak was kept
        store.save(rebuilt);
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertEquals(List.of(reached), runtime.goalReached(), "the season's highest level counts, not today's");
            assertEquals(104, runtime.seasonBest(reached));
            runtime.goalGiven(reached);
            assertTrue(runtime.goalReached().isEmpty());
            assertFalse(runtime.goalReached().contains(close));
        }
    }
}
