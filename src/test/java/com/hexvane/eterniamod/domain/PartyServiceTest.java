package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PartyServiceTest {
    @Test void invitationCannotJoinTwoPartiesAndLeaderDepartureTransfersLeadership(){
        var services=new EterniaServices(new InMemoryStore());UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();
        for(UUID id:List.of(a,b,c))services.accounts().recordAuthenticatedLogin(id,id.toString());
        services.parties().create(a);services.parties().invite(a,b);services.parties().create(c);services.parties().invite(c,b);
        services.parties().accept(b,a);
        assertThrows(DomainException.class,()->services.parties().accept(b,c));
        services.parties().leave(a);assertEquals(b,services.parties().find(b).orElseThrow().leader());
        services.parties().leave(b);assertTrue(services.parties().find(b).isEmpty());assertThrows(DomainException.class,()->services.parties().accept(b,a));
    }
    @Test void manyPlayersPartiesComeBackTogetherAndMatchOneByOne(){
        var services=new EterniaServices(new InMemoryStore());UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();
        for(UUID id:List.of(a,b,c))services.accounts().recordAuthenticatedLogin(id,id.toString());
        services.parties().create(a);services.parties().invite(a,b);services.parties().accept(b,a);
        var all=services.parties().findAll(List.of(a,b,c));
        assertEquals(Set.of(a,b),all.keySet(),"only players in a party");
        assertEquals(services.parties().find(a).orElseThrow(),all.get(a));
        assertEquals(all.get(a),all.get(b));
        services.parties().leave(b);
        assertFalse(services.parties().findAll(List.of(b)).containsKey(b),"a player who left has no party");
        assertTrue(services.parties().findAll(List.of()).isEmpty());
    }
    @Test void partiesInMemoryMatchTheDatabaseAfterEveryChange(){
        var services=new EterniaServices(new InMemoryStore());UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();
        for(UUID id:List.of(a,b,c))services.accounts().recordAuthenticatedLogin(id,id.toString());
        var everyone=List.of(a,b,c);
        assertEquals(services.parties().findAll(everyone),services.parties().findAllNow(everyone));
        services.parties().create(a);services.parties().invite(a,b);services.parties().accept(b,a);
        assertEquals(services.parties().findAll(everyone),services.parties().findAllNow(everyone),"a join shows at once");
        services.parties().promote(a,b);
        assertEquals(b,services.parties().findAllNow(List.of(a)).get(a).leader(),"a new leader shows at once");
        services.parties().leave(a);
        assertEquals(services.parties().findAll(everyone),services.parties().findAllNow(everyone),"a leave shows at once");
        services.parties().disband(b);
        assertTrue(services.parties().findAllNow(everyone).isEmpty(),"a disbanded party is gone at once");
    }
    @Test void onlyLeaderInvitesAndConsumedInviteCannotRejoin(){
        var services=new EterniaServices(new InMemoryStore());UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();
        for(UUID id:List.of(a,b,c))services.accounts().recordAuthenticatedLogin(id,id.toString());
        services.parties().create(a);services.parties().invite(a,b);services.parties().accept(b,a);
        assertThrows(DomainException.class,()->services.parties().invite(b,c));
        services.parties().leave(b);assertThrows(DomainException.class,()->services.parties().accept(b,a));
    }
    @Test void invitationExpiresAtFifteenMinutes(){
        var storage=new InMemoryStore();Instant now=Instant.parse("2026-01-01T00:00:00Z");var services=new EterniaServices(storage,Clock.fixed(now,ZoneOffset.UTC),UUID::randomUUID);
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();services.accounts().recordAuthenticatedLogin(a,"Leader");services.accounts().recordAuthenticatedLogin(b,"Guest");
        services.parties().create(a);services.parties().invite(a,b);
        var later=new EterniaServices(storage,Clock.fixed(now.plusSeconds(900),ZoneOffset.UTC),UUID::randomUUID);
        assertThrows(DomainException.class,()->later.parties().accept(b,a));
        assertThrows(DomainException.class,()->later.parties().acceptParty(b,services.parties().find(a).orElseThrow().id()));
        assertTrue(later.parties().invites(b).isEmpty());
    }
    private static EterniaServices withPlayers(UUID... players){var services=new EterniaServices(new InMemoryStore());for(UUID id:players)services.accounts().recordAuthenticatedLogin(id,id.toString().substring(0,8));return services;}
    @Test void leaderKicksAMemberAndOthersCannot(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();var s=withPlayers(a,b,c);var p=s.parties();
        p.create(a);p.invite(a,b);p.accept(b,a);p.invite(a,c);p.accept(c,a);
        assertThrows(DomainException.class,()->p.kick(b,c));
        assertThrows(DomainException.class,()->p.kick(a,a));
        var after=p.kick(a,b);
        assertEquals(List.of(a,c),after.members());assertTrue(p.find(b).isEmpty());
        assertThrows(DomainException.class,()->p.kick(a,b));
        assertThrows(DomainException.class,()->p.accept(b,a));
    }
    @Test void leaderHandsOverLeadership(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();var s=withPlayers(a,b,c);var p=s.parties();
        p.create(a);p.invite(a,b);p.accept(b,a);
        assertThrows(DomainException.class,()->p.promote(b,b));
        assertThrows(DomainException.class,()->p.promote(a,c));
        assertEquals(b,p.promote(a,b).leader());
        assertThrows(DomainException.class,()->p.invite(a,c));
        p.invite(b,c);p.accept(c,b);assertEquals(3,p.find(a).orElseThrow().members().size());
    }
    @Test void disbandSendsEveryoneHome(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();var s=withPlayers(a,b,c);var p=s.parties();
        p.create(a);p.invite(a,b);p.accept(b,a);p.invite(a,c);
        assertThrows(DomainException.class,()->p.disband(b));
        var old=p.disband(a);
        assertEquals(List.of(a,b),old.members());
        assertTrue(p.find(a).isEmpty());assertTrue(p.find(b).isEmpty());
        assertTrue(p.invites(c).isEmpty());
        assertThrows(DomainException.class,()->p.acceptParty(c,old.id()));
        assertNotEquals(old.id(),p.create(b).id());
    }
    @Test void declinedInviteIsGoneAndCannotBeUsed(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();var s=withPlayers(a,b);var p=s.parties();
        var party=p.create(a);p.invite(a,b);
        var open=p.invites(b);assertEquals(1,open.size());assertEquals(a,open.getFirst().leader());assertEquals(party.id(),open.getFirst().party());
        assertTrue(p.decline(b,party.id()));
        assertFalse(p.decline(b,party.id()));
        assertTrue(p.invites(b).isEmpty());
        assertThrows(DomainException.class,()->p.acceptParty(b,party.id()));
        assertThrows(DomainException.class,()->p.declineFrom(b,a));
        p.invite(a,b);assertEquals(party.id(),p.declineFrom(b,a));assertThrows(DomainException.class,()->p.accept(b,a));
    }
    @Test void acceptByPartyIdUsesTheInviteOnce(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();var s=withPlayers(a,b);var p=s.parties();
        var party=p.create(a);p.invite(a,b);
        assertEquals(2,p.acceptParty(b,party.id()).members().size());
        assertEquals(2,p.acceptParty(b,party.id()).members().size());
        assertTrue(p.invites(b).isEmpty());
        assertFalse(p.decline(b,party.id()));
        p.leave(b);
        assertThrows(DomainException.class,()->p.acceptParty(b,party.id()));
    }
    @Test void blockedPlayerCannotBeInvited(){
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();var s=withPlayers(a,b);var p=s.parties();
        p.create(a);s.friends().block(b,a);
        assertThrows(DomainException.class,()->p.invite(a,b));
    }
}
