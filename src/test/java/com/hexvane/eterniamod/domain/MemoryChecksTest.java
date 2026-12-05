package com.hexvane.eterniamod.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The checks the block protection answers from memory agree with the same checks read from storage. */
class MemoryChecksTest {
    private static final GuildBanner RED = new GuildBanner("crimson", "chief", "gold", "swords", "white");

    @Test void restartingLoadsOnlyUnfinishedLocksForEachOwner() {
        var disk = new InMemoryStore();
        var owner = Owner.player(UUID.randomUUID());
        var guild = Owner.guild(owner.id());
        disk.transaction(tx -> {
            for (int i = 0; i < 2048; i++) tx.save("operation", UUID.randomUUID().toString(), 0,
                java.util.Map.of("owner", guild.key(), "state", "COMPLETED"));
            return null;
        });
        var journal = new EterniaServices(disk).journal();
        var plot = UUID.randomUUID();
        var pickup = journal.prepare(UUID.randomUUID(), "PICKUP", owner, plot.toString());
        journal.advance(pickup.id(), pickup.revision(), JournalService.State.RECOVERY_REQUIRED);
        var restarted = new EterniaServices(disk);
        var reloaded = restarted.journal();
        assertFalse(reloaded.hasHousingLockNow(guild));
        assertTrue(reloaded.hasHousingLockNow(owner));
        assertEquals(java.util.Set.of(plot), reloaded.pickupPlotsNow(owner));
        assertFalse(reloaded.hasOtherHousingLockNow(owner, pickup.id()));
        assertFalse(com.hexvane.eterniamod.housing.HousingAccess.canUseStationNow(restarted, owner, plot,
            owner.id(), GuildService.BOOST_STATIONS));
        reloaded.advance(pickup.id(), reloaded.find(pickup.id()).orElseThrow().revision(), JournalService.State.CANCELLED);
        assertTrue(com.hexvane.eterniamod.housing.HousingAccess.canUseStationNow(restarted, owner, plot,
            owner.id(), GuildService.BOOST_STATIONS));
    }

    @Test void unfinishedOperationsShowAndClearAtOnce() {
        var services = new EterniaServices(new InMemoryStore());
        var owner = Owner.player(UUID.randomUUID());
        assertFalse(services.journal().hasHousingLockNow(owner));
        var op = services.journal().prepare(UUID.randomUUID(), "PICKUP", owner, "test");
        assertTrue(services.journal().hasHousingLockNow(owner), "a new unfinished operation shows at once");
        assertFalse(services.journal().hasHousingLockNow(Owner.player(UUID.randomUUID())), "only for its owner");
        services.journal().advance(op.id(), op.revision(), JournalService.State.CANCELLED);
        assertFalse(services.journal().hasHousingLockNow(owner), "a finished one clears at once");
        assertEquals(services.journal().unfinished().stream().anyMatch(o -> o.owner().equals(owner)), services.journal().hasHousingLockNow(owner));
    }

    @Test void roadMayIgnoreOnlyItsOwnHousingLock() {
        var journal = new EterniaServices(new InMemoryStore()).journal();
        var owner = Owner.guild(UUID.randomUUID());
        var road = journal.prepare(UUID.randomUUID(),"GUILD_ROAD_ADD",owner,"road");
        assertFalse(journal.hasOtherHousingLockNow(owner,road.id()));
        var pack = journal.prepare(UUID.randomUUID(),"PACK",owner,"estate");
        assertTrue(journal.hasOtherHousingLockNow(owner,road.id()));
        assertTrue(journal.hasOtherHousingLockNow(owner,pack.id()));
        journal.advance(road.id(),road.revision(),JournalService.State.CANCELLED);
        assertTrue(journal.hasOtherHousingLockNow(owner,road.id()));
        assertFalse(journal.hasOtherHousingLockNow(owner,pack.id()));
    }

    @Test void homeChecksOnlyItsOwnersInterruptedPickups() {
        var denyReads = new java.util.concurrent.atomic.AtomicBoolean();
        var durable = new InMemoryStore();
        var guarded = new com.hexvane.eterniamod.persistence.TransactionalStore() {
            public <T> T transaction(java.util.function.Function<Transaction,T> work) {
                assertFalse(denyReads.get(), "Home must open even when storage is unavailable");
                return durable.transaction(work);
            }
        };
        var journal = new EterniaServices(guarded).journal();
        var owner = Owner.player(UUID.randomUUID());
        var other = Owner.player(UUID.randomUUID());
        var plot = UUID.randomUUID();
        var op = journal.prepare(UUID.randomUUID(), "PICKUP", owner, plot.toString());
        assertTrue(journal.pickupPlotsNow(owner).isEmpty());
        op = journal.advance(op.id(), op.revision(), JournalService.State.RECOVERY_REQUIRED);
        denyReads.set(true);
        assertEquals(java.util.Set.of(plot), journal.pickupPlotsNow(owner));
        assertTrue(journal.pickupPlotsNow(other).isEmpty());
        denyReads.set(false);
        journal.advance(op.id(), op.revision(), JournalService.State.CANCELLED);
        assertTrue(journal.pickupPlotsNow(owner).isEmpty());
    }

    @Test void aPackedPlotStaysInTheJournalWithoutLockingOtherPlots() {
        var journal = new EterniaServices(new InMemoryStore()).journal();
        var owner = Owner.player(UUID.randomUUID());
        var op = journal.prepare(UUID.randomUUID(), "MOVE", owner, "pack");
        op = journal.attachVerifiedSnapshot(op.id(), op.revision(), "move.json", "a".repeat(64));
        op = journal.advance(op.id(), op.revision(), JournalService.State.WORLD_APPLIED);
        op = journal.advance(op.id(), op.revision(), JournalService.State.PACKED);
        assertEquals(java.util.List.of(op), journal.unfinished());
        assertFalse(op.blocksHousing());
        assertFalse(journal.hasHousingLockNow(owner));
        op = journal.advance(op.id(), op.revision(), JournalService.State.RECOVERY_REQUIRED);
        assertTrue(op.blocksHousing());
        assertTrue(journal.hasHousingLockNow(owner));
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
