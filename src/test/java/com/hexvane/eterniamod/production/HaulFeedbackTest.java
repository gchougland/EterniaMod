package com.hexvane.eterniamod.production;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HaulFeedbackTest {
    @Test void firstPieceShowsOnTheClickAndLaterPiecesStopOnTransfer() {
        var timer = new ArrayDeque<Runnable>();
        var world = new ArrayDeque<Runnable>();
        var here = new AtomicBoolean(true);
        var current = new AtomicBoolean(true);
        var seen = new AtomicInteger();
        for (int i = 0; i < 3; i++)
            HaulFeedback.deliver(HaulFeedback.interval(i, 3), (r, ms) -> timer.add(r), world::add,
                here::get, current::get, seen::incrementAndGet);
        assertEquals(1, seen.get());
        assertEquals(2, timer.size());
        assertTrue(world.isEmpty());
        timer.remove().run();
        here.set(false);
        timer.remove().run();
        assertEquals(1, world.size());
        world.remove().run();
        assertEquals(1, seen.get());
        here.set(true);
        HaulFeedback.deliver(350, (r, ms) -> timer.add(r), world::add, here::get, current::get, seen::incrementAndGet);
        timer.remove().run();
        current.set(false);
        world.remove().run();
        assertEquals(1, seen.get());
    }
}
