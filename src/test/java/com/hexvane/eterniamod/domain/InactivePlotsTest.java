package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InactivePlotsTest {
    final InMemoryStore store = new InMemoryStore();
    final DomainInvariantTest.MutableClock clock = new DomainInvariantTest.MutableClock();
    final EterniaServices services = new EterniaServices(store, clock, UUID::randomUUID);

    UUID player(String name) {
        UUID id = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(id, name);
        services.accounts().recordDisconnect(id);
        return id;
    }

    UUID plot(Owner owner) {
        UUID id = UUID.randomUUID();
        services.store().transaction(tx -> tx.save("housing_slot", id.toString(), 0,
            DomainSupport.fields("owner", owner.key(), "property", id, "operation", UUID.randomUUID(), "state", "ACTIVE")));
        return id;
    }

    @Test void reminderSurvivesRestartAndAnArchivedLetterStillGivesTheFullGracePeriod() {
        UUID player = player("Mira");
        UUID first = plot(Owner.player(player)), second = plot(Owner.player(player));
        clock.advance(Duration.ofDays(74));
        assertTrue(InactivePlots.review(services, first, Set.of()).isEmpty());
        assertTrue(services.mail().inbox(player).isEmpty());
        clock.advance(Duration.ofDays(25));
        assertTrue(InactivePlots.review(services, first, Set.of()).isEmpty());
        assertTrue(InactivePlots.review(services, second, Set.of()).isEmpty());
        var letters = services.mail().inbox(player);
        assertEquals(1, letters.size());
        services.mail().archive(player, letters.getFirst().id());
        clock.advance(Duration.ofDays(15));
        var restarted = new EterniaServices(store, clock, UUID::randomUUID);
        assertTrue(InactivePlots.review(restarted, first, Set.of(player)).isEmpty());
        assertTrue(InactivePlots.review(restarted, first, Set.of()).isPresent());
        assertTrue(InactivePlots.review(restarted, second, Set.of()).isPresent());
        restarted.accounts().recordAuthenticatedLogin(player, "Mira");
        assertTrue(InactivePlots.review(restarted, first, Set.of()).isEmpty());
    }

    @Test void onlineMemberOrRecentDepartureKeepsTheEstateInPlace() {
        UUID leader = player("Mira"), member = player("Ren");
        var guild = services.guilds().create(leader, "Test Guild", "create").id();
        services.guilds().acceptInvite(member, services.guilds().invite(leader, member));
        UUID plot = plot(Owner.guild(guild));
        clock.advance(Duration.ofDays(75));
        assertTrue(InactivePlots.review(services, plot, Set.of(member)).isEmpty());
        assertTrue(services.mail().inbox(leader).isEmpty());
        assertTrue(InactivePlots.review(services, plot, Set.of()).isEmpty());
        assertEquals(1, services.mail().inbox(leader).size());
        clock.advance(Duration.ofDays(15));
        assertTrue(InactivePlots.review(services, plot, Set.of()).isPresent());
        services.accounts().recordAuthenticatedLogin(member, "Ren");
        assertTrue(InactivePlots.review(services, plot, Set.of()).isEmpty());
        services.guilds().leave(member);
        assertTrue(InactivePlots.review(services, plot, Set.of()).isEmpty());
    }
}
