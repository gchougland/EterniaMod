package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.domain.StarterContentService;
import java.util.List;
import org.junit.jupiter.api.Test;

class ComingSoonStationsTest {
    /** Every list of owned things a player opens must leave them out; the Collection once forgot to. */
    @Test void theHomeListAndTheCollectionBothLeaveThemOut() throws Exception {
        String page = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/hexvane/eterniamod/socialui/EterniaServicesPage.java"));
        assertEquals(page.split("CollectionInventory\\.summarize\\(", -1).length, page.split("Professions\\.comingSoonProp\\(", -1).length);
    }

    @Test void everyOfferedStationHasItsOwnPicture() {
        for (var station : new Professions(getClass().getClassLoader()).offered())
            assertTrue(com.hexvane.eterniamod.ui.ContentImages.path("eternia:prop/station_" + station.id(), false).endsWith("station_" + station.id() + "/icon.png"), station.id());
    }

    @Test void thePondAndTheLumberYardAreHiddenUntilTheyAreReady() {
        assertFalse(Professions.offered("fisher"));
        assertFalse(Professions.offered("lumberjack"));
        assertTrue(Professions.offered("miner"));
        assertTrue(Professions.offered("farmer"));
        assertTrue(Professions.comingSoonProp("eternia:prop/station_fisher"));
        assertTrue(Professions.comingSoonProp("station_lumberjack"));
        assertFalse(Professions.comingSoonProp("eternia:prop/station_miner"));
        assertFalse(Professions.comingSoonProp("eternia:prop/lumberjack_bed"));
        assertEquals(List.of("miner", "farmer"), ProductionStore.SHOWN_PROFESSIONS);
        var loaded = new Professions(getClass().getClassLoader());
        assertNotNull(loaded.get("fisher"), "still loaded so saved stations keep working");
        assertEquals(List.of("miner", "farmer"), loaded.offered().stream().map(Profession::id).toList());
        assertTrue(StarterContentService.DEFAULTS.stream().noneMatch(Professions::comingSoonProp));
    }
}
