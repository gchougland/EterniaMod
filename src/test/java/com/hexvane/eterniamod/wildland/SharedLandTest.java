package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.housing.PlotRect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SharedLandTest {
    @Test void onlyTheEntrancesToTheForgottenTempleCount() {
        assertTrue(SharedLand.isTemple("Monuments.Unique.Temple.Portal.Grasslands.*"));
        assertTrue(SharedLand.isTemple("Monuments.Unique.Temple.Portal.Grasslands_Spawn.*"));
        assertTrue(SharedLand.isTemple("monuments.unique.temple.portal"));
        assertFalse(SharedLand.isTemple("Monuments.Unique.Temple.Portals"));
        assertFalse(SharedLand.isTemple("Dungeon.Outlander_Temple.Stage1.Base"));
    }

    @Test void onlyTheSnowyLandsMinesBelongToOutlanders() {
        assertTrue(OutlanderMines.isMine("Env_Zone3_Mineshafts"));
        assertFalse(OutlanderMines.isMine("Env_Zone1_Mineshafts"));
        assertFalse(OutlanderMines.isMine("Mineshaft_Drift"));
    }

    @Test void landReachingInFromTheNextSquareIsStillFound() {
        var hex = new PlotRect(255, 255, 2, 2);
        assertEquals(1, SharedLand.tiles(1, hex).size(), "nothing reaches the middle of a square from outside it");
        assertEquals(4, SharedLand.tiles(1, new PlotRect(0, 0, 32, 36)).size(), "the squares on every side of the corner");
        assertEquals(4, SharedLand.tiles(1, new PlotRect(200, 200, 32, 36)).size(), "a mine 250 blocks away may tunnel this far");
        assertEquals(2, SharedLand.tiles(1, new PlotRect(-256, -100, 2, 36)).size());
    }
}
