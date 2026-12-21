package com.hexvane.eterniamod.town;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.town.TownRoadNetwork.PortalTown;
import java.util.List;
import org.junit.jupiter.api.Test;

class FirstPortalTownTest {
    private static PortalTown town(String name, long created) { return new PortalTown("lands", name, 0, 64, 0, 0, 0, null, created); }

    @Test void theOldestTownIsFirstWhateverItsName() {
        assertEquals("Willow Rest", TownRoadNetwork.first(List.of(town("Ashford", 30), town("Portal town 2", 20), town("Willow Rest", 10))).orElseThrow().name());
        assertTrue(TownRoadNetwork.first(List.of()).isEmpty());
    }
}
