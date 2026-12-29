package com.hexvane.eterniamod.hub;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.hexvane.eterniamod.placement.PlotHouses;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import java.util.List;
import java.util.UUID;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;

class HubPlotHousesTest {
    private static final Gson GSON = new Gson();

    private static HubPlotRecord plot() {
        return new HubPlotRecord(new UUID(1, 1), "hub", HubPlotFootprint.forCreate(0, 99, 0, 99, 100), new UUID(2, 2));
    }

    private static HubPlotBuilding house(int id, int x) {
        return new HubPlotBuilding(new UUID(9, id), "log_cabin", new Vector3i(x, 101, 10), Rotation.Ninety);
    }

    @Test void aSavedPlotWithOneHouseStillLoads() {
        var old = GSON.fromJson("{\"plotId\":\"" + new UUID(1, 1) + "\",\"building\":{\"buildingId\":\"log_cabin\",\"anchorX\":20,\"anchorY\":101,\"anchorZ\":20,\"rotationYaw\":\"None\"}}", HubPlotRecord.class);
        assertEquals(1, old.getBuildings().size());
        assertNull(old.getBuilding().getInstanceId());
        old.putBuilding(house(2, 60));
        assertSame(old.getBuildings().get(1), old.building(new UUID(9, 2)));
        assertSame(old.getBuilding(), old.building(new UUID(9, 1)), "the older house is the only one without its own record");
    }

    @Test void everyHouseSurvivesSaving() {
        var plot = plot();
        for (int i = 1; i <= 3; i++) plot.putBuilding(house(i, i * 25));
        var back = GSON.fromJson(GSON.toJson(plot), HubPlotRecord.class);
        assertEquals(List.of(25, 50, 75), back.getBuildings().stream().map(HubPlotBuilding::getAnchorX).toList());
        assertEquals(new UUID(9, 3), back.getBuildings().get(2).getInstanceId());
        assertEquals(Rotation.Ninety, back.getBuildings().get(2).resolveRotationYaw());
    }

    @Test void takingTheFirstHouseAwayLeavesTheOthers() {
        var plot = plot();
        for (int i = 1; i <= 3; i++) plot.putBuilding(house(i, i * 25));
        var before = plot.snapshot();
        assertTrue(plot.removeBuilding(plot.building(new UUID(9, 1))));
        assertEquals(new UUID(9, 2), plot.getBuilding().getInstanceId());
        assertNull(plot.building(new UUID(9, 1)));
        assertFalse(plot.removeBuilding(null));
        assertTrue(plot.removeBuilding(plot.building(new UUID(9, 3))));
        assertTrue(plot.removeBuilding(plot.building(new UUID(9, 2))));
        assertFalse(plot.hasBuilding());
        assertEquals(3, before.getBuildings().size(), "a snapshot keeps its own list");
    }

    @Test void finishingTheSamePlacementTwiceAddsOneHouse() {
        var plot = plot();
        plot.putBuilding(house(1, 25));
        plot.putBuilding(house(2, 50));
        plot.putBuilding(house(2, 50));
        assertEquals(2, plot.getBuildings().size());
    }

    @Test void housesNeverShareGroundButDecorationsOnlyMindTheirOwnSpace() {
        var house = new HubPlotFootprint(0, 100, 0, 9, 115, 9);
        var above = new HubPlotFootprint(9, 130, 9, 12, 140, 12);
        assertEquals(PlotHouses.HOUSE, PlotHouses.reason(List.of(new PlotHouses.Taken(house, PlotHouses.HOUSE, true)), above));
        assertNull(PlotHouses.reason(List.of(new PlotHouses.Taken(house, PlotHouses.DECORATION, false)), above));
        assertNull(PlotHouses.reason(List.of(new PlotHouses.Taken(house, PlotHouses.HOUSE, true)), new HubPlotFootprint(10, 100, 0, 19, 110, 9)), "side by side is fine");
    }
}
