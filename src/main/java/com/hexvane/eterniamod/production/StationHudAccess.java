package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.GuildService;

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

    /** How long one visitor's answer is reused before storage is asked again. Display only: every station action is
     * authorized again on the worker, so a change in access shows here within this time. */
    static final long ANSWER_SECONDS = 30;
    private record Answer(boolean allowed, long until) {}

    private Set<Visitor> requested = new HashSet<>();
    private volatile Snapshot snapshot = new Snapshot(Set.of(), 0);
    /** Worker thread only. */
    private final java.util.Map<Visitor, Answer> answers = new java.util.HashMap<>();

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
        long now = System.nanoTime();
        var allowed = new HashSet<Visitor>();
        var unknown = new java.util.ArrayList<Visitor>();
        for (var v : visitors) {
            var known = answers.get(v);
            if (known != null && known.until - now > 0) { if (known.allowed) allowed.add(v); }
            else unknown.add(v);
        }
        // Forget visitors who have left, so the table only holds people near a station now.
        answers.keySet().retainAll(visitors);
        long until = now + TimeUnit.SECONDS.toNanos(ANSWER_SECONDS);
        // Limit each transaction's hold on the shared database lock, even in a crowded world.
        var it = unknown.iterator();
        while (it.hasNext() && !Thread.currentThread().isInterrupted()) {
            services.batch(() -> {
                for (int n = 0; n < 16 && it.hasNext(); n++) {
                    var v = it.next();
                    boolean may = HousingAccess.canManageStations(services, v.owner, v.plot, v.player)
                        || v.owner.kind() == Owner.Kind.GUILD && (
                            HousingAccess.canUseStation(services, v.owner, v.plot, v.player, GuildService.BOOST_STATIONS)
                            || HousingAccess.canUseStation(services, v.owner, v.plot, v.player, GuildService.COLLECT_STATIONS));
                    answers.put(v, new Answer(may, until));
                    if (may) allowed.add(v);
                }
                return null;
            });
        }
        snapshot = new Snapshot(Set.copyOf(allowed), System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
    }
}
