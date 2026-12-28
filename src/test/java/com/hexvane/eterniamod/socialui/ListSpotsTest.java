package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.socialui.ListSpots.Spot;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ListSpotsTest {
    private static List<Integer> lines(List<Spot> spots) { return spots.stream().map(Spot::line).toList(); }

    @Test void textAfterTwoCardsUsesTheNextLine() {
        // Land in this world, for a guild member: this asked for line 2 of a two line list and disconnected the player.
        assertEquals(List.of(new Spot(0, 0, 2), new Spot(0, 1, 2), new Spot(1, 0, 0)), ListSpots.of(List.of(true, true, false), 6, 0));
    }

    @Test void cardsAfterTextStartANewLine() {
        assertEquals(List.of(new Spot(1, 0, 0), new Spot(2, 0, 2), new Spot(2, 1, 2), new Spot(3, 0, 1)), ListSpots.of(List.of(false, true, true, true), 2, 1));
    }

    @Test void plainListsAndFullGridsAreUnchanged() {
        assertEquals(List.of(0, 1, 2), lines(ListSpots.of(List.of(false, false, false), 6, 0)));
        assertEquals(List.of(0, 0, 0, 0, 1), lines(ListSpots.of(List.of(true, true, true, true, true), 4, 0)));
        assertTrue(ListSpots.of(List.of(), 6, 1).isEmpty());
    }
}
