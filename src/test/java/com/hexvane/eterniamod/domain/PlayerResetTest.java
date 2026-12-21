package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PlayerResetTest {
    @Test void freshStartInMemory() { verifyReset(new InMemoryStore()); }

    @Test void freshStartOnPostgres() {
        String url = System.getenv("ETERNIA_TEST_DATABASE_URL");
        assumeTrue(url != null && "true".equals(System.getenv("ETERNIA_TEST_DATABASE_ALLOW_WRITES")));
        var data = new PGSimpleDataSource();
        data.setUrl(url);
        data.setUser(System.getenv("ETERNIA_TEST_DATABASE_USER"));
        data.setPassword(System.getenv("ETERNIA_TEST_DATABASE_PASSWORD"));
        var db = new JdbcStore(data);
        db.migrate();
        verifyReset(db);
    }

    private void verifyReset(TransactionalStore db) {
        var services = new EterniaServices(db);
        UUID player = UUID.randomUUID(), neighbor = UUID.randomUUID();
        String name = "Reset" + player.toString().substring(0, 8);
        String item = "eternia:test/" + player;
        var owner = Owner.player(player);
        assertTrue(services.welcomePlayer(player, name));
        assertTrue(services.welcomePlayer(neighbor, "Other" + name));
        services.playtest().recordAlphaTester(player, name);
        services.playtest().grantStartingAllowance(player, 1000, 50);
        services.premium().register(new PremiumService.Item(item, 1, "Fixture", "Fixture item", "Test", 100,
            List.of(new CommerceService.Benefit(item, OwnershipService.Kind.UNLOCK, 1, false))));
        services.premium().purchase(player, item, 1, 100, "first");
        services.accounts().markIntroduced(player);
        services.accounts().markIntroduced(neighbor);
        assertFalse(services.accounts().betaNoticeReadNow(player));
        assertTrue(services.accounts().markBetaNoticeRead(player));
        assertFalse(services.accounts().markBetaNoticeRead(player));
        services.welcomePlayer(player, name);
        assertTrue(services.accounts().betaNoticeReadNow(player), "Logging in again must keep the notice read");
        services.economy().transfer(owner, Owner.player(neighbor), 10, "gift:" + player);
        assertThrows(IllegalArgumentException.class, () -> PlayerReset.queue(services, name.substring(0, 3), "staff"));
        assertThrows(IllegalArgumentException.class, () -> PlayerReset.queue(services, player.toString(), "staff"));
        assertEquals(player, PlayerReset.queue(services, name.toUpperCase(Locale.ROOT), "staff"));
        PlayerReset.queue(services, name, "staff");
        var fresh = new EterniaServices(db);
        assertTrue(PlayerReset.pending(fresh).contains(player));
        PlayerReset.finish(fresh, player, Set.of());
        assertFalse(PlayerReset.pending(fresh).contains(player));
        assertFalse(fresh.accounts().find(player).isPresent());
        assertTrue(fresh.accounts().find(neighbor).orElseThrow().introduced());
        assertEquals(EconomyService.STARTING_COINS + 10, fresh.economy().balance(Owner.player(neighbor)).available());
        assertTrue(fresh.ownership().grants(owner).isEmpty());
        assertTrue(fresh.playtest().isAlphaTester(player));
        assertTrue(fresh.welcomePlayer(player, name));
        assertFalse(fresh.accounts().betaNoticeReadNow(player), "A reset player reads the notice again");
        assertTrue(fresh.playtest().grantStartingAllowance(player, 1000, 50));
        assertFalse(fresh.playtest().grantStartingAllowance(player, 1000, 50));
        assertEquals(1000, fresh.premium().balance(player).available());
        assertEquals(EconomyService.STARTING_COINS + 50, fresh.economy().balance(owner).available());
        fresh.premium().purchase(player, item, 1, 100, "first");
        assertEquals(900, fresh.premium().balance(player).available());
    }

    @Test void missingBetaRewardStopsOnlyItsOwnersResetBeforeCleanup() {
        var db = new InMemoryStore();
        var services = new EterniaServices(db);
        UUID player = UUID.randomUUID(), neighbor = UUID.randomUUID();
        services.welcomePlayer(player, "Tester");
        services.welcomePlayer(neighbor, "Neighbor");
        db.transaction(tx -> {
            tx.save(SeasonService.BETA_CLAIMS, "missing", 0, Map.of("owner", Owner.player(player).key()));
            PlayerReset.preflight(tx, neighbor);
            return null;
        });
        PlayerReset.queue(services, "Tester", "staff");
        assertThrows(IllegalStateException.class, () -> db.transaction(tx -> { PlayerReset.preflight(tx, player); return null; }));
        assertThrows(IllegalStateException.class, () -> PlayerReset.finish(services, player, Set.of()));
        assertTrue(PlayerReset.releaseUntouched(services, player));
        assertTrue(services.accounts().find(player).isPresent());
        PlayerReset.queue(services, "Neighbor", "staff");
        PlayerReset.finish(services, neighbor, Set.of());
        assertTrue(services.accounts().find(neighbor).isEmpty());
        assertTrue(services.accounts().find(player).isPresent());
    }

    @Test void ambiguousNameChangesNeitherAccount() {
        var services = new EterniaServices(new InMemoryStore());
        services.welcomePlayer(UUID.randomUUID(), "Tester");
        services.welcomePlayer(UUID.randomUUID(), "TESTER");
        assertThrows(DomainException.class, () -> PlayerReset.queue(services, "tester", "staff"));
        assertTrue(PlayerReset.pending(services).isEmpty());
    }

    @Test void onlyAnUntouchedResetCanBeReleasedWithoutRecovery() {
        var services = new EterniaServices(new InMemoryStore());
        UUID player = UUID.randomUUID();
        services.welcomePlayer(player, "Fixture");
        PlayerReset.queue(services, "Fixture", "staff");
        assertTrue(PlayerReset.releaseUntouched(services, player));
        PlayerReset.queue(services, "Fixture", "staff");
        PlayerReset.prepareStep(services, player, "inventory");
        assertFalse(PlayerReset.releaseUntouched(services, player));
        assertTrue(PlayerReset.pending(services).contains(player));
    }
}
