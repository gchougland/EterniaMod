package com.hexvane.eterniamod.portals;

import com.google.gson.JsonParser;
import com.hexvane.eterniamod.domain.PortalService.*;
import com.hexvane.eterniamod.portals.PortalScreen.*;
import com.hexvane.eterniamod.worldborder.WorldBorders;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PortalScreenTest {
    private static List<String> names(State s) { return PortalScreen.results(s).stream().map(v -> v.portal().name()).toList(); }
    private final State travel = PortalScenes.state(Tab.TRAVEL, PortalScenes.list(), false, null);

    @Test void thePadUnderfootIsNotADestination() { assertFalse(names(travel).contains("Lake Dock")); assertEquals("Minecart Station", names(travel).getFirst(), "most visited first"); }

    @Test void searchLooksAtNamesAndOwners() {
        assertEquals(List.of("Frost Bakery", "Far Farm"), names(PortalScenes.change(travel, Filter.ALL, " WREN ", "", "", false, null)));
        assertEquals(List.of("Glass Garden"), names(PortalScenes.change(travel, Filter.ALL, "glass", "", "", false, null)));
        assertEquals(List.of("Thorium Pit With A Name"), names(PortalScenes.change(travel, Filter.GUILD, "", "", "", false, null)));
        assertEquals(List.of("Copper Hill"), names(PortalScenes.change(travel, Filter.MINE, "copper", "", "", false, null)));
    }

    @Test void theSidePanelFollowsTheList() {
        var s = PortalScenes.change(travel, Filter.GUILD, "", PortalScenes.list().get(4).portal().id(), "", false, null);
        assertEquals("Thorium Pit With A Name", PortalScreen.shown(s, PortalScreen.results(s)).portal().name(), "a hidden choice gives way to the first one listed");
        assertNull(PortalScreen.shown(s, List.of()));
    }

    /** The screen says how many pads fit, and Teleporter_Place.json decides. */
    @Test void limitsMatchThePlacementRule() throws Exception {
        var json = JsonParser.parseString(Files.readString(Path.of("src/main/resources/Server/Item/Interactions/Block/Teleporter/Teleporter_Place.json"))).getAsJsonObject().getAsJsonObject("Next");
        var levels = json.getAsJsonObject("Next");
        for (String level : levels.keySet()) assertEquals(levels.getAsJsonObject(level).get("Value").getAsInt(), PortalPlacement.limit(Integer.parseInt(level)), "level " + level);
        assertEquals(json.getAsJsonObject("Failed").get("Value").getAsInt(), PortalPlacement.limit(Integer.MAX_VALUE));
        assertFalse(levels.has(Integer.toString(levels.size())));
    }

    @Test void theMapHoldsTheWholeBorderOnWholeChunks() {
        for (int radius : new int[] {200, 1500, 3000, 5000, 12000}) for (int centre : new int[] {0, -777, 4100}) {
            var area = PortalMapArea.of(new WorldBorders.Border(centre, -centre, radius));
            assertEquals(PortalMapArea.WIDTH, area.chunksWide() * area.chunkPixels());
            assertEquals(PortalMapArea.HEIGHT, area.chunksHigh() * area.chunkPixels());
            var middle = area.spot(centre, -centre);
            assertTrue(Math.abs(middle.x() - PortalMapArea.WIDTH / 2) <= 5 && Math.abs(middle.y() - PortalMapArea.HEIGHT / 2) <= 5);
        }
        var area = PortalMapArea.of(new WorldBorders.Border(0, 0, 1500));
        assertEquals(4, area.scale());
        assertFalse(area.spot(-1500, 1484).beyond());
        var far = area.spot(9000, 0);
        assertTrue(far.beyond()); assertEquals(PortalMapArea.WIDTH, far.x());
        assertEquals(8, PortalMapArea.of(new WorldBorders.Border(0, 0, 1505)).scale());
    }

    @Test void wording() {
        var now = Instant.parse("2026-12-27T18:00:00Z");
        assertEquals("Just now", PortalText.ago(now.plusSeconds(5), now));
        assertEquals("1 hour ago", PortalText.ago(now.minusSeconds(3700), now));
        assertEquals("Yesterday", PortalText.ago(now.minusSeconds(100000), now));
        assertEquals("A, B and 2 more are there now", PortalText.there(List.of("A", "B", "C", "D")));
        assertEquals("1 visit this week", PortalText.visits(1));
    }

    @Test void landPicturesExist() {
        for (String land : PortalLand.ALL) for (boolean big : new boolean[] {false, true}) assertTrue(Files.exists(Path.of("src/main/resources/Common", PortalLand.picture(land, big))), land);
        assertEquals("coast", PortalLand.of("Env_Zone1_Shores")); assertEquals("snow", PortalLand.of("Env_Zone3_Forests")); assertEquals("desert", PortalLand.of("Env_Zone2_Savanna"));
        assertEquals("autumn", PortalLand.of("Env_Zone1_Autumn")); assertEquals("plains", PortalLand.of("Env_Zone1_Plains"));
        assertEquals(PortalLand.picture("plains", false), PortalLand.picture("", false));
    }

    /** Every scene uses real elements and changes in place. The engine's builder needs Hytale's log manager, so a child JVM draws them. */
    @Test void scenes(@TempDir Path temp) throws Exception {
        var cp = new ArrayList<String>(List.of("src/main/resources"));
        for (Class<?> c : List.of(getClass(), PortalScreen.class, UICommandBuilder.class, JsonParser.class)) cp.add(Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        var out = Path.of("build", "portal-scenes"); var log = temp.resolve("log.txt"); var failure = temp.resolve("failure.txt");
        String exe = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", exe).toString(), "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager",
            "-cp", String.join(java.io.File.pathSeparator, cp), PortalScenes.class.getName(), out.toString(), failure.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Scenes timed out");
            assertEquals(0, process.exitValue(), () -> { try { return Files.readString(Files.exists(failure) ? failure : log); } catch (java.io.IOException e) { return e.toString(); } });
        } finally { process.destroyForcibly(); }
    }
}
