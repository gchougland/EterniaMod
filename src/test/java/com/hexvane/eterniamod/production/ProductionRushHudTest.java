package com.hexvane.eterniamod.production;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionRushHudTest {
    @Test void leavingAndReturningDuringRushStartsWithAnEmptyTracker() {
        var player = java.util.UUID.randomUUID();
        var view = ProductionHud.view(player);
        view.worked(new ProductionRuntime.Station(new ProductionStore.StationRow()), 10, 1000);
        view.slots = java.util.List.of(ProductionHud.Slot.fromFill("Mine Shaft", "Full", 1, true));
        ProductionHud.forget(player);
        var returned = ProductionHud.view(player);
        assertEquals(-1, returned.rushWidth(1100));
        assertEquals(0, returned.slots.size());
        ProductionHud.forget(player);
    }

    @Test void earlyStrokesGiveOneHintUntilTheStationIsReadyAndPreserveActiveBanners() {
        var view = new ProductionHud.View();
        assertTrue(view.showStrokeWait(1000, 1400));
        assertEquals(1400, view.bannerUntil);
        assertFalse(view.showStrokeWait(1100, 1400));
        assertFalse(view.showStrokeWait(1400, 1400));
        view.bannerTitle = "GOLDEN MOMENT";
        view.bannerUntil = 4500;
        assertFalse(view.showStrokeWait(1500, 2200));
        assertEquals("GOLDEN MOMENT", view.bannerTitle);
    }

    @Test void trackerSendsOnlyChangesVisibleAtItsDisplayWidth() {
        var view = new ProductionHud.View();
        view.slots = java.util.List.of(ProductionHud.Slot.fromFill("Mine Shaft", "50%", 0.5, false));
        var shown = view.display(false, false, -1);
        view.slots = java.util.List.of(ProductionHud.Slot.fromFill("Mine Shaft", "50%", 0.501, false));
        view.energy = 9;
        view.haulNote = "Collected ore";
        assertEquals(shown, view.display(false, false, -1));
        assertNotEquals(shown, view.display(true, false, -1));
        assertNotEquals(shown, view.display(false, true, -1));
        assertNotEquals(shown, view.display(false, false, 0));
        view.slots = java.util.List.of(ProductionHud.Slot.fromFill("Mine Shaft", "50%", 0.503, false));
        assertNotEquals(shown, view.display(false, false, -1));
        assertEquals(ProductionHud.BAR, ProductionHud.Slot.fromFill("Mine Shaft", "Golden moment", 0.01, true).width());
    }

    @Test void refreshFollowsLastWorkedStationUntilSixSecondsAfterLastHit() {
        var mine = new ProductionRuntime.Station(new ProductionStore.StationRow());
        var farm = new ProductionRuntime.Station(new ProductionStore.StationRow());
        var view = new ProductionHud.View();
        mine.progress().rush = 0.5;
        view.worked(mine, 20, 1000);
        assertEquals(116, view.rushWidth(1000));
        farm.progress().rush = 1;
        mine.progress().rush = 0.25;
        assertEquals(58, view.rushWidth(1500));
        view.worked(farm, 19, 2000);
        mine.progress().rush = 0;
        assertEquals(232, view.rushWidth(7999));
        assertEquals(-1, view.rushWidth(8000));
    }
}
