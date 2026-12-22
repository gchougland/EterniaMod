package com.hexvane.eterniamod.socialui;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SeasonHallTest {
    private static SeasonHall.Tile tile(int level, boolean free) { return new SeasonHall.Tile(level, free, "Reward", "", "locked", ""); }

    @Test void tilesOnOneTrackNeverOverlapAndStayOnTheTrack() {
        var tiles = new ArrayList<SeasonHall.Tile>();
        tiles.add(tile(1, false));
        for (int level = 1; level <= 30; level++) {
            tiles.add(tile(level, false));
            if (level % 5 == 0) tiles.add(tile(level, true));
        }
        int width = SeasonHall.trackWidth(tiles);
        int[] paid = SeasonHall.place(tiles, false, 30, width);
        assertEquals(31, paid.length);
        for (int i = 0; i < paid.length; i++) {
            assertTrue(paid[i] >= 0 && paid[i] + SeasonHall.TILE_WIDTH <= width, "tile " + i + " left the track");
            if (i > 0) assertTrue(paid[i] >= paid[i - 1] + SeasonHall.TILE_WIDTH, "tiles " + (i - 1) + " and " + i + " overlap");
        }
    }

    @Test void levelsSpanTheWholeTrack() {
        assertEquals(SeasonHall.TILE_WIDTH / 2, SeasonHall.center(1, 30, SeasonHall.TRACK_WIDTH));
        assertEquals(SeasonHall.TRACK_WIDTH - SeasonHall.TILE_WIDTH / 2, SeasonHall.center(30, 30, SeasonHall.TRACK_WIDTH));
        assertEquals(SeasonHall.TRACK_WIDTH / 2, SeasonHall.center(1, 1, SeasonHall.TRACK_WIDTH));
    }

    @Test void everyPassStyleHasItsBannerArt() {
        assertEquals("Hearth", SeasonHall.style("eternia:foundations"));
        assertEquals("Hearth", SeasonHall.style("eternia:beta_season"));
        for (String id : List.of("eternia:foundations", "eternia:tides", "eternia:embers", "example:grove", "x")) {
            String style = SeasonHall.style(id);
            for (String file : List.of("Banner" + style, "Banner" + style + "Active"))
                assertTrue(Files.exists(Path.of("src/main/resources/Common/EterniaMod/SeasonArt", file + ".png")), file);
        }
    }

    @Test void everyTenthLevelTileSitsUnderItsOwnLevelWithoutScrolling() {
        var tiles = SeasonHall.tiles(SeasonPassFixtures.PASS, SeasonPassFixtures.progress(0, false), Set.of(), id -> id);
        assertEquals(20, tiles.size());
        int width = SeasonHall.trackWidth(tiles);
        assertEquals(SeasonHall.TRACK_WIDTH, width);
        for (boolean free : List.of(true, false)) {
            int[] lefts = SeasonHall.place(tiles, free, 100, width);
            assertEquals(10, lefts.length);
            for (int i = 0; i < 10; i++)
                assertEquals(SeasonHall.center((i + 1) * 10, 100, width), lefts[i] + SeasonHall.TILE_WIDTH / 2, 1, "level " + (i + 1) * 10);
        }
    }

    @Test void theTrackFillsWithTheXpAlreadyEarned() {
        int width = SeasonHall.TRACK_WIDTH;
        java.util.function.LongToIntFunction reached = xp -> SeasonHall.reached(
            SeasonHall.banner(SeasonPassFixtures.PASS, SeasonPassFixtures.progress(xp, false), Set.of(), id -> id), 100, width);
        assertEquals(0, reached.applyAsInt(0));
        assertEquals(SeasonHall.center(47, 100, width), reached.applyAsInt(47 * 700));
        assertTrue(reached.applyAsInt(47 * 700 + 350) > reached.applyAsInt(47 * 700));
        assertTrue(reached.applyAsInt(48 * 700 - 1) <= SeasonHall.center(48, 100, width));
        assertEquals(width, reached.applyAsInt(70000));
    }

    @Test void crownsAndVouchersReadPlainly() {
        var names = SeasonHall.tiles(SeasonPassFixtures.PASS, SeasonPassFixtures.progress(0, true), Set.of(), SeasonPassFixtures.NAMES).stream().map(SeasonHall.Tile::name).toList();
        assertTrue(names.containsAll(List.of("100 Crowns", "House hexagon voucher", "Production hexagon voucher")), names.toString());
        var banner = SeasonHall.banner(SeasonPassFixtures.PASS, SeasonPassFixtures.progress(35000, true), Set.of(), SeasonPassFixtures.NAMES);
        assertEquals("Next at level 60", banner.nextLabel());
        assertEquals("Stone Hearth", banner.nextName());
        var crowns = SeasonHall.banner(SeasonPassFixtures.PASS, SeasonPassFixtures.progress(28000, false), Set.of(), SeasonPassFixtures.NAMES);
        assertEquals("100 Crowns", crowns.nextName());
    }

    @Test void theOnlyPassOpensAtOnceAndAPassNoLongerOfferedDoesNot() {
        assertEquals("a", SeasonHall.open("", List.of("a")));
        assertEquals("a", SeasonHall.open("hidden", List.of("a")));
        assertEquals("", SeasonHall.open("", List.of("a", "b")));
        assertEquals("", SeasonHall.open("hidden", List.of("a", "b")));
        assertEquals("b", SeasonHall.open("b", List.of("a", "b")));
        assertEquals("", SeasonHall.open("a", List.of()));
    }

    @Test void waysToEarnShowTheRateAndTheDailyXpLimit() {
        var ways = SeasonHall.earn(SeasonPassFixtures.daily(1, 0, 305, 0, 25, 3));
        assertEquals(11, ways.size());
        assertEquals(new SeasonHall.Earn("Harvest crops", "Tool_Sickle_Iron", "10 crops: 4 XP", 120, 400), ways.get(2));
        assertEquals(new SeasonHall.Earn("Defeat enemies", "Weapon_Sword_Iron", "1 enemy: 4 XP", 4, 400), ways.get(0));
        assertEquals(new SeasonHall.Earn("Discover a new creature", "Deco_Kweebec_Plush", "1 creature: 25 XP", 75, 0), ways.get(5));
        assertEquals(200, ways.get(6).limit());
        assertTrue(SeasonHall.earn(List.of()).isEmpty());
        for (var way : ways) for (String text : List.of(way.name(), way.gives())) assertFalse(text.contains("-") || text.contains("\u2013") || text.contains("\u2014"), text);
    }
}
