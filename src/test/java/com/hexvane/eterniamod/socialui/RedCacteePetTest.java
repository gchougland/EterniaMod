package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import com.hexvane.eterniamod.ui.ContentImages;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RedCacteePetTest {
    @Test void freeBetaClaimUnlocksExactlyOneSummonablePet(@TempDir Path data) {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        services.welcomePlayer(player, "Mira");
        String content = "eternia:pet/red_cactee";
        String pass = SeasonService.BETA_PASS;
        var locked = PetMenu.load(services, player).cards().stream().filter(c -> c.contentId().equals(content)).findFirst().orElseThrow();
        assertEquals(PetMenu.State.LOCKED, locked.state());
        assertEquals("Beta Playtest", locked.source());
        assertFalse(locked.store());
        assertTrue(ContentImages.path(content, false).endsWith("pet/red_cactee/icon.png"));
        assertNotNull(getClass().getResource("/Common/UI/Custom/EterniaMod/Catalog/pet/red_cactee/silhouette.png"));
        var reward = new SeasonService.Reward(SeasonService.Track.FREE, 1, 0, content, OwnershipService.Kind.QUANTITY, 1);
        services.seasons().register(new SeasonService.Definition(pass, "Beta", LongStream.rangeClosed(1, 25).boxed().toList(),
            List.of(reward), List.of()));
        services.seasons().select(player, pass);
        services.seasons().recordActivity(new SeasonService.Activity(UUID.randomUUID(), player, SeasonService.ActivityKind.MINE,
            "ore", 1, 1, "mine:beta-pet", true));
        services.seasons().claimReward(player, pass, reward.track(), 1, 0);
        PetMenu.act(services, player, "petmenu_summon:" + content);
        var pet = PetMenu.load(services, player).follower().orElseThrow();
        assertEquals(content, pet.contentId());
        PetMenu.act(services, player, "petmenu_dismiss:" + content);
        PetMenu.act(services, player, "petmenu_summon:" + content);
        assertEquals(pet.petId(), PetMenu.load(services, player).follower().orElseThrow().petId());
        assertEquals(1, services.collection().pets(Owner.player(player)).size());
    }
}
