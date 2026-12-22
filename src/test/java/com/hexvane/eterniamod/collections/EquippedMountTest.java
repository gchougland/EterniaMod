package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EquippedMountTest {
    @Test void journalSelectionSurvivesReopeningAndChecksCurrentOwnership() {
        var store = new InMemoryStore();
        var services = new EterniaServices(store);
        var player = UUID.randomUUID();
        services.welcomePlayer(player, "Rider");
        var collection = services.collection();
        assertThrows(DomainException.class, () -> collection.mountForRide(player, null));
        for (String horse : java.util.List.of("eternia:mount/horse", "eternia:mount/pony")) {
            collection.register(new CollectionService.Definition(horse, "Horse", CollectionService.Kind.MOUNT, "", "Horse"));
            assertThrows(DomainException.class, () -> collection.mountForRide(player, horse));
            services.ownership().grant(new OwnershipService.GrantRequest(horse, Owner.player(player), horse, OwnershipService.Kind.UNLOCK, 1, null));
            assertEquals(horse, collection.mountForRide(player, horse).id());
            assertEquals(horse, new EterniaServices(store).collection().mountForRide(player, null).id());
        }
        services.ownership().revokeSource("eternia:mount/pony");
        assertThrows(DomainException.class, () -> collection.mountForRide(player, null));
    }

    @Test void theHorseIsRiddenUntilAnotherMountIsChosen() {
        var services = new EterniaServices(new InMemoryStore());
        var player = UUID.randomUUID();
        services.welcomePlayer(player, "Rider");
        var collection = services.collection();
        String horse = "eternia:mount/horse", fafnir = "eternia:mount/fafnir";
        for (String mount : java.util.List.of(horse, fafnir)) {
            collection.register(new CollectionService.Definition(mount, "Mount", CollectionService.Kind.MOUNT, "", "Horse"));
            services.ownership().grant(new OwnershipService.GrantRequest(mount, Owner.player(player), mount, OwnershipService.Kind.UNLOCK, 1, null));
        }
        assertEquals(horse, collection.mountForRide(player, null).id());
        assertEquals("", collection.selection(player).mount());
        assertEquals(fafnir, collection.mountForRide(player, fafnir).id());
        assertEquals(fafnir, collection.mountForRide(player, null).id());
    }
}
