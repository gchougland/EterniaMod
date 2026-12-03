package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.ActivitySourceService.Block;
import java.util.LinkedHashSet;
import java.util.function.Consumer;

/** Placement marks last for the life of the world. Remember recent committed marks until the server restarts. */
final class RecentPlacements {
    private final LinkedHashSet<Block> committed = new LinkedHashSet<>();
    private final int capacity;
    private final Consumer<Block> persist;

    RecentPlacements(int capacity, Consumer<Block> persist) {
        if (capacity < 1) throw new IllegalArgumentException("Positive placement cache capacity required");
        this.capacity = capacity;
        this.persist = persist;
    }

    void mark(Block block) {
        synchronized (committed) {
            if (committed.contains(block)) return;
        }
        // A slow write in one world must never hold another world's cache lock.
        persist.accept(block);
        synchronized (committed) {
            committed.addLast(block);
            if (committed.size() > capacity) committed.removeFirst();
        }
    }
}
