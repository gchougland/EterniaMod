package com.hexvane.eterniamod.domain;

import com.google.gson.Gson;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SeasonCrownsTest {
    @Test void bothTracksPayTheWalletOnceAndCanBeEarnedAgainAfterPersonalReset() throws Exception {
        var services = new EterniaServices(new InMemoryStore());
        var player = UUID.randomUUID();
        var seasons = services.seasons();
        SeasonService.Definition pass;
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream(
                "/Server/EterniaMod/Seasons/foundations.json")), StandardCharsets.UTF_8)) {
            pass = new Gson().fromJson(reader, SeasonService.Definition.class);
        }
        seasons.register(pass);
        var free = crown(pass, SeasonService.Track.FREE);
        var paid = crown(pass, SeasonService.Track.PAID);
        for (int run = 0; run < 2; run++) {
            services.welcomePlayer(player, "CrownTester");
            seasons.select(player, pass.id());
            assertTrue(seasons.claimedRewards(player, pass).isEmpty());
            assertThrows(DomainException.class, () -> seasons.claimReward(player, pass.id(), free.track(), free.level(), free.index()));
            seasons.recordActivity(new SeasonService.Activity(UUID.randomUUID(), player, SeasonService.ActivityKind.INTEGRATION,
                "test", 1, pass.thresholds().getLast(), "crowns-test-" + run, true));
            assertThrows(DomainException.class, () -> seasons.claimReward(player, pass.id(), paid.track(), paid.level(), paid.index()));
            services.ownership().grant(new OwnershipService.GrantRequest("paid-test", Owner.player(player),
                SeasonService.paidEntitlementId(pass.id()), OwnershipService.Kind.UNLOCK, 1, null));
            for (var reward : List.of(free, paid, free, paid)) {
                seasons.claimReward(player, pass.id(), reward.track(), reward.level(), reward.index());
                assertTrue(seasons.isClaimed(player, pass.id(), reward.track(), reward.level(), reward.index()));
            }
            assertEquals(Set.of(free, paid), seasons.claimedRewards(player, pass));
            assertEquals(free.quantity() + paid.quantity(), services.premium().balance(player).available());
            assertFalse(services.ownership().owns(Owner.player(player), PremiumService.CROWNS));
            if (run == 0) {
                PlayerReset.queue(services, "CrownTester", "staff");
                PlayerReset.finish(services, player, Set.of());
            }
        }
    }

    private static SeasonService.Reward crown(SeasonService.Definition pass, SeasonService.Track track) {
        return pass.rewards().stream().filter(r -> r.track() == track && PremiumService.CROWNS.equals(r.contentId()))
            .findFirst().orElseThrow();
    }
}
