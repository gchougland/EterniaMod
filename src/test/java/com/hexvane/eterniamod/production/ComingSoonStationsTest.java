package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.domain.StarterContentService;
import java.util.List;
import org.junit.jupiter.api.Test;

class ComingSoonStationsTest {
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
