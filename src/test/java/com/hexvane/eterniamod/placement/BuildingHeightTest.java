package com.hexvane.eterniamod.placement;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.hexvane.eterniamod.building.BuildingDefinition;
import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BuildingHeightTest {
    @Test void ceilingUsesShapedGroundThenFallsBackToSavedClaimElevation() {
        var plot = new HubPlotRecord(UUID.randomUUID(), "housing", HubPlotFootprint.forCreate(0, 32, 0, 32, 90), null);
        assertEquals(139, plot.buildingCeilingY());
        plot.setTerrainLevel(72);
        assertEquals(121, plot.snapshot().buildingCeilingY());
        plot.setTerrainLevel(null);
        plot.setFootprint(new HubPlotFootprint(0, 20, 0, 32, 100, 32));
        assertEquals(109, plot.buildingCeilingY());
    }

    @Test void everyBundledHouseFitsAtNormalGroundElevation() throws Exception {
        var server = Path.of("src/main/resources/Server");
        var plot = new HubPlotRecord(UUID.randomUUID(), "housing", HubPlotFootprint.forCreate(0, 32, 0, 32, 90), null);
        try (var catalog = Files.newDirectoryStream(server.resolve("EterniaMod/Buildings"), "*.json")) {
            for (var file : catalog) {
                var house = new Gson().fromJson(Files.readString(file), BuildingDefinition.class);
                var prefab = JsonParser.parseString(Files.readString(server.resolve("Prefabs").resolve(house.getPrefabPath()))).getAsJsonObject();
                int anchor = 91 + house.getPlotAnchorOffset()[1];
                for (var block : prefab.getAsJsonArray("blocks"))
                    assertTrue(anchor + block.getAsJsonObject().get("y").getAsInt() <= plot.buildingCeilingY(), house.getId());
            }
        }
    }
}
