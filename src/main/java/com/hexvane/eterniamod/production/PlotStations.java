package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import java.util.*;

/** Membership follows placement, even before the world's blocks have loaded. */
final class PlotStations {
    private record Placement(UUID plot, String world, String owner) {}
    private final Map<Station,Placement> membership = new HashMap<>();
    private final Groups<UUID> plots = new Groups<>();
    private final Groups<String> worlds = new Groups<>(), owners = new Groups<>();

    synchronized void assign(Station station, UUID plot) {
        var next = plot == null ? null : new Placement(plot, station.row.world, station.row.owner);
        var old = membership.get(station);
        if (Objects.equals(old, next)) return;
        plots.move(station, old == null ? null : old.plot(), next == null ? null : next.plot());
        worlds.move(station, old == null ? null : old.world(), next == null ? null : next.world());
        owners.move(station, old == null ? null : old.owner(), next == null ? null : next.owner());
        if (next == null) membership.remove(station); else membership.put(station, next);
    }

    synchronized List<Station> stationsOf(UUID plot) { return plots.get(plot); }
    synchronized List<Station> inWorld(String world) { return worlds.get(world); }
    synchronized List<Station> forOwner(String owner) { return owners.get(owner); }

    /** Build once on first read after a change. Boot can insert a whole world without repeated copies. */
    private static final class Groups<K> {
        private final Map<K,LinkedHashSet<Station>> members = new HashMap<>();
        private final Map<K,List<Station>> snapshots = new HashMap<>();
        void move(Station station, K from, K to) {
            if (Objects.equals(from,to)) return;
            if (from != null) {
                var previous = members.get(from);
                previous.remove(station);
                if (previous.isEmpty()) members.remove(from);
                snapshots.remove(from);
            }
            if (to != null) {
                members.computeIfAbsent(to, ignored -> new LinkedHashSet<>()).add(station);
                snapshots.remove(to);
            }
        }
        List<Station> get(K key) {
            var group = members.get(key);
            return group == null ? List.of() : snapshots.computeIfAbsent(key, ignored -> List.copyOf(group));
        }
    }
}
