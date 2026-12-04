package com.hexvane.eterniamod.placement;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.hexvane.eterniamod.EterniaModConstants;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.prop.PropDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CropPlotPlacementTest {
    @Test void carryingEvenWidthFurnitureKeepsTheAimedColumnWhenCrossingHexBorders() {
        var lattice = HexLattice.DEFAULT;
        for (int x = -50; x <= 50; x++) {
            var aim = new Vector3i(x, 82, -7);
            for (int width : List.of(6, 7)) {
                var initial = new PlotRect(x - 4, -9, width, 4);
                var anchor = PropCarry.centerOnAim(aim, initial);
                var moved = new PlotRect(initial.x() + anchor.x - aim.x, initial.z() + anchor.z - aim.z, width, 4);
                assertEquals(aim.x, moved.centerX());
                assertEquals(aim.z, moved.centerZ());
                assertEquals(aim.y, anchor.y);
                assertEquals(lattice.cellAt(aim.x, aim.z), HexPlacement.standingCell(lattice, moved));
            }
        }
    }

    @Test void cropSoilFitsAtGroundLevelOnTheAimedPlotInEveryRotation() throws Exception {
        var assets = Path.of("src/main/resources/Server");
        var def = new Gson().fromJson(Files.readString(assets.resolve("EterniaMod/Props/station_farmer.json")), PropDefinition.class);
        assertTrue(HexPlacement.isGenerator(def));
        var prefab = JsonParser.parseString(Files.readString(assets.resolve("Prefabs").resolve(def.getPrefabPath()))).getAsJsonObject();
        var blocks = prefab.getAsJsonArray("blocks");
        var lattice = HexLattice.DEFAULT;
        var owner = UUID.randomUUID();
        var cottage = plot(owner, List.of(new HexCoord(-1, 0)));
        var production = new HexCoord(0, -1);
        var aimed = plot(owner, List.of(HexCoord.ORIGIN, production));
        int ground = 85;
        var sign = new Vector3i((int)lattice.centerX(production), ground + 1 + EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR, (int)lattice.centerZ(production));
        var session = new PropPlacementSession(null, cottage.getPlotId(), sign, 0, def.getId());
        var other = plot(UUID.randomUUID(), List.of(production));
        session.targetStationPlot(cottage, other);
        assertEquals(cottage.getPlotId(), session.getPlotId());
        session.targetStationPlot(cottage, aimed);
        assertEquals(cottage.getPlotId(), session.carryPlotId(), "Moving the preview must not move the player's carry boundary");
        assertEquals(aimed.getPlotId(), session.getPlotId());
        for (int turn = 0; turn < 4; turn++) {
            var yaw = session.getPrefabYaw();
            var origin = def.resolvePrefabAnchorWorld(session.getAnchor(), yaw);
            var rotation = com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(yaw);
            int soil = 0;
            for (var entry : blocks) {
                var b = entry.getAsJsonObject();
                var offset = new Vector3i(b.get("x").getAsInt(), b.get("y").getAsInt(), b.get("z").getAsInt());
                rotation.rotate(offset);
                var pos = offset.add(origin);
                assertTrue(aimed.containsColumn(pos.x, pos.z));
                if (b.get("name").getAsString().equals("Eternia_Station_Soil")) {
                    assertEquals(ground, pos.y);
                    soil++;
                }
            }
            assertTrue(soil > 0);
            var footprint = new PlotRect(origin.x-3,origin.z-3,7,7);
            assertNull(HexPlacement.prop(aimed.getCells(), footprint, production, true, Map.of(), HexPlotSettings.DEFAULTS));
            assertEquals(HexPlacement.OUTSIDE, HexPlacement.prop(cottage.getCells(), footprint, production, true, Map.of(), HexPlotSettings.DEFAULTS));
            session.rotateClockwise90();
        }
        assertTrue(session.beginPlacement());
        session.targetStationPlot(aimed,cottage);
        assertEquals(aimed.getPlotId(),session.getPlotId());
    }

    private static HubPlotRecord plot(UUID owner, List<HexCoord> cells) {
        var footprint = HubPlotFootprint.forCells(PlotCells.of(HexLattice.DEFAULT,cells),85);
        return new HubPlotRecord(UUID.randomUUID(),"housing",footprint,owner);
    }
}
