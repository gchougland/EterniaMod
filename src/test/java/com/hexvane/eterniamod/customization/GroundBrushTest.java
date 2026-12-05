package com.hexvane.eterniamod.customization;

import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChain;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChains;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroundBrushTest {
    @Test void adjacentHotbarChangesResizeInBothDirectionsIncludingWraparound() {
        assertEquals(3, GroundBrush.scrolledWidth(1, 4, 3, 9));
        assertEquals(5, GroundBrush.scrolledWidth(3, 0, 8, 9));
        assertEquals(3, GroundBrush.scrolledWidth(5, 8, 0, 9));
        assertEquals(1, GroundBrush.scrolledWidth(1, 4, 5, 9));
        assertEquals(5, GroundBrush.scrolledWidth(5, 4, 3, 9));
        assertEquals(3, GroundBrush.scrolledWidth(3, 4, 7, 9));
        assertEquals(3, GroundBrush.scrolledWidth(3, -1, 0, 9));
    }
    @Test void circularFootprintsMatchAllThreeBrushSizes() {
        for (int width : List.of(1,3,5)) {
            int count=0;
            for(int x=-3;x<=3;x++) for(int z=-3;z<=3;z++) {
                boolean inside=GroundBrush.insideBrush(width,x,z);
                assertEquals(inside,GroundBrush.insideBrush(width,-z,x));
                if(inside) count++;
            }
            assertEquals(width==1?1:width==3?5:21,count);
        }
    }

    @Test void consumesHeldItemClicksAndPreservesUnrelatedUpdatesInTheSamePacket() {
        var primary=new SyncInteractionChain();
        primary.interactionType=InteractionType.Primary;
        primary.initial=true;
        var secondary=new SyncInteractionChain();
        secondary.interactionType=InteractionType.Secondary;
        var unrelated=new SyncInteractionChain();
        unrelated.interactionType=InteractionType.SwapFrom;
        var ability=new SyncInteractionChain();
        ability.interactionType=InteractionType.Ability1;
        ability.initial=true;
        var packet=new SyncInteractionChains();
        packet.updates=new SyncInteractionChain[]{primary,unrelated,secondary,ability};
        var cancelled=new ArrayList<SyncInteractionChain>();
        assertFalse(GroundBrush.filterItemClicks(packet,cancelled::add));
        assertEquals(List.of(primary,ability),cancelled);
        assertArrayEquals(new SyncInteractionChain[]{unrelated},packet.updates);
        packet.updates=new SyncInteractionChain[]{secondary};
        assertTrue(GroundBrush.filterItemClicks(packet,cancelled::add));
    }
}
