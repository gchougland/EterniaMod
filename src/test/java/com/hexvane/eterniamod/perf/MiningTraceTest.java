package com.hexvane.eterniamod.perf;

import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.*;
import com.hypixel.hytale.protocol.packets.interaction.*;
import com.hypixel.hytale.protocol.packets.world.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MiningTraceTest {
    @Test void inputAndBothDamageFormatsShareTheSameWorldCoordinates() {
        var trace = new MiningTrace.Capture();
        var world = UUID.randomUUID();
        var pos = new BlockPosition(-31, 92, 63);
        var swing = new SyncInteractionChain();
        swing.initial = true;
        swing.chainId = 51;
        swing.itemInHandId = "Iron_Pickaxe";
        swing.interactionType = InteractionType.Primary;
        var operation = new InteractionSyncData();
        operation.blockPosition = pos;
        swing.interactionData = new InteractionSyncData[]{operation};
        trace.record(true, world, new SyncInteractionChains(new SyncInteractionChain[]{swing}));
        trace.record(false, world, new UpdateBlockDamage(0, pos, .75f, -.25f));
        var cmd = new BlockDamageCmd((short)ChunkUtil.indexBlock(pos.x, pos.y, pos.z), .5f, -.25f);
        trace.record(false, world, new UpdateBlockDamages(0, -1, 2, 1, new BlockDamageCmd[]{cmd}));
        String report = trace.report();
        assertTrue(report.contains("input chain=51 action=Primary initial=true desync=false tool=Iron_Pickaxe"));
        assertEquals(3, report.lines().filter(l -> l.contains("target=-31,92,63")).count());
        assertEquals(4, report.lines().filter(l -> l.contains(world.toString())).count());
    }

    @Test void largeDamageBatchCannotFloodTheLog() {
        var trace = new MiningTrace.Capture();
        var hits = new BlockDamageCmd[500];
        java.util.Arrays.fill(hits, new BlockDamageCmd());
        trace.record(false, UUID.randomUUID(), new UpdateBlockDamages(0,0,0,0,hits));
        assertTrue(trace.report().startsWith("120 samples (capture limit reached)"));
        assertEquals(121, trace.report().lines().count());
    }
}
