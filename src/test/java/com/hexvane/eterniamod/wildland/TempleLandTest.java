package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.housing.PlotRect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TempleLandTest {
    @Test void onlyTheEntrancesToTheForgottenTempleCount() {
        assertTrue(TempleLand.isTemple("Monuments.Unique.Temple.Portal.Grasslands.*"));
        assertTrue(TempleLand.isTemple("Monuments.Unique.Temple.Portal.Grasslands_Spawn.*"));
        assertTrue(TempleLand.isTemple("monuments.unique.temple.portal"));
        assertFalse(TempleLand.isTemple("Monuments.Unique.Temple.Portals"));
        assertFalse(TempleLand.isTemple("Dungeon.Outlander_Temple.Stage1.Base"));
    }

    @Test void aTempleJustOverTheEdgeOfASquareIsStillFound() {
        assertEquals(1, TempleLand.tiles(1, new PlotRect(200, 200, 32, 36)).size());
        assertEquals(4, TempleLand.tiles(1, new PlotRect(0, 0, 32, 36)).size(), "the squares on every side of the corner");
        assertEquals(2, TempleLand.tiles(1, new PlotRect(-100, -540, 32, 36)).size());
    }
}
