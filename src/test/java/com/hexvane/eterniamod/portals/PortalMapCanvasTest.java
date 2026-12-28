package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.claimmap.ClaimMapRenderer.Tile;
import com.hexvane.eterniamod.worldborder.WorldBorders;
import java.io.ByteArrayInputStream;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortalMapCanvasTest {
    private static Tile flat(int argb) { int[] px = new int[1024]; Arrays.fill(px, argb); return new Tile(32, 32, px); }
    private static PortalMapCanvas canvas() { return new PortalMapCanvas(PortalMapArea.of(new WorldBorders.Border(0, 0, 1500))); }

    @Test void aChunkLandsWhereItsPadsAreMarked() throws Exception {
        var c = canvas(); int i = 0;
        while (c.chunkX(i) != -3 || c.chunkZ(i) != 7) i++;
        c.copy(i, flat(0xFF336699));
        var image = ImageIO.read(new ByteArrayInputStream(c.png()));
        var spot = c.area.spot(-3 * 32 + 16, 7 * 32 + 16);
        assertEquals(0xFF336699, image.getRGB(spot.x(), spot.y()));
        assertEquals(0, image.getRGB(spot.x() + 8, spot.y()) >>> 24, "land nobody mapped stays see through");
    }

    @Test void everyChunkIsCopiedOnce() {
        var c = canvas(); int n = 0;
        for (int i = c.nextMissing(0); i >= 0; i = c.nextMissing(i + 1)) { c.copy(i, flat(0xFF000000 | n)); n++; }
        assertEquals(PortalMapArea.WIDTH * PortalMapArea.HEIGHT / 64, n);
        assertEquals(-1, c.nextMissing(0));
    }

    @Test void aSavedPictureComesBackAndOnlyRealChangesMakeANewOne() throws Exception {
        var random = new Random(4); var c = canvas(); var tiles = new HashMap<Integer, Tile>();
        for (int i = 0; i < 15000; i++) {
            // Grass, sand, snow, water and rock, with bright flowers and dark trees scattered over them.
            int[] lands = {0x4F8A2B, 0xD9C48A, 0xE8EEF2, 0x3B78C4, 0x77736C}, specks = {0xC8432E, 0x1D4A24, 0xE3B22F, 0x6E3FA0};
            int[] px = new int[1024]; int land = lands[random.nextInt(lands.length)];
            for (int p = 0; p < px.length; p++) {
                int tone = p / 4 % 7 == 0 && random.nextInt(3) == 0 ? specks[random.nextInt(specks.length)] : land, shade = random.nextInt(24) - 12;
                px[p] = 0xFF000000 | Math.clamp((tone >> 16 & 255) + shade, 0, 255) << 16 | Math.clamp((tone >> 8 & 255) + shade, 0, 255) << 8 | Math.clamp((tone & 255) + shade, 0, 255);
            }
            tiles.put(i, new Tile(32, 32, px)); c.copy(i, tiles.get(i));
        }
        assertTrue(c.changed());
        long began = System.nanoTime(); byte[] png = c.png(); long millis = (System.nanoTime() - began) / 1_000_000;
        System.out.println("Teleporter map: " + png.length / 1024 + " KB in " + millis + " ms");
        assertFalse(c.changed());
        var again = canvas(); assertTrue(again.restore(png));
        tiles.forEach(again::copy);
        assertFalse(again.changed(), "the same land after a restart is not a new picture");
        again.copy(9, flat(0xFFFF0000)); assertTrue(again.changed());
        assertFalse(canvas().restore(new byte[] {1, 2, 3}));
    }

    @Test void askingForANewMapCopiesTheLandAgain() throws Exception {
        var c = canvas(); assertFalse(c.copiedAny());
        c.copy(0, flat(0xFF102030)); assertTrue(c.copiedAny()); assertEquals(1, c.nextMissing(0));
        c.recopy(); assertFalse(c.copiedAny()); assertEquals(0, c.nextMissing(0));
        assertEquals(0xFF102030, ImageIO.read(new ByteArrayInputStream(c.png())).getRGB(0, 0), "land not in memory now keeps its old picture");
        c.copy(0, flat(0xFF405060));
        assertEquals(0xFF405060, ImageIO.read(new ByteArrayInputStream(c.png())).getRGB(0, 0));
    }

    @Test void anEmptyMapAndTheSetting() throws Exception {
        assertNotNull(ImageIO.read(new ByteArrayInputStream(canvas().png())));
        assertTrue(PortalMaps.enabled(Map.of())); assertFalse(PortalMaps.enabled(Map.of("ETERNIA_TELEPORTER_MAP", "Off"))); assertTrue(PortalMaps.enabled(Map.of("ETERNIA_TELEPORTER_MAP", "on")));
        assertNotEquals(PortalMaps.name(new byte[] {1}), PortalMaps.name(new byte[] {2}));
    }
}
