package com.hexvane.eterniamod.runtime;

import java.util.ArrayDeque;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RandomTravelQueueTest {
    @Test void expiredWorldCallbackCannotMoveThePlayerLater() {
        var world = new ArrayDeque<Runnable>();
        var gate = new CompletableFuture<Boolean>();
        var result = RandomTeleport.queuedMove(world::add, () -> fail("move after refund"),gate);
        gate.complete(false);
        assertFalse(result.join());
        world.remove().run();
    }
    @Test void expiryCannotRefundAnAlreadyStartedMove() {
        var gate = new CompletableFuture<Boolean>();
        assertTrue(RandomTeleport.queuedMove(Runnable::run, () -> {
            assertFalse(gate.complete(false));
            return true;
        },gate).join());
    }
    @Test void closedWorldDoesNotChargeForAMove() {
        assertFalse(RandomTeleport.queuedMove(r -> { throw new RejectedExecutionException(); },
            () -> fail("closed world"),new CompletableFuture<>()).join());
    }
}
