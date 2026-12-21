package com.hexvane.eterniamod.town;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Facts are the middle, highest and lowest ground, then the water's top or -1. */
class PlatformFloorTest {
    @Test void dryLandIsLevelledAtItsMiddleHeight() { assertEquals(120, TownRoadNetwork.floorFor(new int[] {120, 130, 112, -1})); }

    @Test void overWaterThePlatformSitsAtTheSurface() {
        assertEquals(114, TownRoadNetwork.floorFor(new int[] {90, 116, 80, 114}));
        assertEquals(125, TownRoadNetwork.floorFor(new int[] {125, 130, 110, 114}));
    }

    @Test void steepOrVeryDeepLandIsRefused() {
        assertThrows(IllegalStateException.class, () -> TownRoadNetwork.floorFor(new int[] {120, 145, 118, -1}));
        assertThrows(IllegalStateException.class, () -> TownRoadNetwork.floorFor(new int[] {50, 60, 40, 114}));
    }

    @Test void namesAreTidiedAndChecked() {
        assertEquals("North Gate", TownRoadNetwork.cleanName("  North   Gate "));
        assertThrows(IllegalArgumentException.class, () -> TownRoadNetwork.cleanName(" "));
        assertThrows(IllegalArgumentException.class, () -> TownRoadNetwork.cleanName("<b>"));
    }
}
