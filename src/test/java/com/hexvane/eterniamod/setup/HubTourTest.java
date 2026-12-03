package com.hexvane.eterniamod.setup;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HubTourTest {
    @Test void returnsToGuideWithoutCrossingTheSquareAndAdaptsWhenDesksMove() {
        var guide = desk(HubNpcIdentity.GREETER, 0, 0);
        var rules = desk(HubNpcIdentity.RULES, 10, 0);
        var housing = desk(HubNpcIdentity.HOUSING, 0, 10);
        var gate = desk(HubNpcIdentity.GATEHOUSE, 10, 10);
        assertEquals(List.of("rules", "gatehouse", "housing"), HubTour.route(List.of(guide, housing, gate, rules)));
        assertEquals(List.of("rules", "housing", "gatehouse"), HubTour.route(List.of(guide, rules,
            desk(HubNpcIdentity.HOUSING, 10, 10), desk(HubNpcIdentity.GATEHOUSE, 0, 10))));
        assertEquals(List.of("rules", "housing"), HubTour.route(List.of(rules, housing)));
    }

    private static ManagedHubRegistry.Entry desk(HubNpcIdentity who, int x, int z) {
        return new ManagedHubRegistry.Entry(UUID.randomUUID(), ManagedHubRegistry.Kind.NPC, "hub", who.role(),
            new ManagedHubRegistry.Pose(x, 70, z, 0), null, ManagedHubRegistry.State.ACTIVE, 1, UUID.randomUUID());
    }
}
