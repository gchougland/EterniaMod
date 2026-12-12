package com.hexvane.eterniamod.hexmap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hexvane.eterniamod.boundary.HexBorderRelation;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import org.junit.jupiter.api.Test;

/** The faster tile painting draws exactly what the per pixel version drew. */
class HexMapFastPaintTest {
    private static final HexLattice L = com.hexvane.eterniamod.hexplots.TestLattices.CLASSIC;

    private static int key(int x, int z) {
        HexCoord c = L.cellAt(x, z);
        if (c.equals(HexCoord.ORIGIN)) return 0;
        if (c.equals(new HexCoord(1, 0))) return 1;
        if (c.equals(new HexCoord(0, 1))) return HexMapPainter.STREET;
        if (c.equals(new HexCoord(-1, 1))) return 2;
        return HexMapPainter.NONE;
    }

    private static HexMapPainter.Style style(int key) {
        return switch (key) {
            case 0 -> HexMapPainter.Style.of(HexBorderRelation.MINE);
            case 1 -> HexMapPainter.Style.of(HexBorderRelation.OTHER_PLAYER);
            default -> null;
        };
    }

    /** Ground with many colours, like a real map tile. */
    private static int[] ground(int n) {
        int[] p = new int[n];
        long seed = 42;
        for (int i = 0; i < n; i++) { seed = seed * 6364136223846793005L + 1442695040888963407L; p[i] = (int) (seed >>> 40) << 8 | 0xFF; }
        return p;
    }

    @Test
    void geometryAtEveryScaleMatchesAskingEveryPixel() {
        for (int size : new int[] {16, 32, 64, 96}) {
            for (int tx = -2; tx <= 2; tx++) for (int tz = -2; tz <= 2; tz++) {
                var fast = HexMapPainter.geometry(tx, tz, size, size, HexMapFastPaintTest::key);
                double step = HexMapPixels.TILE_BLOCKS / (double) size;
                int[] expected = new int[size * size];
                for (int pz = 0; pz < size; pz++) for (int px = 0; px < size; px++)
                    expected[pz * size + px] = key(tx * 32 + (int) Math.floor((px + .5) * step), tz * 32 + (int) Math.floor((pz + .5) * step));
                assertArrayEquals(expected, fast.keys());
            }
        }
    }

    @Test
    void paintMatchesThePerPixelVersion() {
        for (int tx = -2; tx <= 2; tx++) for (int tz = -2; tz <= 2; tz++) {
            var g = HexMapPainter.geometry(tx, tz, 96, 96, HexMapFastPaintTest::key);
            int[] base = ground(96 * 96);
            assertArrayEquals(HexMapPainter.paintSlow(base, g, HexMapFastPaintTest::style), HexMapPainter.paint(base, g, HexMapFastPaintTest::style));
        }
    }

    @Test
    void packKeepsEveryPixelWithManyColours() {
        int[] pixels = ground(96 * 96);
        var image = HexMapPixels.pack(96, 96, pixels);
        assertEquals(16, Byte.toUnsignedInt(image.bitsPerIndex));
        assertArrayEquals(pixels, HexMapPixels.unpack(image));
        int[] few = new int[96 * 96];
        for (int i = 0; i < few.length; i++) few[i] = (i % 7) << 8 | 0xFF;
        var small = HexMapPixels.pack(96, 96, few);
        assertEquals(4, Byte.toUnsignedInt(small.bitsPerIndex));
        assertArrayEquals(few, HexMapPixels.unpack(small));
    }
}
