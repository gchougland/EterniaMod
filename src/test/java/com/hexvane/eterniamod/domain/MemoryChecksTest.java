package com.hexvane.eterniamod.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The checks the block protection answers from memory agree with the same checks read from storage. */
class MemoryChecksTest {
    private static final GuildBanner RED = new GuildBanner("crimson", "chief", "gold", "swords", "white");

    @Test void unfinishedOperationsShowAndClearAtOnce() {
        var services = new EterniaServices(new InMemoryStore());
        var owner = Owner.player(UUID.randomUUID());
        assertFalse(services.journal().hasUnfinishedNow(owner));
        var op = services.journal().prepare(UUID.randomUUID(), "PICKUP", owner, "test");
        assertTrue(services.journal().hasUnfinishedNow(owner), "a new unfinished operation shows at once");
        assertFalse(services.journal().hasUnfinishedNow(Owner.player(UUID.randomUUID())), "only for its owner");
        services.journal().advance(op.id(), op.revision(), JournalService.State.CANCELLED);
        assertFalse(services.journal().hasUnfinishedNow(owner), "a finished one clears at once");
        assertEquals(services.journal().unfinished().stream().anyMatch(o -> o.owner().equals(owner)), services.journal().hasUnfinishedNow(owner));
    }

    @Test void guildPermissionsAgreeWithStorage() {
        var services = new EterniaServices(new InMemoryStore());
        UUID leader = UUID.randomUUID(), joiner = UUID.randomUUID(), outsider = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(leader, "Aria"); services.accounts().recordAuthenticatedLogin(joiner, "Bram"); services.accounts().recordAuthenticatedLogin(outsider, "Cass");
        var guild = services.guilds().create(leader, "Ember Vanguard", "EMB", "", RED, GuildService.JoinRule.OPEN, "memory-checks");
        services.guilds().join(joiner, guild.id());
        for (UUID who : new UUID[] {leader, joiner, outsider})
            assertEquals(services.guilds().standing(who), services.guilds().standingNow(who));
        for (String capability : new String[] {"housing.block.break", "housing.visit", "housing.container.open", "member.invite", "made.up"}) {
            for (UUID who : new UUID[] {leader, joiner, outsider})
                assertEquals(services.guilds().can(who, guild.id(), capability), services.guilds().canNow(who, guild.id(), capability), capability + " for " + who);
        }
        assertFalse(services.guilds().canNow(leader, UUID.randomUUID(), "housing.visit"), "another guild gives nothing");
    }

    @Test void friendSharesAgreeWithStorage() {
        var services = new EterniaServices(new InMemoryStore());
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(a, "Aria"); services.accounts().recordAuthenticatedLogin(b, "Bram");
        String[] capabilities = {"housing.door.use", "housing.container.open", "housing.block.break"};
        for (String capability : capabilities) assertEquals(services.friends().allows(a, b, capability), services.friends().allowsNow(a, b, capability));
        services.friends().request(a, b); services.friends().accept(b, a);
        services.friends().share(a, b, EnumSet.of(FriendService.Share.VISIT));
        assertTrue(services.friends().allowsNow(a, b, "housing.door.use"), "a new share works at once");
        for (String capability : capabilities) assertEquals(services.friends().allows(a, b, capability), services.friends().allowsNow(a, b, capability), capability);
        services.friends().remove(a, b);
        assertFalse(services.friends().allowsNow(a, b, "housing.door.use"), "an ended friendship stops at once");
    }
}
