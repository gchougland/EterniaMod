package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class PlayerReasonsTest {
    @Test
    void playerLinesPassThrough() {
        for (String line : new String[] {
            "Your packed items changed. Type /e myplots to check them.",
            "The ground changed. Review the claim again.",
            "Village Trapdoor stands in the way and has to be packed first.",
            "This hexagon is wild land. Homes can only go on the open meadows.",
            "This spot is too high or too low for your plot"})
            assertEquals(line, PlayerReasons.plain(line));
    }

    @Test
    void internalNotesBecomePlainWords() {
        assertEquals("Only the owner can do that here.", PlayerReasons.plain("Owner permission required"));
        assertEquals(PlayerReasons.BUSY, PlayerReasons.plain("Restore locked for recovery; destination snapshot retained"));
        assertEquals("A guild road crosses these hexagons. Pick other hexagons.",
            PlayerReasons.plain("Packed plot remains safe: Remove the intersecting guild road segment before restoring a plot here; rebuild it after the claim"));
        for (String note : new String[] {
            "Packed snapshot box does not match its hexagons",
            "Snapshot contains unsupported transient components: [VisibilitySlot]",
            "A decoration on this plot needs ownership review.",
            "The saved plot cannot be found. Its operation has been retained for administrator review.",
            "Prepared restore requires a worker",
            "buildingTooHigh",
            ""})
            assertEquals(PlayerReasons.GENERAL, PlayerReasons.plain(note), note);
    }

    @Test
    void unwrapsFailures() {
        var failure = new CompletionException(new IllegalStateException("Owner permission required"));
        assertEquals("Only the owner can do that here.", PlayerReasons.plain(failure));
        assertNotEquals(PlayerReasons.GENERAL, PlayerReasons.plain(new CompletionException(new IllegalStateException("Choose dry ground."))));
    }
}
