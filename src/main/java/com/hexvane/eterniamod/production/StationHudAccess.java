package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingAccess;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** World threads request tracker access. The worker reads committed records and publishes the next display snapshot. */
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
        for (var visitor : visitors) {
            if (Thread.currentThread().isInterrupted()) return;
            if (HousingAccess.canTrackStationsNow(services, visitor.owner, visitor.plot, visitor.player)) allowed.add(visitor);
        }
        snapshot = new Snapshot(Set.copyOf(allowed), System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
    }
}
