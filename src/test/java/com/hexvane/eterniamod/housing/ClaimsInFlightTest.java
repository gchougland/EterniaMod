package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ClaimsInFlightTest {
    @Test
    void secondClaimByTheSamePlayerWaitsForTheFirst() {
        var running = new ClaimsInFlight();
        UUID player = UUID.randomUUID(), home = UUID.randomUUID();
        assertTrue(running.tryStart(player, home));
        assertFalse(running.tryStart(player, home));
        assertFalse(running.tryStart(player, null));
        running.finish(player, home);
        assertTrue(running.tryStart(player, home));
    }

    @Test
    void anotherOfficerCannotSetDownTheSameGuildHomeAtOnce() {
        var running = new ClaimsInFlight();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), estate = UUID.randomUUID();
        assertTrue(running.tryStart(first, estate));
        assertFalse(running.tryStart(second, estate));
        assertFalse(running.isRunning(second), "A refused start must not leave the player marked");
        assertTrue(running.tryStart(second, null));
    }
}
