package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class StarterPetsTest {
    @Test void playerGetsOneOfEachAndCanSummonThemAfterRejoining(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        services.welcomeAccount(player, "Mira");
        services.welcomeAccount(player, "Mira");
        for (String name : List.of("bunny", "mouse", "squirrel")) {
            String id = "eternia:pet/" + name;
            var card = PetMenu.load(services, player).cards().stream()
                .filter(c -> c.contentId().equals(id)).findFirst().orElseThrow();
            assertEquals(PetMenu.State.READY, card.state());
            assertEquals("Starter pet", card.source());
            assertEquals(1, services.ownership().grants(Owner.player(player)).stream()
                .filter(g -> g.contentId().equals(id)).mapToLong(g -> g.quantity()).sum());
            PetMenu.act(services, player, "petmenu_summon:" + id);
            assertEquals(id, PetMenu.load(services, player).follower().orElseThrow().contentId());
            PetMenu.act(services, player, "petmenu_dismiss:" + id);
        }
    }
}
