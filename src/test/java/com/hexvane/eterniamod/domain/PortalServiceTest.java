package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortalServiceTest {
    private record F(PortalService portals, UUID aria, UUID bram, UUID cass) {}
    private F fixture() {
        var s = new EterniaServices(new InMemoryStore());
        return new F(s.portals(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    @Test void placingAddsItToTheOwnersList() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 10, 64, -3);
        assertEquals("Aria's teleporter", p.name());
        assertEquals(List.of(p.id()), f.portals.known(f.aria).stream().map(PortalService.Portal::id).toList());
        assertTrue(f.portals.known(f.bram).isEmpty(), "nobody else knows it before visiting");
        assertEquals("Aria's teleporter 2", f.portals.place(f.aria, "Aria", "Orbis", 20, 64, 0).name());
    }

    @Test void visitingAddsSomeoneElsesPortalOnce() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        assertEquals(PortalService.Visit.OWN, f.portals.visit(f.aria, p.id()));
        assertEquals(PortalService.Visit.ADDED, f.portals.visit(f.bram, p.id()));
        assertEquals(PortalService.Visit.KNOWN, f.portals.visit(f.bram, p.id()));
        assertEquals(1, f.portals.known(f.bram).size());
    }

    @Test void privatePortalsCannotBeAddedOrUsedUnlessAllowed() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        f.portals.visit(f.cass, p.id());
        f.portals.setWho(f.aria, false, p.id(), PortalService.Who.CHOSEN);
        assertEquals(PortalService.Visit.PRIVATE, f.portals.visit(f.bram, p.id()));
        assertTrue(f.portals.known(f.bram).isEmpty());
        assertTrue(f.portals.known(f.cass).isEmpty(), "going private hides it from players who already knew it");

        f.portals.allow(f.aria, false, p.id(), f.bram);
        assertEquals(1, f.portals.known(f.bram).size(), "players the owner chose see it right away");
        assertEquals(PortalService.Visit.ADDED, f.portals.visit(f.bram, p.id()));
        assertEquals(1, f.portals.known(f.bram).size());

        f.portals.disallow(f.aria, false, p.id(), f.bram);
        assertTrue(f.portals.known(f.bram).isEmpty(), "taking access away hides it again");
        f.portals.setWho(f.aria, false, p.id(), PortalService.Who.FOUND);
        assertEquals(1, f.portals.known(f.cass).size(), "public again: it comes back without revisiting");
        assertEquals(1, f.portals.known(f.bram).size());
    }

    @Test void onlyTheOwnerOrStaffChangeAPortal() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        assertThrows(DomainException.class, () -> f.portals.describe(f.bram, false, p.id(), "Mine now", "", null, ""));
        assertThrows(DomainException.class, () -> f.portals.setWho(f.bram, false, p.id(), PortalService.Who.CHOSEN));
        assertThrows(DomainException.class, () -> f.portals.allow(f.bram, false, p.id(), f.cass));
        assertEquals("Lake Dock", f.portals.describe(f.aria, false, p.id(), "  Lake   Dock ", "", null, "").name());
        assertEquals("Staff name", f.portals.describe(f.cass, true, p.id(), "Staff name", "", null, "").name());
        assertThrows(DomainException.class, () -> f.portals.describe(f.aria, false, p.id(), "", "", null, ""));
        assertThrows(DomainException.class, () -> f.portals.describe(f.aria, false, p.id(), "x".repeat(25), "", null, ""));
        assertThrows(DomainException.class, () -> f.portals.allow(f.aria, false, p.id(), f.aria));
    }

    @Test void brokenPortalsLeaveEveryList() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        f.portals.visit(f.bram, p.id());
        f.portals.remove(p.id());
        assertTrue(f.portals.known(f.aria).isEmpty());
        assertTrue(f.portals.known(f.bram).isEmpty());
        assertTrue(f.portals.find(p.id()).isEmpty());
        assertThrows(DomainException.class, () -> f.portals.visit(f.bram, p.id()));
        var again = f.portals.place(f.cass, "Cass", "Orbis", 0, 64, 0);
        assertTrue(f.portals.known(f.bram).isEmpty(), "a new pad on the same spot is not known through the old one");
        assertEquals(1, f.portals.known(f.cass).size());
        assertEquals(again.id(), p.id());
    }

    @Test void aPadPlacedAgainOnTheSameSpotStartsUnknown() {
        var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-11-25T10:00:00Z"));
        var clock = new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public java.time.Instant instant() { return now.get(); }
        };
        var portals = new EterniaServices(new InMemoryStore(), clock, UUID::randomUUID).portals();
        UUID aria = UUID.randomUUID(), bram = UUID.randomUUID(), cass = UUID.randomUUID();
        var first = portals.place(aria, "Aria", "Orbis", 0, 64, 0);
        portals.visit(bram, first.id());
        portals.remove(first.id());
        now.set(now.get().plusSeconds(60));
        // Nobody reads Bram's list in between, so only the placement time can tell the two pads apart.
        portals.place(cass, "Cass", "Orbis", 0, 64, 0);
        assertTrue(portals.known(bram).isEmpty());
        assertTrue(portals.known(aria).isEmpty());
        assertEquals(PortalService.Visit.ADDED, portals.visit(bram, first.id()), "visiting the new pad adds it fresh");
    }

    @Test void forgettingKeepsYourOwn() {
        var f = fixture();
        var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        f.portals.visit(f.bram, p.id());
        f.portals.forget(f.bram, p.id());
        assertTrue(f.portals.known(f.bram).isEmpty());
        assertThrows(DomainException.class, () -> f.portals.forget(f.aria, p.id()));
    }

    @Test void oldPadsAreAdopted() {
        var f = fixture();
        var traced = f.portals.adopt("Orbis", 1, 2, 3, f.aria, "Aria");
        assertTrue(traced.ownedBy(f.aria));
        assertEquals(traced.owner(), f.portals.adopt("Orbis", 1, 2, 3, f.bram, "Bram").owner(), "an existing record wins");
        var orphan = f.portals.adopt("Orbis", 9, 9, 9, null, null);
        assertNull(orphan.owner());
        assertFalse(PortalService.mayManage(orphan, f.aria, false));
        assertTrue(PortalService.mayManage(orphan, f.aria, true));
        assertEquals(PortalService.Visit.ADDED, f.portals.visit(f.aria, orphan.id()));
    }

    @Test void ownPortalsListFirst() {
        var f = fixture();
        var theirs = f.portals.place(f.bram, "Bram", "Orbis", 0, 64, 0);
        f.portals.describe(f.bram, false, theirs.id(), "Alpha", "", null, "");
        var mine = f.portals.place(f.aria, "Aria", "Orbis", 5, 64, 0);
        f.portals.visit(f.aria, theirs.id());
        assertEquals(List.of(mine.id(), theirs.id()), f.portals.known(f.aria).stream().map(PortalService.Portal::id).toList());
    }

    private static final class Ticking extends java.time.Clock {
        java.time.Instant now = java.time.Instant.parse("2026-12-20T10:00:00Z");
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public java.time.Instant instant() { return now; }
        void add(java.time.Duration d) { now = now.plus(d); }
    }

    private static UUID account(EterniaServices s, String name) { UUID id = UUID.randomUUID(); s.accounts().recordAuthenticatedLogin(id, name); return id; }
    private static void befriend(EterniaServices s, UUID a, UUID b) { s.friends().request(a, b); s.friends().accept(b, a); }

    @Test void friendsAndGuildMatesSeeItWithoutFindingIt() {
        var s = new EterniaServices(new InMemoryStore()); var portals = s.portals();
        UUID aria = account(s, "Aria"), bram = account(s, "Bram"), cass = account(s, "Cass");
        var p = portals.place(aria, "Aria", "Orbis", 0, 64, 0); var home = portals.place(bram, "Bram", "Orbis", 90, 64, 0);
        assertTrue(portals.listNow(cass).isEmpty());
        assertThrows(DomainException.class, () -> portals.trip(bram, home.id(), p.id()), "a stranger who never found it cannot travel there");
        befriend(s, aria, bram);
        assertEquals(PortalService.Link.FRIEND, portals.listNow(bram).stream().filter(v -> v.portal().id().equals(p.id())).findFirst().orElseThrow().link());
        assertEquals(p.id(), portals.trip(bram, home.id(), p.id()).id());
        s.friends().remove(bram, aria);
        assertEquals(1, portals.listNow(bram).size(), "only Bram's own is left");
        assertThrows(DomainException.class, () -> portals.trip(bram, home.id(), p.id()), "a list that is out of date changes nothing");
        s.guilds().create(aria, "Guild", "create");
        s.guilds().acceptInvite(bram, s.guilds().invite(aria, bram));
        assertEquals(PortalService.Link.GUILD, portals.listNow(bram).stream().filter(v -> v.portal().id().equals(p.id())).findFirst().orElseThrow().link());
        assertEquals(p.id(), portals.trip(bram, home.id(), p.id()).id());
        assertEquals(PortalService.Visit.PRIVATE, portals.visit(cass, portals.setWho(aria, false, p.id(), PortalService.Who.FRIENDS).id()));
        s.guilds().leave(bram);
        assertThrows(DomainException.class, () -> portals.trip(bram, home.id(), p.id()));
    }

    @Test void theThreeRules() {
        UUID owner = UUID.randomUUID(), friend = UUID.randomUUID(), mate = UUID.randomUUID(), guest = UUID.randomUUID(), other = UUID.randomUUID();
        for (var who : PortalService.Who.values()) {
            var p = new PortalService.Portal("Orbis@0,0,0", "Orbis", 0, 0, 0, owner, "O", "P", who, Set.of(guest), java.time.Instant.EPOCH, "", null, "", "");
            var none = new PortalService.Ties(other, Set.of(), Set.of());
            boolean chosen = who == PortalService.Who.CHOSEN, found = who == PortalService.Who.FOUND;
            assertEquals(PortalService.Link.OWN, p.link(new PortalService.Ties(owner, Set.of(), Set.of()), false));
            assertEquals(chosen ? PortalService.Link.NONE : PortalService.Link.FRIEND, p.link(new PortalService.Ties(friend, Set.of(owner), Set.of()), true));
            assertEquals(chosen ? PortalService.Link.NONE : PortalService.Link.GUILD, p.link(new PortalService.Ties(mate, Set.of(), Set.of(owner)), true));
            assertEquals(PortalService.Link.INVITED, p.link(new PortalService.Ties(guest, Set.of(), Set.of()), false));
            assertEquals(PortalService.Link.NONE, p.link(none, false), "nobody sees a pad just because it exists");
            assertEquals(found ? PortalService.Link.FOUND : PortalService.Link.NONE, p.link(none, true));
            assertEquals(found, p.opensFor(none));
        }
    }

    @Test void padsSavedBeforeKeepTheirRule() {
        var store = new InMemoryStore(); var s = new EterniaServices(store); UUID aria = UUID.randomUUID();
        for (String hidden : List.of("true", "false")) store.transaction(tx -> tx.save("portal", "Orbis@" + (hidden.equals("true") ? 1 : 2) + ",0,0", 0, DomainSupport.fields("world", "Orbis", "x", hidden.equals("true") ? 1 : 2, "y", 0, "z", 0,
            "owner", aria, "ownerName", "Aria", "name", "Old", "private", hidden, "allowed", "", "placed", "2026-11-01T00:00:00Z", "state", "ACTIVE")));
        assertEquals(PortalService.Who.CHOSEN, s.portals().find("Orbis@1,0,0").orElseThrow().who());
        assertEquals(PortalService.Who.FOUND, s.portals().find("Orbis@2,0,0").orElseThrow().who());
    }

    @Test void visitsCountOncePerStayAndRollOffAfterAWeek() {
        var clock = new Ticking(); var portals = new EterniaServices(new InMemoryStore(), clock, UUID::randomUUID).portals();
        UUID aria = UUID.randomUUID(), bram = UUID.randomUUID(), cass = UUID.randomUUID();
        var p = portals.place(aria, "Aria", "Orbis", 0, 64, 0);
        portals.visit(aria, p.id()); portals.arrived(bram, p.id()); portals.visit(bram, p.id()); portals.arrived(cass, p.id());
        assertEquals(2, portals.visitsNow(p).total(), "the owner does not count, and stepping about is one visit");
        assertEquals(List.of(cass, bram), portals.visitsNow(p).last().stream().map(PortalService.Visitor::player).toList());
        clock.add(java.time.Duration.ofDays(3)); portals.arrived(bram, p.id());
        assertEquals(List.of(0, 0, 0, 2, 0, 0, 1), portals.visitsNow(p).days());
        clock.add(java.time.Duration.ofDays(4));
        assertEquals(List.of(0, 0, 1, 0, 0, 0, 0), portals.visitsNow(p).days());
        portals.remove(p.id()); var again = portals.place(cass, "Cass", "Orbis", 0, 64, 0);
        assertEquals(0, portals.visitsNow(again).total());
    }

    @Test void savedAndReported() {
        var s = new EterniaServices(new InMemoryStore()); var portals = s.portals();
        UUID aria = UUID.randomUUID(), bram = UUID.randomUUID();
        var p = portals.place(aria, "Aria", "Orbis", 0, 64, 0);
        assertThrows(DomainException.class, () -> portals.save(bram, p.id()));
        assertThrows(DomainException.class, () -> portals.report(bram, p.id()));
        portals.visit(bram, p.id()); portals.save(bram, p.id()); portals.save(bram, p.id());
        assertTrue(portals.listNow(bram).getFirst().saved());
        portals.unsave(bram, p.id()); assertFalse(portals.listNow(bram).getFirst().saved());
        assertTrue(portals.report(bram, p.id())); assertFalse(portals.report(bram, p.id()));
        assertThrows(DomainException.class, () -> portals.report(aria, p.id()));
        assertEquals(1, portals.reports().getFirst().count());
        assertTrue(portals.clearReports(p.id())); assertTrue(portals.reports().isEmpty());
        portals.report(bram, p.id()); portals.remove(p.id());
        assertTrue(portals.reports().isEmpty(), "a broken pad needs no attention");
    }

    @Test void looksAreChecked() {
        var f = fixture(); var p = f.portals.place(f.aria, "Aria", "Orbis", 0, 64, 0);
        var done = f.portals.describe(f.aria, false, p.id(), "Lake Dock", "  Boats,   and fish! ", PortalService.Kind.SHOP, "Food_Bread");
        assertEquals("Boats, and fish!", done.note()); assertEquals(PortalService.Kind.SHOP, done.kind()); assertEquals("Food_Bread", done.item());
        assertThrows(DomainException.class, () -> f.portals.describe(f.aria, false, p.id(), "Dock", "x".repeat(81), null, ""));
        assertThrows(DomainException.class, () -> f.portals.describe(f.aria, false, p.id(), "Dock", "", null, "../bad path"));
        assertEquals("coast", f.portals.noticeLand(p.id(), "coast").land());
        assertEquals("coast", f.portals.noticeLand(p.id(), "snow").land(), "the first look is kept");
    }
}
