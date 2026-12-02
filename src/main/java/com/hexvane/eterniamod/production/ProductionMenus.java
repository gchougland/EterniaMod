package com.hexvane.eterniamod.production;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Only the current menu for a player can refresh, including work already in a world's queue. */
final class ProductionMenus {
    private record Menu(Object page, Executor world, BooleanSupplier current, Runnable refresh, AtomicBoolean pending) {}
    private final ConcurrentHashMap<UUID, Menu> open = new ConcurrentHashMap<>();
    private boolean closed;

    synchronized void register(UUID player, Object page, Executor world, BooleanSupplier current, Runnable refresh) {
        if (!closed) open.put(player, new Menu(page, world, current, refresh, new AtomicBoolean()));
    }

    void dismiss(UUID player, Object page) {
        open.computeIfPresent(player, (id, menu) -> menu.page == page ? null : menu);
    }

    void tick() {
        open.forEach((player, menu) -> {
            if (!menu.current.getAsBoolean()) { open.remove(player, menu); return; }
            if (!menu.pending.compareAndSet(false, true)) return;
            try {
                menu.world.execute(() -> {
                    try {
                        if (open.get(player) != menu) return;
                        if (menu.current.getAsBoolean()) menu.refresh.run();
                        else open.remove(player, menu);
                    } finally { menu.pending.set(false); }
                });
            } catch (RejectedExecutionException stopped) { open.remove(player, menu); }
            catch (RuntimeException failure) { menu.pending.set(false); throw failure; }
        });
    }

    synchronized void close() { closed = true; open.clear(); }
}
