package com.hexvane.eterniamod.runtime;

import com.google.gson.JsonParser;
import com.hexvane.eterniamod.domain.SeasonService.ActivityKind;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActivityCoinConfigurationTest {
    @Test void coinTargetsAreKeptApartFromXp(){
        var coins=GameplayAdapters.parseCoinRewards(JsonParser.parseString("{\"KILL\":{\"Skeleton\":2,\"Goblin\":1},\"MINE\":{\"Ore_Iron_Stone\":3}}").getAsJsonObject());
        assertEquals(Map.of(ActivityKind.KILL,Set.of("Skeleton","Goblin"),ActivityKind.MINE,Set.of("Ore_Iron_Stone")),GameplayAdapters.coinTargets(coins));
        assertTrue(GameplayAdapters.coinTargets(GameplayAdapters.parseCoinRewards(JsonParser.parseString("{}").getAsJsonObject())).isEmpty());
    }
    @Test void fractionalNegativeStringAndUnsupportedKindAreRejected(){
        for(String json:new String[]{"{\"KILL\":{\"Skeleton\":1.5}}","{\"MINE\":{\"Ore\":-1}}","{\"HARVEST\":{\"Crop\":\"3\"}}","{\"ACQUIRE\":{\"Item\":1}}","{\"KILL\":{\"Skeleton\":100001}}"})
            assertThrows(RuntimeException.class,()->GameplayAdapters.parseCoinRewards(JsonParser.parseString(json).getAsJsonObject()));
    }
}
