package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HatwormPetTest {
    @Test void aGrantedHatwormCanBeSummonedAndDismissedFromThePetMenu(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        var owner = Owner.player(player);
        String content = "eternia:pet/hatworm";
        services.accounts().recordAuthenticatedLogin(player, "Mira");
        assertThrows(IllegalArgumentException.class, () -> PetMenu.act(services, player, "petmenu_summon:" + content));
        services.ownership().grant(new OwnershipService.GrantRequest("staff:hatworm", owner, content,
            OwnershipService.Kind.QUANTITY, 1, null));
        PetMenu.act(services, player, "petmenu_summon:" + content);
        var pet = services.collection().pets(owner).getFirst();
        assertEquals(content, pet.contentId());
        assertEquals("FOLLOWER", pet.assignment());
        PetMenu.act(services, player, "petmenu_dismiss:" + content);
        assertEquals("UNASSIGNED", services.collection().pets(owner).getFirst().assignment());
    }
}
