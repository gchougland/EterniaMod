package com.hexvane.eterniamod.stats;

import com.google.gson.Gson;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TownEconomyBoardsTest {
    @TempDir Path worlds;
    final Clock clock = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);
    final Gson json = new Gson();

    void town(String world, int gold, int goods) throws Exception {
        Path dir = Files.createDirectories(worlds.resolve(world));
        var warehouse = Map.of("generalData", "{ignored}", "outputData", json.toJson(Map.of("Items",
            Map.of("0", Map.of("Id", "Wood", "Quantity", goods), "1", Map.of("Id", "Chair")))));
        var town = Map.of("townId", UUID.nameUUIDFromBytes(world.getBytes()).toString(), "displayName", "Harbor",
            "treasuryGoldCoinCount", gold, "warehouse", warehouse, "plotProductionByPlotId", Map.of("workplace", 9000));
        Files.writeString(dir.resolve("towns.json"), json.toJson(Map.of("towns", List.of(town))));
    }

    @Test void rankingIncludesOnlySavedTreasuryAndOutputAndRereadsWithdrawals() throws Exception {
        town("west", 100, 21);
        town("east", 100, 31);
        town("south", 50, 11);
        town("empty", 0, 0);
        var first = TownEconomyBoards.read(worlds, clock);
        assertEquals(List.of("1.  Harbor (east)     100", "1.  Harbor (west)     100",
            "3.  Harbor (south)     50", "Town saves checked 2026/12/04 12:00 UTC"), first.get(TownEconomyBoards.TREASURY));
        assertEquals("1.  Harbor (east)     32", first.get(TownEconomyBoards.GOODS).getFirst());
        town("east", 100, 21);
        var next = TownEconomyBoards.read(worlds, clock);
        assertEquals("1.  Harbor (east)     22", next.get(TownEconomyBoards.GOODS).getFirst());
        assertEquals("1.  Harbor (west)     22", next.get(TownEconomyBoards.GOODS).get(1));
        assertEquals(first.get(TownEconomyBoards.TREASURY), next.get(TownEconomyBoards.TREASURY));
    }

    @Test void onlyTenPositiveTownsAppearEvenAtACutoffTie() throws Exception {
        for (int i = 0; i < 12; i++) town("world" + i, 10, i);
        var lines = TownEconomyBoards.read(worlds, clock).get(TownEconomyBoards.TREASURY);
        assertEquals(11, lines.size());
        assertTrue(lines.subList(0, 10).stream().allMatch(line -> line.startsWith("1. ")));
    }
}
