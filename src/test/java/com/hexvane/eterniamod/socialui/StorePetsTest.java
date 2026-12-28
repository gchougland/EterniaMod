package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import com.hexvane.eterniamod.ui.ContentImages;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** The Baby Crystal Golem, the Raccoon and the Royal Palanquin are sold once each for 750 Crowns. */
class StorePetsTest {
    private static PremiumService.Item listing(EterniaServices services, String id) {
        return services.premium().listed().stream().filter(i -> i.id().equals("eternia:store/" + id)).findFirst().orElseThrow();
    }
    private static void buyOnce(EterniaServices services, UUID player, String id) {
        var item = listing(services, id);
        assertEquals(750, item.price());
        long before = services.premium().balance(player).available();
        services.premium().purchase(player, item.id(), item.revision(), 750, id);
        assertEquals(before - 750, services.premium().balance(player).available());
        assertThrows(DomainException.class, () -> services.premium().purchase(player, item.id(), item.revision(), 750, id + ":again"));
    }

    @Test void bothPetsAreBoughtOnceAndFollowTheirOwner(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        services.welcomePlayer(player, "Mira");
        services.premium().creditLocalExample(player, 3000, "local-playground:store-pets");
        for (String id : List.of("baby_crystal_golem", "raccoon")) {
            String content = "eternia:pet/" + id;
            var card = PetMenu.load(services, player).cards().stream().filter(c -> c.contentId().equals(content)).findFirst().orElseThrow();
            assertEquals(PetMenu.State.LOCKED, card.state());
            assertTrue(card.store());
            assertFalse(card.description().isEmpty());
            assertTrue(ContentImages.path(content, false).endsWith("pet/" + id + "/icon.png"));
            assertNotNull(getClass().getResource("/Common/UI/Custom/EterniaMod/Catalog/pet/" + id + "/silhouette.png"));
            buyOnce(services, player, id);
            PetMenu.act(services, player, "petmenu_summon:" + content);
            assertEquals(content, PetMenu.load(services, player).follower().orElseThrow().contentId());
        }
    }
    @Test void thePalanquinIsBoughtOnceAndRidden(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        services.welcomePlayer(player, "Mira");
        services.premium().creditLocalExample(player, 1000, "local-playground:palanquin");
        assertFalse(services.ownership().owns(Owner.player(player), "eternia:mount/royal_litter"));
        buyOnce(services, player, "royal_litter");
        assertTrue(services.ownership().owns(Owner.player(player), "eternia:mount/royal_litter"));
        assertEquals("Mounts", listing(services, "royal_litter").category());
    }
}
