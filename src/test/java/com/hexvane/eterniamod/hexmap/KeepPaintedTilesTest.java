package com.hexvane.eterniamod.hexmap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.packets.worldmap.MapChunk;
import com.hypixel.hytale.protocol.packets.worldmap.MapImage;
import org.junit.jupiter.api.Test;

/** The engine's own map updates must not put the plain tile back over a painted one. */
class KeepPaintedTilesTest {
    private static MapImage tile(int color) {
        int[] pixels = new int[32 * 32];
        java.util.Arrays.fill(pixels, color);
        return HexMapPixels.pack(32, 32, pixels);
    }

    @Test
    void theSameCachedTileIsSwappedForThePaintedOne() {
        MapImage base = tile(0x336633FF), painted = tile(0xFFFFFFFF);
        var ps = new HexMapOverlayService.PlayerState("w");
        ps.show(ChunkUtil.indexChunk(2, 3), base, painted);
        MapChunk[] chunks = {new MapChunk(2, 3, base), new MapChunk(9, 9, base)};
        ps.intercept(chunks);
        assertSame(painted, chunks[0].image);
        assertSame(base, chunks[1].image);
        assertEquals(0, ps.takeDirty().length);
    }

    @Test
    void aNewlyRenderedTileGoesThroughAndIsRepaintedNextPass() {
        MapImage base = tile(0x336633FF), painted = tile(0xFFFFFFFF), rerendered = tile(0x446644FF);
        long index = ChunkUtil.indexChunk(2, 3);
        var ps = new HexMapOverlayService.PlayerState("w");
        ps.show(index, base, painted);
        MapChunk[] chunks = {new MapChunk(2, 3, rerendered)};
        ps.intercept(chunks);
        assertSame(rerendered, chunks[0].image);
        assertArrayEquals(new long[] {index}, ps.takeDirty());
        // Forgotten until repainted: a later copy of the old image is not swapped.
        MapChunk[] again = {new MapChunk(2, 3, base)};
        ps.intercept(again);
        assertSame(base, again[0].image);
    }

    @Test
    void anUnloadedTileIsForgotten() {
        MapImage base = tile(0x336633FF), painted = tile(0xFFFFFFFF);
        var ps = new HexMapOverlayService.PlayerState("w");
        ps.show(ChunkUtil.indexChunk(2, 3), base, painted);
        MapChunk[] unload = {new MapChunk(2, 3, null)};
        ps.intercept(unload);
        assertNull(unload[0].image);
        assertEquals(0, ps.takeDirty().length);
        MapChunk[] back = {new MapChunk(2, 3, base)};
        ps.intercept(back);
        assertSame(base, back[0].image);
    }
}
