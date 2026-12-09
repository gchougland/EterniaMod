package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import org.junit.jupiter.api.Test;

class HousingBiomesTest {
    private static final HexLattice LATTICE = HexLattice.DEFAULT.withOrigin(-300, 1000);

    @Test
    void riverWorldSamplesOnlyTheCentre() {
        var cell = new HexCoord(3, -2);
        var points = HousingBiomes.samplePoints(LATTICE, cell, false);
        assertEquals(1, points.size());
        assertEquals((int) Math.floor(LATTICE.centerX(cell)), points.get(0)[0]);
        assertEquals((int) Math.floor(LATTICE.centerZ(cell)), points.get(0)[1]);
    }

    @Test
    void landsSampleJustInsideEveryCorner() {
        for (var cell : new HexCoord[] {new HexCoord(0, 0), new HexCoord(5, 1), new HexCoord(-4, -3)}) {
            var points = HousingBiomes.samplePoints(LATTICE, cell, true);
            assertEquals(7, points.size());
            for (var point : points) {
                assertEquals(cell, LATTICE.cellAt(point[0], point[1]), "a sample left the hex at " + point[0] + "," + point[1]);
            }
            double[][] corners = LATTICE.corners(cell);
            for (int i = 0; i < corners.length; i++) {
                var point = points.get(i + 1);
                double reach = Math.hypot(point[0] - corners[i][0], point[1] - corners[i][1]);
                assertTrue(reach <= 4, "corner sample " + i + " is " + reach + " blocks from its corner");
            }
        }
    }

    @Test
    void landsAllowOnlyTheirPlains() {
        var lands = HousingBiomes.Kind.LANDS.claimable;
        assertTrue(lands.contains("Env_Eternia_Housing_Plains"));
        for (var wild : new String[] {"Env_Eternia_Housing_Peaks", "Env_Eternia_Housing_Coast", "Env_Zone1_Plains"})
            assertFalse(lands.contains(wild), wild);
        assertTrue(HousingBiomes.Kind.RIVER.claimable.contains("Env_Zone1_Plains"));
        assertFalse(HousingBiomes.Kind.RIVER.claimable.contains("Env_Eternia_Housing_Plains"));
    }
}
