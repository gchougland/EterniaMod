package com.hexvane.eterniamod.housing.relocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Packing something far from every player: the land may be put away again before it is read. */
class LandLoadedAgainTest {
    private static CompletionException away() { return new CompletionException(new NativeSnapshotStore.LandNotLoaded("away")); }

    @Test void landThatWentAwayIsLoadedAgain() {
        var reads = new AtomicInteger(); var loads = new AtomicInteger();
        assertEquals("land", NativePlacementTransactions.readLoaded(() -> { if (reads.incrementAndGet() < 3) throw away(); return "land"; }, loads::incrementAndGet));
        assertEquals(2, loads.get());
    }

    @Test void itGivesUpAfterFiveReads() {
        var reads = new AtomicInteger();
        assertThrows(CompletionException.class, () -> NativePlacementTransactions.readLoaded(() -> { reads.incrementAndGet(); throw away(); }, () -> { }));
        assertEquals(5, reads.get());
    }

    @Test void anyOtherFailureIsNotRepeated() {
        var reads = new AtomicInteger();
        assertThrows(CompletionException.class, () -> NativePlacementTransactions.readLoaded(() -> { reads.incrementAndGet(); throw new CompletionException(new IllegalStateException("changed")); }, () -> { }));
        assertEquals(1, reads.get());
    }
}
