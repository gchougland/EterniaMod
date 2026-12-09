package com.hexvane.eterniamod.housing;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.hexvane.eterniamod.housing.NativeHousingChecks.*;
import static com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y;
import static com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MAX_Y;

class NativeHousingChecksTest {
    @Test void checksEveryCellThatPlacementChanges() {
        assertFalse(writesCell(false,0,0,0));
        assertTrue(writesCell(true,0,0,0));
        assertTrue(writesCell(false,0,0,1));
        assertTrue(writesCell(false,0,1,0));
        assertTrue(writesCell(false,1,0,0));
    }
    @Test void distinguishesWorldBoundsFromPlotCeiling() {
        assertNull(heightProblem(MIN_Y,50));
        assertNull(heightProblem(50,50));
        assertEquals("buildingTooHigh",heightProblem(51,50));
        assertEquals("outsideBuildHeight",heightProblem(MIN_Y-1,50));
        assertNull(heightProblem(MAX_Y-1,Integer.MAX_VALUE));
        assertEquals("outsideBuildHeight",heightProblem(MAX_Y,Integer.MAX_VALUE));
    }
}
