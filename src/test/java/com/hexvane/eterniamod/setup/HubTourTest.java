package com.hexvane.eterniamod.setup;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.TutorialService;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.tutorial.HubDialogue;
import com.hexvane.eterniamod.tutorial.TutorialStep;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubTourTest {
    @Test void journalAndDirectionsFollowTheSameRoundTripThroughAllSevenHubDesks() {
        // Local Hub placement snapshot. The route may run in either direction around town.
        var route = HubTour.route(List.of(
            desk(HubNpcIdentity.GREETER, -324, -231), desk(HubNpcIdentity.RULES, -365, -251),
            desk(HubNpcIdentity.GATEHOUSE, -336, -228), desk(HubNpcIdentity.HOUSING, -354, -222),
            desk(HubNpcIdentity.MINIGAME, -381, -267), desk(HubNpcIdentity.GUILD, -356, -316),
            desk(HubNpcIdentity.STORE, -316, -312), desk(HubNpcIdentity.SHOP, -291, -282)));
        var shortest = List.of("gatehouse", "housing", "rules", "minigame", "guild", "store", "shop");
        assertEquals(shortest, route.getFirst().equals("gatehouse") ? route : route.reversed());

        var tutorial = new EterniaServices(new InMemoryStore(), Clock.systemUTC(), UUID::randomUUID).tutorial();
        var player = UUID.randomUUID();
        var state = tutorial.meet(player, TutorialService.GUIDE, route).state();
        for (int i = 0; i < route.size(); i++) {
            var remaining = HubDialogue.optionalQuests(state, route);
            assertEquals(route.subList(i, route.size()), remaining.stream().map(HubDialogue.OptionalQuest::npc).toList());
            assertEquals(new TutorialStep(TutorialStep.Kind.MEET_NPC, route.get(i), i + 2, 9),
                TutorialStep.tracked(state, route));
            state = tutorial.meet(player, route.get(i), route).state();
        }
        assertEquals(new TutorialStep(TutorialStep.Kind.RETURN_GUIDE, TutorialService.GUIDE, 9, 9),
            TutorialStep.tracked(state, route));
        state = tutorial.meet(player, TutorialService.GUIDE, route).state();
        assertTrue(state.finished());
        assertNull(TutorialStep.tracked(state, route));
    }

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
