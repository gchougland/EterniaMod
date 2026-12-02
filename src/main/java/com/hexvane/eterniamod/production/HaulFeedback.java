package com.hexvane.eterniamod.production;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.ObjLongConsumer;

/** Timing and session checks for the visible part of a credited station collection. */
final class HaulFeedback {
    private HaulFeedback() {}

    static long interval(int index, int count) {
        return index == 0 ? 0 : Math.round(170 - 115.0 * (index - 1) / Math.max(1, count - 2));
    }

    /** Called on the world thread. Only the world callback may inspect the entity reference. */
    static void deliver(long delay, ObjLongConsumer<Runnable> schedule, Executor world,
                        BooleanSupplier sameWorld, BooleanSupplier currentEntity, Runnable work) {
        Runnable show = () -> { if (sameWorld.getAsBoolean() && currentEntity.getAsBoolean()) work.run(); };
        if (delay == 0) show.run();
        else schedule.accept(() -> { if (sameWorld.getAsBoolean()) world.execute(show); }, delay);
    }
}
