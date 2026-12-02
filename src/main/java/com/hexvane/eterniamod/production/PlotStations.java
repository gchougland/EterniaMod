package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Tracks placed stations even before their world loads and their block positions become available. */
final class PlotStations {
    private final Map<Station, UUID> membership = new HashMap<>();
    private final Map<UUID, LinkedHashSet<Station>> byPlot = new HashMap<>();

    synchronized void assign(Station station, UUID plot) {
        UUID old = membership.get(station);
        if (Objects.equals(old, plot)) return;
        if (old != null) {
            var previous = byPlot.get(old);
            previous.remove(station);
            if (previous.isEmpty()) byPlot.remove(old);
            membership.remove(station);
        }
        if (plot != null) {
            byPlot.computeIfAbsent(plot, ignored -> new LinkedHashSet<>()).add(station);
            membership.put(station, plot);
        }
    }

    synchronized List<Station> stationsOf(UUID plot) {
        var placed = byPlot.get(plot);
        return placed == null ? List.of() : List.copyOf(placed);
    }
}
