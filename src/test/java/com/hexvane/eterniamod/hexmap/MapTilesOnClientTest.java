package com.hexvane.eterniamod.hexmap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hypixel.hytale.math.util.ChunkUtil;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.junit.jupiter.api.Test;

class MapTilesOnClientTest {
    @Test
    void aTileTheTrackerIsStillWaitingToSendIsNotPaintedYet() {
        long sent = ChunkUtil.indexChunk(3, 4), waiting = ChunkUtil.indexChunk(5, -2);
        LongSet tracked = new LongOpenHashSet(new long[] {sent, waiting});
        LongSet onClient = MapTilesOnClient.withoutPending(tracked, index -> index == waiting);
        assertEquals(LongSet.of(sent), onClient);
    }
}
