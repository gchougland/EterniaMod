package com.hexvane.eterniamod.ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PageUpdateQueueTest {
    @Test void staleFifthRowNeverReachesTheRebuiltPage() {
        var updates = new PageUpdateQueue();
        var world = new ArrayDeque<Runnable>();
        var sent = new ArrayList<String>();
        updates.enqueue(world::add, () -> true, () -> sent.add("old row 5"));
        updates.rebuilt();
        updates.enqueue(world::add, () -> true, () -> sent.add("new row 1"));
        updates.enqueue(world::add, () -> true, () -> sent.add("new row 2"));
        world.forEach(Runnable::run);
        assertEquals(List.of("new row 1","new row 2"),sent);
    }

    @Test void transferredPlayerReceivesNoUpdatesFromTheOldWorld() {
        var updates = new PageUpdateQueue();
        var world = new ArrayDeque<Runnable>();
        var active = new java.util.concurrent.atomic.AtomicReference<>("hub");
        updates.enqueue(world::add, () -> "hub".equals(active.get()), () -> fail("old world wrote a UI packet"));
        active.set("housing");
        world.remove().run();
    }
}
