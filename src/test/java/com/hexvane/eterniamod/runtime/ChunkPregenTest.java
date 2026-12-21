package com.hexvane.eterniamod.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import org.junit.jupiter.api.Test;

class ChunkPregenTest {
    @Test
    void theWalkVisitsEveryColumnOnceFromTheCentreOut() {
        var area = new ChunkPregen.Area("world", 5, -3, 7);
        var seen = new HashSet<String>();
        long lastRing = 0;
        for (long i = 0; i < area.total(); i++) {
            long[] c = area.at(i);
            long ring = Math.max(Math.abs(c[0] - 5), Math.abs(c[1] + 3));
            assertTrue(ring <= 7, "inside the square");
            assertTrue(ring >= lastRing, "rings never go back inwards");
            lastRing = ring;
            assertTrue(seen.add(c[0] + "," + c[1]), "no column twice");
        }
        assertEquals(15 * 15, seen.size());
        assertArrayEquals(new long[] {5, -3}, area.at(0));
    }

    @Test
    void aHugeAreaStillFindsItsColumnsExactly() {
        var area = new ChunkPregen.Area("world", 0, 0, 313);
        assertEquals(627L * 627L, area.total());
        long[] last = area.at(area.total() - 1);
        assertEquals(313, Math.max(Math.abs(last[0]), Math.abs(last[1])));
    }
}
