package com.hexvane.eterniamod.sleep;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class SleepRuleTest {
    @Test void halfTheWorldRoundedUpSkipsTheNight() {
        int[] needed = {1, 1, 1, 2, 2, 3, 3, 4};
        for (int players = 0; players < needed.length; players++) assertEquals(needed[players], SleepRule.needed(players), players + " players");
        assertTrue(SleepRule.skipsNight(1, 2));
        assertFalse(SleepRule.skipsNight(1, 3));
        assertTrue(SleepRule.skipsNight(2, 3));
        assertFalse(SleepRule.skipsNight(2, 5));
        assertTrue(SleepRule.skipsNight(3, 5));
        assertFalse(SleepRule.skipsNight(0, 1));
    }

    /** The game plays its own night when nobody is up. */
    @Test void everyoneAsleepIsLeftToTheGame() {
        for (int players = 0; players < 8; players++) assertFalse(SleepRule.skipsNight(players, players));
    }

    @Test void morningIsAlwaysTheNextOne() {
        assertEquals(Instant.parse("0001-01-02T04:47:00Z"), SleepRule.morning(Instant.parse("0001-01-01T21:00:00Z"), 4.79f));
        assertEquals(Instant.parse("0001-01-02T04:47:00Z"), SleepRule.morning(Instant.parse("0001-01-02T01:30:00Z"), 4.79f));
        assertEquals(Instant.parse("0001-01-03T04:47:00Z"), SleepRule.morning(Instant.parse("0001-01-02T04:47:00Z"), 4.79f));
    }
}
