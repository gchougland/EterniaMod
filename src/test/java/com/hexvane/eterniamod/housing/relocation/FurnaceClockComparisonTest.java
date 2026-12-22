package com.hexvane.eterniamod.housing.relocation;

import static org.junit.jupiter.api.Assertions.*;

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


    private static BsonDocument ground(String name) {
        return BsonDocument.parse("{\"blocks\":[{\"x\":0,\"y\":0,\"z\":0,\"name\":\"" + name + "\"}]}");
    }

    @Test void grassTurningToDirtIsNotAChange() {
        assertTrue(NativeSnapshotStore.turnedSoilIgnored(ground("Soil_Grass_Full"), ground("Soil_Dirt")));
        assertTrue(NativeSnapshotStore.turnedSoilIgnored(ground("Soil_Dirt_Lush"), ground("Soil_Grass_Deep")));
        assertFalse(NativeSnapshotStore.turnedSoilIgnored(ground("Soil_Grass"), ground("Empty")));
        assertFalse(NativeSnapshotStore.turnedSoilIgnored(ground("Soil_Dirt"), ground("Rock_Stone")));
    }
}
