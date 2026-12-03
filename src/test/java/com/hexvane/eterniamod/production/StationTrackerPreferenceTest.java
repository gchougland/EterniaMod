package com.hexvane.eterniamod.production;

import com.hypixel.hytale.codec.ExtraInfo;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.hexvane.eterniamod.production.StationTrackerPreference.Mode.*;

class StationTrackerPreferenceTest {
    @Test void cyclesAndFiltersIndividualStations() {
        assertEquals(FULL, ALWAYS.next());
        assertEquals(OFF, FULL.next());
        assertEquals(ALWAYS, OFF.next());
        assertTrue(ALWAYS.shows(false));
        assertTrue(ALWAYS.shows(true));
        assertFalse(FULL.shows(false));
        assertTrue(FULL.shows(true));
        assertFalse(OFF.shows(false));
        assertFalse(OFF.shows(true));
    }

    @Test void savedPlayerPreferenceSurvivesSerializationAndClone() {
        var codec = StationTrackerPreference.CODEC;
        for (var mode : StationTrackerPreference.Mode.values()) {
            var data = new BsonDocument("Mode", new BsonString(mode.name()));
            var loaded = codec.decode(data, new ExtraInfo());
            assertEquals(data.get("Mode"), codec.encode(loaded.clone(), new ExtraInfo()).get("Mode"));
        }
    }
}
