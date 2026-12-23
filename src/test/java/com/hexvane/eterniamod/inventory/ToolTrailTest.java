package com.hexvane.eterniamod.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ToolTrailTest {
    @Test void onlyToolsThatWentAwayAreReported() {
        assertEquals(Map.of("Pickaxe", 1), ToolTrail.missing(Map.of("Pickaxe", 1, "Hatchet", 2), Map.of("Hatchet", 2, "Sword", 1)));
        assertEquals(Map.of("Hatchet", 1), ToolTrail.missing(Map.of("Hatchet", 2), Map.of("Hatchet", 1)));
        assertEquals(Map.of(), ToolTrail.missing(Map.of("Hatchet", 1), Map.of("Hatchet", 1, "Pickaxe", 1)));
    }
}
