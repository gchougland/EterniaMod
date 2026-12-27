package com.hexvane.eterniamod.claimmap;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.HexShape;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ClaimMapTest {
    private static final HexLattice L = com.hexvane.eterniamod.hexplots.TestLattices.CLASSIC;
    private static final HexPlotSettings S = HexPlotSettings.DEFAULTS;

    // ---- cell to pixel mapping and hit testing ----

    @Test void windowStartsOnAnEvenRowAndCentresThePlayer() {
        for (int[] at : new int[][] {{0, 0}, {177, 41}, {-500, 333}, {1234, -987}}) {
            var g = ClaimMapGeometry.centredOn(L, at[0] + 0.5, at[1] + 0.5);
            assertEquals(0, g.row0() & 1);
            HexCoord here = L.cellAt(at[0], at[1]);
            assertTrue(g.shows(here));
            var p = g.centre(here);
            assertTrue(Math.abs(p.x() - g.pixelWidth() / 2.0) <= 80 + 40, "player cell near the middle across: " + p);
            assertTrue(Math.abs(p.y() - g.pixelHeight() / 2.0) <= 70 + 1, "player cell near the middle down: " + p);
        }
    }

    @Test void pictureIsElevenCellsSquareAtTwoAndAHalfPixelsABlock() {
        var g = ClaimMapGeometry.centredOn(L, 0, 0);
        assertEquals(880, g.pixelWidth());
        assertEquals(770, g.pixelHeight());
        assertEquals(new ClaimMapGeometry.Point(0, 0), g.pixel(g.worldX0(), g.worldZ0()));
        assertEquals(new ClaimMapGeometry.Point(80, 0), g.pixel(g.worldX0() + 32, g.worldZ0()));
    }

    @Test void bricksTileThePictureWithNoGapsOrOverlaps() {
        var g = ClaimMapGeometry.centredOn(L, 40, 90);
        var slots = g.slots();
        assertEquals(ClaimMapGeometry.slotCount(), slots.size());
        int[][] hits = new int[g.pixelHeight()][g.pixelWidth()];
        for (var s : slots) for (int y = s.top(); y < s.top() + s.height(); y++) for (int x = s.left(); x < s.left() + s.width(); x++) hits[y][x]++;
        for (int[] row : hits) for (int n : row) assertEquals(1, n);
    }

    @Test void everyBrickMeansTheCellUnderItsMiddleAndSlotIndexesRoundTrip() {
        var g = ClaimMapGeometry.centredOn(L, -300, 700);
        for (var s : g.slots()) {
            assertEquals(s.cell(), g.cellOfSlot(s.index()));
            double mx = s.left() + s.width() / 2.0, my = s.top() + s.height() / 2.0;
            // Half bricks: their middle is still inside their own cell.
            assertEquals(s.cell(), g.cellAtPixel(mx, my), "slot " + s);
            assertTrue(g.shows(s.cell()));
        }
        assertNull(g.cellOfSlot(-1));
        assertNull(g.cellOfSlot(ClaimMapGeometry.slotCount()));
    }

    @Test void hitTestingFollowsTheHexagonIncludingTips() {
        var g = ClaimMapGeometry.centredOn(L, 0, 0);
        for (HexCoord cell : g.visibleCells()) {
            var c = g.centre(cell);
            if (!g.onPicture(c.x(), c.y())) continue;
            assertEquals(cell, g.cellAtPixel(c.x(), c.y()));
            // Just inside the north tip (one block below the tip row) still belongs to the cell.
            assertEquals(cell, g.cellAtPixel(c.x(), c.y() - 45 + 2.5 * 1.5));
        }
    }

    @Test void panningKeepsTheButtonLayout() {
        var g = ClaimMapGeometry.centredOn(L, 0, 0);
        var moved = g.panned(ClaimMapGeometry.PAN_COLUMNS, -ClaimMapGeometry.PAN_ROWS);
        var a = g.slots();
        var b = moved.slots();
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.get(i).left(), b.get(i).left());
            assertEquals(a.get(i).top(), b.get(i).top());
            assertEquals(a.get(i).kind(), b.get(i).kind());
        }
        assertThrows(IllegalArgumentException.class, () -> g.panned(0, 1));
    }

    // ---- state to colour ----

    @Test void everyStateUsesTheSharedPalette() {
        for (CellState s : CellState.values()) {
            assertEquals(HexLandView.suggestedColor(s), ClaimMapPalette.color(s));
            assertTrue(ClaimMapPalette.fillAlpha(s) >= 0 && ClaimMapPalette.fillAlpha(s) <= 0.6f);
        }
        assertEquals("#6CC56C", ClaimMapPalette.hex(CellState.FRONTAGE_FREE));
        assertTrue(ClaimMapPalette.ringsCell(CellState.FRONTAGE_FREE));
        assertTrue(ClaimMapPalette.dimAlpha(CellState.FREE) > 0);
        assertTrue(ClaimMapPalette.fillAlpha(CellState.MINE) > ClaimMapPalette.fillAlpha(CellState.STREET));
    }

    @Test void paintedCellsShowTheirStateColour() {
        var g = ClaimMapGeometry.centredOn(L, 0, 0);
        HexCoord mine = g.cellAtPixel(440, 385);
        var scene = new ClaimMapRenderer.Scene(g, Map.of(mine, CellState.MINE), Map.of(mine, UUID.randomUUID()), List.of(), null, null);
        BufferedImage image = ClaimMapRenderer.render(scene, (x, z) -> flat(0xFF808080));
        var c = g.centre(mine);
        int rgb = image.getRGB((int) c.x(), (int) c.y());
        int g2 = (rgb >> 8) & 0xFF, r2 = (rgb >> 16) & 0xFF;
        assertTrue(g2 > r2 + 20, "teal tint over grey: " + Integer.toHexString(rgb));
    }

    // ---- PNG stitching ----

    @Test void tilesAreStitchedInPlaceAndMissingOnesShowUnexplored() throws Exception {
        var g = new ClaimMapGeometry(L, 0, 0);
        // West of x = 160 is red, east is blue, nothing south of z = 160.
        ClaimMapRenderer.TileSource tiles = (cx, cz) -> cz >= 5 ? null : flat(cx < 5 ? 0xFFC03030 : 0xFF3030C0);
        var scene = new ClaimMapRenderer.Scene(g, Map.of(), Map.of(), List.of(), null, null);
        BufferedImage image = ClaimMapRenderer.render(scene, tiles);
        var red = g.pixel(100, 60);
        var blue = g.pixel(220, 60);
        var none = g.pixel(220, 250);
        int r = image.getRGB((int) red.x(), (int) red.y()), b = image.getRGB((int) blue.x(), (int) blue.y()), n = image.getRGB((int) none.x(), (int) none.y());
        assertTrue(((r >> 16) & 0xFF) > (r & 0xFF) + 40, Integer.toHexString(r));
        assertTrue((b & 0xFF) > ((b >> 16) & 0xFF) + 40, Integer.toHexString(b));
        assertTrue(((n >> 16) & 0xFF) < 0x40 && (n & 0xFF) < 0x50, "unexplored is dark: " + Integer.toHexString(n));
        byte[] png = ClaimMapRenderer.png(image);
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(880, back.getWidth());
        assertEquals(770, back.getHeight());
        assertTrue(png.length < 1_500_000);
    }

    @Test void mapPaletteColoursConvertFromRgba() {
        assertEquals(0xFF112233, ClaimMapTiles.toArgb(0x112233FF));
        assertEquals(0xFF112233, ClaimMapTiles.toArgb(0x11223300));
        assertNull(ClaimMapTiles.decode(null));
    }

    static ClaimMapRenderer.Tile flat(int argb) {
        int[] px = new int[32 * 32];
        java.util.Arrays.fill(px, argb);
        return new ClaimMapRenderer.Tile(32, 32, px);
    }

    static PlotCells cells(HexCoord... c) { return PlotCells.of(L, List.of(c)); }
}
