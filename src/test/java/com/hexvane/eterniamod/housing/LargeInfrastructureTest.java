package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.GsonBuilder;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotShape;
import com.hexvane.eterniamod.housing.HousingInfrastructure.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Many town roads make a setup file of many megabytes; it must still load, save and shrink. */
class LargeInfrastructureTest {
    @TempDir Path temp;

    private static WorldPlan plan(int areas) {
        var map = new TreeMap<String, Area>();
        String road = "";
        for (int i = 0; i < areas; i++) {
            if (i % 60 == 0) road = UUID.nameUUIDFromBytes(("road" + i / 60).getBytes()).toString().replace("-", "");
            map.put("spline-" + road + "-" + i % 60, new Area(AreaKind.ROAD, new PlotRect(-6000 + i % 400 * 30, -6000 + i / 400 * 30, 5, 1)));
        }
        return new WorldPlan("housing", List.of(), List.of(), new Point(0, 1, 0), true, Map.of(), "", PlotShape.HEX, HexLattice.DEFAULT).withAreas(map);
    }

    @Test void anOldFilePastTheFormerLimitLoadsSavesAndShrinks() throws Exception {
        Path file = temp.resolve("housing-infrastructure.json");
        var old = plan(45_000);
        Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(new FileData(1, Map.of("lands", old), 7)));
        long before = Files.size(file);
        assertTrue(before > 8_388_608, "fixture is " + before);
        var infrastructure = new HousingInfrastructure(file, w -> List.of());
        infrastructure.load();
        assertEquals(old, infrastructure.world("lands").orElseThrow());
        for (int areas : new int[] {45_060, 100_000}) { // the second is past the former cap of 50,000 areas
            var next = plan(areas);
            infrastructure.saveWorld(infrastructure.snapshot().revision(), "lands", next);
            if (areas == 45_060) assertTrue(Files.size(file) < before * 2 / 3);
        }
        var again = new HousingInfrastructure(file, w -> List.of());
        again.load();
        assertEquals(100_000, again.world("lands").orElseThrow().areas().size());
    }
}
