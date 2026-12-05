package com.hexvane.eterniamod.setup;

import com.hexvane.eterniamod.domain.TutorialService;
import com.hexvane.eterniamod.tutorial.HubDialogue;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Shortest round trip from the guide through the placed desks, measured across the ground. */
final class HubTour {
    private final List<String> stops;
    private final double[][] distances;
    private List<String> best;
    private double length = Double.POSITIVE_INFINITY;

    static List<String> route(List<ManagedHubRegistry.Entry> entries) {
        var positions = new HashMap<String, ManagedHubRegistry.Pose>();
        // Keep pending stops on the itinerary, but use an available desk when a role has duplicates.
        entries.stream().sorted(Comparator.comparing((ManagedHubRegistry.Entry entry) -> entry.state() != ManagedHubRegistry.State.ACTIVE)
            .thenComparing(ManagedHubRegistry.Entry::id)).forEach(entry ->
            HubNpcIdentity.forRole(entry.role()).ifPresent(identity ->
                positions.putIfAbsent(HubDialogue.npcKey(identity), entry.pose())));
        var stops = TutorialService.TOWNSPEOPLE.stream().filter(positions::containsKey).toList();
        if (stops.isEmpty()) return TutorialService.TOWNSPEOPLE;
        if (!positions.containsKey(TutorialService.GUIDE) || stops.size() < 3) return stops;
        var points = new ArrayList<>(stops);
        points.add(TutorialService.GUIDE);
        var distances = new double[points.size()][points.size()];
        for (int i = 0; i < points.size(); i++) {
            var a = positions.get(points.get(i));
            for (int j = 0; j < i; j++) {
                var b = positions.get(points.get(j));
                distances[i][j] = distances[j][i] = Math.hypot(a.x() - b.x(), a.z() - b.z());
            }
        }
        var tour = new HubTour(stops, distances);
        tour.visit(stops.size(), 0, 0, new ArrayList<>());
        return tour.best;
    }

    private HubTour(List<String> stops, double[][] distances) {
        this.stops = stops;
        this.distances = distances;
        this.best = stops;
    }

    private void visit(int previous, int visited, double distance, List<String> path) {
        if (distance >= length) return;
        if (path.size() == stops.size()) {
            double roundTrip = distance + distances[previous][stops.size()];
            if (roundTrip < length) {
                length = roundTrip;
                best = List.copyOf(path);
            }
            return;
        }
        for (int i = 0; i < stops.size(); i++) {
            int bit = 1 << i;
            if ((visited & bit) != 0) continue;
            path.add(stops.get(i));
            visit(i, visited | bit, distance + distances[previous][i], path);
            path.removeLast();
        }
    }
}
