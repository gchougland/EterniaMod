package com.hexvane.eterniamod.housing.relocation;

import java.util.ArrayDeque;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlotGroundSavesTest {
    @Test void waitsOnlyForThisPlotsQueuedWrites() {
        var saves = new PlotGroundSaves();
        var queued = new ArrayDeque<Runnable>();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        saves.submit(first, queued::add, () -> {});
        assertTrue(saves.ready(second).isDone());
        saves.submit(first, queued::add, () -> {});
        saves.submit(second, queued::add, () -> {});
        var firstReady = saves.ready(first);
        queued.remove().run();
        assertFalse(firstReady.isDone());
        assertFalse(saves.ready(first).isDone());
        queued.remove().run();
        assertTrue(firstReady.isDone());
        assertTrue(saves.ready(first).isDone());
        assertFalse(saves.ready(second).isDone());
        queued.remove().run();
        assertTrue(saves.ready(second).isDone());
    }
}
