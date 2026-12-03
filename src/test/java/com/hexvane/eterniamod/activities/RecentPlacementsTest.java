package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.ActivitySourceService.Block;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecentPlacementsTest {
    @Test void onlyCommittedPositionsCanSkipStorageAndEvictionForcesRecheck() {
        var attempts = new AtomicInteger();
        var placements = new RecentPlacements(1, block -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("Storage unavailable");
        });
        var first = new Block(UUID.randomUUID(), 1, 2, 3);
        var otherWorld = new Block(UUID.randomUUID(), 1, 2, 3);
        assertThrows(IllegalStateException.class, () -> placements.mark(first));
        placements.mark(first);
        for (int i = 0; i < 100; i++) placements.mark(first);
        assertEquals(2, attempts.get());
        placements.mark(otherWorld);
        placements.mark(first);
        assertEquals(4, attempts.get());
    }
}
