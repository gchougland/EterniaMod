package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.domain.CreatorProfiles.Platform;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreatorProfilesTest {
    private final InMemoryStore store = new InMemoryStore();
    private final UUID streamer = UUID.randomUUID(), player = UUID.randomUUID();
    private EterniaServices services;

    @BeforeEach void load() {
        services = new EterniaServices(store, Clock.systemUTC(), UUID::randomUUID);
        services.accounts().recordAuthenticatedLogin(streamer, "Streamer");
        services.accounts().recordAuthenticatedLogin(player, "Player");
        store.transaction(tx -> { tx.save(RankService.NAMESPACE, streamer.toString(), 0, Map.of("streamer", "test")); return null; });
    }

    @Test void onlyCreatorsCanShowAPlatformOrGoLive() {
        var creators = services.creators();
        assertThrows(DomainException.class, () -> creators.choose(player, Platform.TWITCH));
        assertThrows(DomainException.class, () -> creators.toggleLive(player));
        assertFalse(creators.live(player));
        assertEquals(Optional.empty(), creators.platform(player));
        services.ownership().grantCreatorTitle(player);
        creators.choose(player, Platform.YOUTUBE);
        assertEquals(Optional.of(Platform.YOUTUBE), creators.platform(player));
    }

    @Test void thePlatformSurvivesARestartAndLiveDoesNot() {
        var creators = services.creators();
        creators.choose(streamer, Platform.TWITCH);
        assertTrue(creators.toggleLive(streamer));
        assertTrue(creators.live(streamer));
        creators.forget(streamer);
        assertFalse(creators.live(streamer));
        var restarted = new EterniaServices(store, Clock.systemUTC(), UUID::randomUUID).creators();
        assertEquals(Optional.of(Platform.TWITCH), restarted.platform(streamer));
        assertFalse(restarted.live(streamer));
        restarted.choose(streamer, null);
        restarted.forget(streamer);
        assertEquals(Optional.empty(), restarted.platform(streamer));
    }

    @Test void liveTurnsOffWithTheSameCommand() {
        assertTrue(services.creators().toggleLive(streamer));
        assertFalse(services.creators().toggleLive(streamer));
        assertFalse(services.creators().live(streamer));
    }

    @Test void losingTheRankHidesBoth() {
        var creators = services.creators();
        creators.choose(streamer, Platform.TWITCH);
        creators.toggleLive(streamer);
        store.transaction(tx -> { var row = tx.find(RankService.NAMESPACE, streamer.toString()).orElseThrow(); tx.delete(RankService.NAMESPACE, row.key(), row.revision()); return null; });
        creators.forget(streamer);
        assertEquals(Optional.empty(), creators.platform(streamer));
        assertFalse(creators.live(streamer));
    }

    @Test void aResetClearsTheChosenPlatform() {
        services.creators().choose(streamer, Platform.TWITCH);
        PlayerReset.queue(services, "Streamer", "Staff");
        PlayerReset.finish(services, streamer, Set.of());
        assertTrue(store.transaction(tx -> tx.find(CreatorProfiles.NAMESPACE, streamer.toString())).isEmpty());
    }
}
