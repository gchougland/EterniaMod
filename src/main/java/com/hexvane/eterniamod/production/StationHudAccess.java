package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingAccess;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Display only. World threads request identities; only the background worker touches storage. */
final class StationHudAccess {
    record Visitor(Owner owner, UUID plot, UUID player) {}
    private record Snapshot(Set<Visitor> allowed, long expires) {}

    private Set<Visitor> requested = new HashSet<>();
    private volatile Snapshot snapshot = new Snapshot(Set.of(), 0);

    synchronized boolean visible(Visitor visitor) {
        if (!HousingAccess.needsStationAccessCheck(visitor.owner, visitor.player)) return false;
        requested.add(visitor);
        var current = snapshot;
        return current.allowed.contains(visitor) && current.expires - System.nanoTime() > 0;
    }

    void refresh(EterniaServices services) {
        Set<Visitor> visitors;
        synchronized (this) {
            visitors = requested;
            requested = new HashSet<>();
        }
        var allowed = new HashSet<Visitor>();
        // Limit each transaction's hold on the shared database lock, even in a crowded world.
        var it = visitors.iterator();
        while (it.hasNext() && !Thread.currentThread().isInterrupted()) {
            services.batch(() -> {
                for (int n = 0; n < 16 && it.hasNext(); n++) {
                    var v = it.next();
                    if (HousingAccess.canManageStations(services, v.owner, v.plot, v.player)) allowed.add(v);
                }
                return null;
            });
        }
        snapshot = new Snapshot(Set.copyOf(allowed), System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
    }
}
