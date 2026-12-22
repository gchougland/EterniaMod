package com.hexvane.eterniamod.housing.relocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;

/** A campfire saves the time it last ticked. That alone must not stop a house or plot from being packed. */
class FurnaceClockComparisonTest {
    private static BsonDocument campfire(String clock, double fuel) {
        return NativeSnapshotStore.GroundCapture.withoutClock(BsonDocument.parse("{\"Components\":{\"ProcessingBenchBlock\":{\"FuelTime\":" + fuel
            + ",\"LastTickGameTime\":\"" + clock + "\"}}}"));
    }

    @Test void onlyTheClockIsIgnored() {
        assertEquals(campfire("0001-01-01T05:33:53Z", 0), campfire("0001-01-01T05:33:55Z", 0));
        assertNotEquals(campfire("0001-01-01T05:33:53Z", 0), campfire("0001-01-01T05:33:53Z", 4));
    }

    @Test void otherBlocksAreLeftAlone() {
        var chest = "{\"Components\":{\"Container\":{\"Capacity\":18}}}";
        assertEquals(BsonDocument.parse(chest), NativeSnapshotStore.GroundCapture.withoutClock(BsonDocument.parse(chest)));
    }
}
