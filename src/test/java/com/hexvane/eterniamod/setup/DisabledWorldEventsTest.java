package com.hexvane.eterniamod.setup;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class DisabledWorldEventsTest {
    private final DisabledWorldEvents rule=new DisabledWorldEvents(Set.of("hub","housing")::contains);

    @Test void hubAndHousingNeverRunEvents() {
        assertFalse(rule.allowed("hub",true));
        assertFalse(rule.allowed("housing",true));
    }

    @Test void adventureWorldsFollowTheirSwitch() {
        assertTrue(rule.allowed("wilds",true));
        assertFalse(rule.allowed("wilds",false));
    }

    @Test void housingGameplayConfigClearsInheritedBreaches()throws Exception {
        String json=Files.readString(Path.of("src/main/resources/Server/GameplayConfigs/Eternia_Housing.json"));
        var plugin=com.google.gson.JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("Plugin");
        assertNotNull(plugin,"Eternia_Housing must replace the Default world events");
        assertEquals(0,plugin.getAsJsonObject("WorldEvents").size(),"An empty block clears every inherited event, as vanilla's instance configs do");
    }
}
