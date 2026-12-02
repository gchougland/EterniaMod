package com.hexvane.eterniamod.ui;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** A queued delta may only address the page layout and player reference it was prepared for. */
final class PageUpdateQueue {
    private volatile long generation;

    /** Called by the owning world immediately before replacing the page layout. */
    void rebuilt() { generation++; }

    void enqueue(Executor world, BooleanSupplier samePlayer, Runnable send) {
        long layout = generation;
        world.execute(() -> {
            if (generation == layout && samePlayer.getAsBoolean()) send.run();
        });
    }
}
