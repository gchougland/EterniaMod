package com.hexvane.eterniamod.production;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductionRushHudTest {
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
