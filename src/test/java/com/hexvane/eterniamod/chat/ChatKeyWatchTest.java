package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.protocol.packets.inventory.SetActiveSlot;
import com.hypixel.hytale.protocol.packets.player.MouseInteraction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatKeyWatchTest {
    @Test void recordsSlotChangesWithoutFloodingTheLogWithCursorMotion() {
        var watch = new ChatKeyWatch.Watch();
        var mouse = new MouseInteraction();
        mouse.activeSlot = 8;
        assertEquals("MouseInteraction slot 8", watch.slotChange(mouse));
        for (int i = 0; i < 100; i++) assertNull(watch.slotChange(mouse));
        var selection = new SetActiveSlot();
        selection.inventorySectionId = -1;
        selection.activeSlot = 0;
        assertEquals("SetActiveSlot section -1 slot 0", watch.slotChange(selection));
        mouse.activeSlot = 0;
        assertEquals("MouseInteraction slot 0", watch.slotChange(mouse));
        for (int i = 3; i < 24; i++) assertNotNull(watch.slotChange(selection));
        assertNull(watch.slotChange(selection));
    }
}
