package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hypixel.hytale.server.core.universe.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public final class InactivePlotWorker implements AutoCloseable {
    private static final WorkerPools.Key<ScheduledExecutorService> TIMER = WorkerPools.worldTimer("eternia-inactive-plots");
    private final EterniaModPlugin plugin;
    private ScheduledFuture<?> poll;
    private volatile boolean closed;
    private Iterator<HousingService.Property> candidates = Collections.emptyIterator();
    private Instant nextSweep = Instant.MIN;

    public InactivePlotWorker(EterniaModPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        poll = TIMER.get().scheduleWithFixedDelay(this::review, 1, 1, TimeUnit.MINUTES);
    }

    public void review() {
        try {
            var services = plugin.getServices();
            if (!candidates.hasNext()) {
                Instant now = Instant.now();
                if (now.isBefore(nextSweep)) return;
                candidates = services.housing().properties().iterator();
                nextSweep = now.plus(Duration.ofHours(6));
            }
            for (int i = 0; i < 32 && !closed && candidates.hasNext(); i++) {
                var property = candidates.next();
                if (property.location() == null || property.slot().state() != HousingService.State.ACTIVE) continue;
                UUID id = property.slot().propertyId();
                var due = InactivePlots.review(services, id, online());
                if (due.isEmpty()) continue;
                var world = Universe.get().getWorld(property.location().worldId());
                if (world == null) continue;
                plugin.getRelocation().packAutomatically(world, id, UUID.randomUUID(), () -> {
                    if (closed || !due.equals(InactivePlots.review(services, id, online())))
                        throw new IllegalStateException("Plot activity changed before packing");
                });
                return;
            }
        } catch (RuntimeException e) {
            plugin.getLogger().atWarning().withCause(e).log("Could not review an inactive plot");
        }
    }

    private static Set<UUID> online() {
        return Universe.get().getPlayers().stream().map(PlayerRef::getUuid).collect(Collectors.toUnmodifiableSet());
    }

    @Override public void close() {
        closed = true;
        if (poll != null) poll.cancel(false);
    }
}
