package com.hexvane.eterniamod.town;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class TownRoadRetryTest {
    private static IllegalStateException interrupted() {
        return new IllegalStateException("Road edit was interrupted. Its exact cells stay protected; use Recover in the road tool", new java.io.IOException("chunk busy"));
    }

    @Test void anInterruptedRoadIsPutBackAndTriedAgain() throws Exception {
        int[] tries = {0}, back = {0};
        assertEquals("road", TownRoadNetwork.tryingAgain(() -> { if (++tries[0] < 3) throw interrupted(); return "road"; }, why -> back[0]++, 4, 0));
        assertEquals(3, tries[0]);
        assertEquals(2, back[0]);
    }

    @Test void itGivesUpAfterItsTriesAndKeepsTheReason() {
        int[] tries = {0};
        var failure = assertThrows(IllegalStateException.class, () -> TownRoadNetwork.tryingAgain(() -> { tries[0]++; throw interrupted(); }, why -> {}, 4, 0));
        assertEquals(4, tries[0]);
        assertEquals("chunk busy", failure.getCause().getMessage());
    }

    @Test void aRoadThatStillHoldsItsGroundIsNotBuiltAgain() {
        int[] tries = {0};
        assertThrows(IllegalStateException.class, () -> TownRoadNetwork.tryingAgain(() -> { tries[0]++; throw interrupted(); }, why -> { throw new IllegalStateException("still held"); }, 4, 0));
        assertEquals(1, tries[0]);
    }

    @Test void otherFailuresAreNotRetried() {
        int[] tries = {0};
        assertThrows(IllegalStateException.class, () -> TownRoadNetwork.tryingAgain(() -> { tries[0]++; throw new IllegalStateException("Too steep"); }, why -> {}, 4, 0));
        assertEquals(1, tries[0]);
    }

    @Test void onlyATownWithAPlanAndAPlatformCanCarryOn() {
        var n = new TownRoadNetwork.Network();
        n.mode = "PORTAL"; n.state = "stopped"; n.roads = new ArrayList<>();
        assertNotNull(TownRoadNetwork.cannotContinue(n));
        n.land = new TownRoadNetwork.Saved();
        assertNotNull(TownRoadNetwork.cannotContinue(n));
        n.plazaArea = "portal-town-1";
        assertNull(TownRoadNetwork.cannotContinue(n));
        n.state = "building";
        assertNull(TownRoadNetwork.cannotContinue(n));
        n.state = "cleared";
        assertNotNull(TownRoadNetwork.cannotContinue(n));
    }
}
