package com.hexvane.eterniamod.ui;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ChoicePageLoadTest {
    @Test void queueRejectionReadFailureAndInvalidRowsCanAllBeRetried() {
        var world = new ArrayDeque<Runnable>();
        var attempts = new AtomicInteger();
        var results = new ArrayList<List<ChoicePage.Choice>>();
        var failures = new ArrayList<Throwable>();
        var choice = new ChoicePage.Choice("My plot", "Visit", (ref, store) -> {});
        Runnable load = () -> ChoicePage.ListLoader.load(() -> switch (attempts.incrementAndGet()) {
            case 1 -> throw new RejectedExecutionException();
            case 2 -> CompletableFuture.failedFuture(new IllegalStateException("read failed"));
            default -> CompletableFuture.completedFuture(attempts.get());
        }, attempt -> {
            if (attempt == 3) throw new IllegalArgumentException("invalid row");
            return List.of(choice);
        }, world::add, () -> true, (rows, failure) -> {
            results.add(rows);
            failures.add(failure);
        });
        for (int i = 0; i < 4; i++) {
            load.run();
            assertEquals(i, results.size());
            world.remove().run();
        }
        assertEquals(List.of(List.of(), List.of(), List.of(), List.of(choice)), results);
        assertTrue(failures.subList(0, 3).stream().allMatch(java.util.Objects::nonNull));
        assertNull(failures.getLast());
    }

    @Test void leavingBeforeWorldCallbackDiscardsTheResult() {
        var world = new ArrayDeque<Runnable>();
        var active = new AtomicBoolean(true);
        var read = new CompletableFuture<String>();
        var renders = new AtomicInteger();
        ChoicePage.ListLoader.load(() -> read, value -> {
            renders.incrementAndGet();
            return List.of();
        }, world::add, active::get, (rows, failure) -> renders.incrementAndGet());
        read.complete("ready");
        active.set(false);
        world.remove().run();
        assertEquals(0, renders.get());
    }
}
