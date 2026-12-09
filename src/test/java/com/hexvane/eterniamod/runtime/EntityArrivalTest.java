package com.hexvane.eterniamod.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EntityArrivalTest {
    private record Entity(String id, double distanceSquared, boolean player) {}
    private static Entity at(String id, double distance) { return new Entity(id, distance * distance, false); }

    /** One tick: asks the gate about every entity still waiting, in the order given, and returns those admitted. */
    private static List<Entity> tick(EntityArrival.Gate gate, List<Entity> waiting, int budget) {
        gate.startTick(budget);
        var admitted = new ArrayList<Entity>();
        for (var entity : waiting) if (gate.admit(entity.distanceSquared(), entity.player())) admitted.add(entity);
        waiting.removeAll(admitted);
        return admitted;
    }

    @Test void nothingIsHeldBackWithinTheBudget() {
        var waiting = new ArrayList<>(List.of(at("a", 5), at("b", 50)));
        assertEquals(2, tick(new EntityArrival.Gate(), waiting, 2).size());
        assertTrue(waiting.isEmpty());
    }

    @Test void afterTheFirstTickTheNearestArriveFirstAndPlayersSkipTheQueue() {
        var gate = new EntityArrival.Gate();
        var waiting = new ArrayList<>(List.of(at("far", 90), at("farther", 120), at("middle", 20), at("near", 3), at("far2", 100)));
        tick(gate, waiting, 2); // nothing known yet: the first two asked about arrive
        waiting.add(new Entity("player", 200 * 200, true));
        var second = tick(gate, waiting, 2);
        assertEquals(List.of("middle", "near"), second.stream().map(Entity::id).toList(), "the nearest of those held back");
        var third = tick(gate, waiting, 2);
        assertTrue(third.stream().anyMatch(e -> e.id().equals("player")), "a player arrives whatever the distance");
    }

    @Test void aCrowdedAreaArrivesOverManyTicksNearestFirstAndEveryoneGetsThere() {
        // About the town square at the Hub arrival: 3,200 decorations, asked about in a scattered order.
        var waiting = new ArrayList<Entity>();
        for (int i = 0; i < 3200; i++) waiting.add(new Entity("deco" + i, (i * 37) % 200 + i * 1e-6, false));
        var gate = new EntityArrival.Gate();
        int ticks = 0;
        while (!waiting.isEmpty()) {
            var admitted = tick(gate, waiting, EntityArrival.BUDGET_PER_TICK);
            assertTrue(admitted.size() <= EntityArrival.BUDGET_PER_TICK, "never more than the budget in one tick");
            assertFalse(admitted.isEmpty(), "every tick brings some");
            if (ticks > 0 && !waiting.isEmpty()) {
                double worstSent = admitted.stream().mapToDouble(Entity::distanceSquared).max().orElseThrow();
                double nearestLeft = waiting.stream().mapToDouble(Entity::distanceSquared).min().orElseThrow();
                assertTrue(worstSent <= nearestLeft, "what arrives is nearer than anything still waiting");
            }
            ticks++;
            assertTrue(ticks < 200, "it finishes");
        }
        assertEquals(80, ticks, "3,200 at 40 a tick");
    }
}
