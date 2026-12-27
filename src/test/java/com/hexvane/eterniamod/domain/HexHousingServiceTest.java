package com.hexvane.eterniamod.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.hexplots.PlotRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.production.PlotRoles;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class HexHousingServiceTest {
    private static final HexLattice L = HexLattice.DEFAULT;
    /** Row 0, cells (0..3, 0), is a public road. */
    private static final Set<HexCoord> STREET = HexClaimRules.streetCells(L, List.of(new PlotRect(0, 15, 128, 5)), List.of());
    private static final HousingService.HexContext CONTEXT = new HousingService.HexContext(L, STREET, Set.of(), HexPlotSettings.DEFAULTS);
    private static final HexCoord SOUTH = new HexCoord(0, 1);

    private final EterniaServices services = new EterniaServices(new InMemoryStore(), Clock.systemUTC(), UUID::randomUUID);

    private UUID account(String name) {
        UUID id = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(id, name);
        return id;
    }

    private static HousingService.ClaimLocation at(Collection<HexCoord> cells) {
        return HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, cells), HousingService.ClaimScope.PUBLIC, null, false);
    }

    private HousingService.HexOutcome claim(UUID player, Collection<HexCoord> cells) {
        return services.housing().claimCells(Owner.player(player), UUID.randomUUID(), UUID.randomUUID(), null, at(cells),
            HexClaimRules.Candidate.of(HexClaimRules.Kind.PUBLIC, cells.size() == 3), CONTEXT, Owner.player(player));
    }

    private HousingService.Slot activate(Owner owner, UUID operation) {
        var journal = services.journal().find(operation).orElseThrow();
        services.journal().advance(operation, journal.revision(), JournalService.State.WORLD_APPLIED);
        return services.housing().activate(services.housing().slots(owner).getFirst().propertyId(), operation);
    }

    private HousingService.Slot home(UUID player, Collection<HexCoord> cells) {
        var outcome = claim(player, cells);
        assertTrue(outcome.ok(), outcome.result().message());
        return activate(Owner.player(player), outcome.slot().operationId());
    }

    @Test void claimSavesCellsOnTheSlotRowAndReservesThemUntilActive() {
        UUID mira = account("Mira");
        var outcome = claim(mira, Set.of(SOUTH));
        assertTrue(outcome.ok());
        assertEquals(HousingService.State.CLAIMING, outcome.slot().state());
        var row = services.store().transaction(tx -> tx.find("housing_slot", outcome.slot().propertyId().toString())).orElseThrow();
        assertEquals("0:1", row.value("cells"));
        assertEquals("hex:44:28:0:0", row.value("lattice"));
        assertEquals(String.valueOf(L.minX(SOUTH)), row.value("minX"));
        assertEquals("50", row.value("depth"));
        var location = services.housing().homeLocation(Owner.player(mira)).orElseThrow();
        assertEquals(PlotCells.of(L, Set.of(SOUTH)), location.cells());

        assertEquals(Set.of(SOUTH), services.housing().reservedCells("housing"));
        int cx = (int) L.centerX(SOUTH), cz = (int) L.centerZ(SOUTH);
        assertTrue(services.housing().hasReservedGround("housing", cx, cz));
        var box = L.bounds(SOUTH);
        assertFalse(services.housing().hasReservedGround("housing", box.x(), box.z()), "the box corner belongs to a neighbour cell");

        activate(Owner.player(mira), outcome.slot().operationId());
        assertEquals(Set.of(), services.housing().reservedCells("housing"));
        assertTrue(services.housing().hasReservedGround("housing", cx, cz), "active plots stay protected");
    }

    @Test void rejectedClaimsSaveNothing() {
        UUID mira = account("Mira"), bo = account("Bo");
        home(mira, Set.of(SOUTH));
        assertEquals(HexClaimRules.Reason.STREET, claim(bo, Set.of(new HexCoord(1, 0))).result().reason());
        assertEquals(HexClaimRules.Reason.TAKEN, claim(bo, Set.of(SOUTH)).result().reason());
        assertEquals(HexClaimRules.Reason.ROAD, claim(bo, Set.of(new HexCoord(0, 5))).result().reason());
        assertEquals(HexClaimRules.Reason.SHAPE, claim(bo, Set.of(new HexCoord(1, 1), new HexCoord(2, 1), new HexCoord(3, 1))).result().reason());
        assertTrue(services.housing().home(Owner.player(bo)).isEmpty());
        assertFalse(services.housing().hasPlot(Owner.player(bo)), "the in-memory answer agrees: no plot");
        assertTrue(services.housing().hasPlot(Owner.player(mira)));
        assertTrue(claim(bo, Set.of(new HexCoord(1, 1), new HexCoord(2, 1), new HexCoord(1, 2))).ok(), "a triangle beside the road");
        assertTrue(services.housing().hasPlot(Owner.player(bo)), "a new claim shows at once");
    }

    @Test void concurrentClaimsForOneCellHaveOneWinner() throws Exception {
        List<UUID> players = new ArrayList<>();
        for (int i = 0; i < 8; i++) players.add(account("P" + i));
        AtomicInteger wins = new AtomicInteger(), lost = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (UUID p : players) tasks.add(pool.submit(() -> {
                start.await();
                var outcome = claim(p, Set.of(SOUTH));
                if (outcome.ok()) wins.incrementAndGet();
                else {
                    assertTrue(Set.of(HexClaimRules.Reason.RESERVED, HexClaimRules.Reason.TAKEN).contains(outcome.result().reason()));
                    lost.incrementAndGet();
                }
                return null;
            }));
            start.countDown();
            for (var task : tasks) task.get();
        }
        assertEquals(1, wins.get());
        assertEquals(7, lost.get());
    }

    @Test void claimPriceIsChargedOnceEvenWhenReplayed() {
        UUID mira = account("Mira");
        services.economy().credit(Owner.player(mira), 150, "mint");
        var priced = new HousingService.HexContext(L, STREET, Set.of(), new HexPlotSettings(32, 20, null, 7, 19, 100, 0, 1000, 24, 2, 5, 5));
        UUID property = UUID.randomUUID(), op = UUID.randomUUID();
        var first = services.housing().claimCells(Owner.player(mira), property, op, null, at(Set.of(SOUTH)), HexClaimRules.Candidate.of(HexClaimRules.Kind.PUBLIC, false), priced, Owner.player(mira));
        var again = services.housing().claimCells(Owner.player(mira), property, op, null, at(Set.of(SOUTH)), HexClaimRules.Candidate.of(HexClaimRules.Kind.PUBLIC, false), priced, Owner.player(mira));
        assertEquals(100, first.charged());
        assertTrue(again.ok());
        assertEquals(0, again.charged());
        assertEquals(50, services.economy().balance(Owner.player(mira)).available());
        UUID bo = account("Bo");
        var broke = services.housing().claimCells(Owner.player(bo), UUID.randomUUID(), UUID.randomUUID(), null, at(Set.of(new HexCoord(2, 1))), HexClaimRules.Candidate.of(HexClaimRules.Kind.PUBLIC, false), priced, Owner.player(bo));
        assertEquals(HexClaimRules.Reason.COINS, broke.result().reason());
        assertEquals(100, broke.result().count());
    }

    private HousingService.HexChange change(Owner owner, HousingService.Slot slot, HexCoord cell, UUID op, boolean production, String roles) {
        return new HousingService.HexChange(owner, slot.propertyId(), cell, slot.revision(), op, owner.id(), production, roles);
    }

    /** The saved kinds of a plot: {@code production} hexes are production, the rest house hexes. */
    private static String kinds(Set<HexCoord> house, Set<HexCoord> production) {
        var roles = PlotRoles.resolve(PlotCells.of(L, house), "", Set.of(), java.util.Map.of());
        for (var cell : production) roles = roles.withAddedCell(cell, PlotRoles.Role.PRODUCTION);
        return roles.text();
    }

    private HousingService.HexOutcome place(HousingService.HexChange change) { return services.housing().placeHex(change, HexClaimRules.Kind.PUBLIC, CONTEXT); }

    private void give(Owner owner, long house, long production) {
        if (house > 0) services.ownership().grant(new OwnershipService.GrantRequest("h:" + UUID.randomUUID(), owner, RankRewards.HOUSE_HEX, OwnershipService.Kind.QUANTITY, house, null));
        if (production > 0) services.ownership().grant(new OwnershipService.GrantRequest("p:" + UUID.randomUUID(), owner, RankRewards.PRODUCTION_HEX, OwnershipService.Kind.QUANTITY, production, null));
    }

    @Test void placingTakesOneHexFromTheCountOnce() {
        UUID mira = account("Mira");
        Owner owner = Owner.player(mira);
        var slot = home(mira, Set.of(SOUTH));
        HexCoord next = new HexCoord(0, 2);
        assertEquals(new HexCounts.Count(0, 1), services.hexes().count(owner), "a new plot adds its free production hex to the count");
        String roles = kinds(Set.of(SOUTH), Set.of(new HexCoord(0, 2)));
        var stale = place(new HousingService.HexChange(owner, slot.propertyId(), next, slot.revision() - 1, UUID.randomUUID(), mira, true, roles));
        assertEquals(HexClaimRules.Reason.CHANGED, stale.result().reason());
        assertEquals(HexClaimRules.Reason.NO_HOUSE_HEX, place(change(owner, slot, next, UUID.randomUUID(), false, "")).result().reason());
        assertThrows(DomainException.class, () -> place(new HousingService.HexChange(owner, slot.propertyId(), next, slot.revision(), UUID.randomUUID(), account("Bo"), true, roles)),
            "nobody else places hexes on a player's plot");
        assertEquals(1, services.hexes().count(owner).production(), "nothing taken on a refusal");

        UUID op = UUID.randomUUID();
        var grown = place(change(owner, slot, next, op, true, roles));
        assertTrue(grown.ok(), grown.result().message());
        assertEquals(PlotCells.of(L, Set.of(SOUTH, next)), grown.cells());
        assertEquals(HexCounts.Count.NONE, services.hexes().count(owner));
        assertEquals(Set.of(next), services.housing().reservedCells("housing"), "taken but not yet applied to the world");
        assertEquals(1, services.housing().pendingExpansions("housing").size());
        assertThrows(DomainException.class, () -> services.housing().beginRelocation(slot.propertyId(), UUID.randomUUID(), true), "no moving while a hex is being added");
        var replay = place(change(owner, slot, next, op, true, roles));
        assertTrue(replay.ok());
        assertEquals(HexCounts.Count.NONE, services.hexes().count(owner), "a retry takes nothing more");
        give(owner, 1, 1);
        assertEquals(HexClaimRules.Reason.CHANGED, place(change(owner, grown.slot(), new HexCoord(-1, 2), UUID.randomUUID(), true, "")).result().reason(), "one change at a time");

        var done = services.housing().completeExpansion(slot.propertyId(), op);
        assertEquals(done, services.housing().completeExpansion(slot.propertyId(), op), "idempotent");
        assertEquals(JournalService.State.COMPLETED, services.journal().find(op).orElseThrow().state());
        assertEquals(Set.of(), services.housing().reservedCells("housing"));
        assertEquals(2, services.housing().homeLocation(owner).orElseThrow().cells().size());
    }

    @Test void pickingUpGivesTheHexBackOnceAndItCanGoDownElsewhere() {
        UUID mira = account("Mira");
        Owner owner = Owner.player(mira);
        var slot = home(mira, Set.of(SOUTH));
        HexCoord next = new HexCoord(0, 2), other = new HexCoord(-1, 2);
        UUID grow = UUID.randomUUID();
        assertTrue(place(change(owner, slot, next, grow, true, kinds(Set.of(SOUTH), Set.of(new HexCoord(0, 2))))).ok());
        var ready = services.housing().completeExpansion(slot.propertyId(), grow);
        var house = Set.of(SOUTH);
        assertEquals(HexClaimRules.Reason.HOUSE_HERE, services.housing().pickUpHex(change(owner, ready, SOUTH, UUID.randomUUID(), false, ""), house, Set.of()).result().reason());
        assertEquals(HexClaimRules.Reason.PATH_HERE, services.housing().pickUpHex(change(owner, ready, next, UUID.randomUUID(), true, ""), house, Set.of(next)).result().reason());
        assertEquals(HexCounts.Count.NONE, services.hexes().count(owner));

        UUID op = UUID.randomUUID();
        for (int attempt = 0; attempt < 2; attempt++) {
            var up = services.housing().pickUpHex(change(owner, ready, next, op, true, ""), house, Set.of());
            assertTrue(up.ok(), up.result().message());
            assertEquals(PlotCells.of(L, house), up.cells());
            assertEquals(new HexCounts.Count(0, 1), services.hexes().count(owner), "given back once");
        }
        var pending = services.housing().pendingReleases("housing");
        assertEquals(List.of(next), pending.stream().map(HousingService.PendingRelease::cell).toList(), "the ground is still to be put back");
        assertThrows(DomainException.class, () -> services.housing().beginRelocation(slot.propertyId(), UUID.randomUUID(), true));
        UUID bo = account("Bo");
        assertFalse(claim(bo, Set.of(next)).ok(), "nobody claims ground that is still being put back");
        var done = services.housing().completeRelease(slot.propertyId(), op);
        assertEquals(done, services.housing().completeRelease(slot.propertyId(), op), "idempotent");
        assertTrue(services.housing().pendingReleases("housing").isEmpty());
        assertTrue(place(change(owner, done, other, UUID.randomUUID(), true, kinds(Set.of(SOUTH), Set.of(other)))).ok(), "it goes down somewhere else");
        assertEquals(HexCounts.Count.NONE, services.hexes().count(owner));
        assertEquals(HexClaimRules.Reason.LAST_HOUSE_HEX, HexClaimRules.pickUp(Set.of(SOUTH), SOUTH, Set.of(), Set.of()).reason());
    }

    @Test void aSwapTradesOneKindForTheOther() {
        UUID mira = account("Mira");
        Owner owner = Owner.player(mira);
        var slot = home(mira, Set.of(SOUTH));
        HexCoord next = new HexCoord(0, 2);
        UUID grow = UUID.randomUUID();
        place(change(owner, slot, next, grow, true, kinds(Set.of(SOUTH), Set.of(new HexCoord(0, 2)))));
        var ready = services.housing().completeExpansion(slot.propertyId(), grow);
        assertEquals(HexClaimRules.Reason.NO_HOUSE_HEX, services.housing().swapHex(change(owner, ready, next, UUID.randomUUID(), false, kinds(Set.of(SOUTH, next), Set.of()))).result().reason());
        give(owner, 1, 0);
        UUID op = UUID.randomUUID();
        for (int attempt = 0; attempt < 2; attempt++) assertTrue(services.housing().swapHex(change(owner, ready, next, op, false, "")).ok());
        assertEquals(new HexCounts.Count(0, 1), services.hexes().count(owner));
        assertEquals(2, services.housing().homeLocation(owner).orElseThrow().cells().size());
        services.housing().completeExpansion(slot.propertyId(), op);
        assertTrue(services.housing().pendingExpansions("housing").isEmpty());
    }

    @Test void twoOfficersCannotBothPlaceTheLastHex() throws Exception {
        UUID leader = account("Leader"), officer = account("Officer"), member = account("Member");
        UUID guild = services.guilds().create(leader, "Hearth", "create").id();
        for (UUID id : List.of(officer, member)) services.guilds().acceptInvite(id, services.guilds().invite(leader, id));
        Owner owner = Owner.guild(guild);
        var claimed = services.housing().claimCells(owner, UUID.randomUUID(), UUID.randomUUID(), null,
            HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, HexCoord.disk(new HexCoord(0, 2), 1)), HousingService.ClaimScope.PUBLIC, null, false),
            new HexClaimRules.Candidate(HexClaimRules.Kind.GUILD_ESTATE, false, 3, false, true), CONTEXT, owner, leader);
        assertTrue(claimed.ok(), claimed.result().message());
        var slot = activate(owner, claimed.slot().operationId());
        long before = services.hexes().count(owner).production();
        assertEquals(PlotRules.current().guild().productionFree(), before);
        give(owner, 1, 0);
        assertThrows(DomainException.class, () -> services.housing().placeHex(new HousingService.HexChange(owner, slot.propertyId(), new HexCoord(2, 1), slot.revision(),
            UUID.randomUUID(), member, false, ""), HexClaimRules.Kind.GUILD_ESTATE, CONTEXT), "a member without the role");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = new ArrayList<Future<HousingService.HexOutcome>>();
            for (HexCoord cell : List.of(new HexCoord(2, 1), new HexCoord(-2, 3))) results.add(pool.submit(() -> {
                start.await();
                return services.housing().placeHex(new HousingService.HexChange(owner, slot.propertyId(), cell, slot.revision(), UUID.randomUUID(), leader, false, ""), HexClaimRules.Kind.GUILD_ESTATE, CONTEXT);
            }));
            start.countDown();
            int placed = 0;
            for (var r : results) if (r.get().ok()) placed++;
            assertEquals(1, placed);
        }
        assertEquals(0, services.hexes().count(owner).house());
        assertEquals(1, services.housing().pendingExpansions("housing").size());
    }

    @Test void neighboursCannotGrowIntoEachOther() {
        UUID mira = account("Mira"), bo = account("Bo");
        var a = home(mira, Set.of(SOUTH));
        home(bo, Set.of(new HexCoord(1, 1)));
        var outcome = place(change(Owner.player(mira), a, new HexCoord(1, 1), UUID.randomUUID(), true, kinds(Set.of(SOUTH), Set.of(new HexCoord(1, 1)))));
        assertEquals(HexClaimRules.Reason.TAKEN, outcome.result().reason());
        assertEquals(1, services.hexes().count(Owner.player(mira)).production());
    }

    @Test void guildMembersJoinTheEstate() {
        UUID leader = account("Leader"), member = account("Member"), stranger = account("Stranger");
        UUID guild = services.guilds().create(leader, "Hearth", "create").id();
        services.guilds().acceptInvite(member, services.guilds().invite(leader, member));
        Owner estateOwner = Owner.guild(guild);
        var flower = HexCoord.disk(new HexCoord(0, 2), 1);
        var estate = services.housing().claimCells(estateOwner, UUID.randomUUID(), UUID.randomUUID(), null,
            HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, flower), HousingService.ClaimScope.GUILD, guild, false),
            new HexClaimRules.Candidate(HexClaimRules.Kind.GUILD_ESTATE, false, 5, false, false), CONTEXT, estateOwner);
        assertEquals(HexClaimRules.Reason.MEMBERS,estate.result().reason());
        UUID third=account("Third");services.guilds().acceptInvite(third,services.guilds().invite(leader,third));
        estate=services.housing().claimCells(estateOwner,UUID.randomUUID(),UUID.randomUUID(),null,
            HousingService.ClaimLocation.ofCells("housing",PlotCells.of(L,flower),HousingService.ClaimScope.GUILD,guild,false),
            new HexClaimRules.Candidate(HexClaimRules.Kind.GUILD_ESTATE,false,3,false,false),CONTEXT,estateOwner);
        assertTrue(estate.ok(), estate.result().message());
        activate(estateOwner, estate.slot().operationId());

        var memberAt = (java.util.function.Function<HexCoord, HousingService.HexOutcome>) cell -> services.housing().claimCells(Owner.player(member), UUID.randomUUID(), UUID.randomUUID(), guild,
            HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, Set.of(cell)), HousingService.ClaimScope.GUILD, guild, false),
            HexClaimRules.Candidate.of(HexClaimRules.Kind.GUILD_MEMBER, false), CONTEXT, Owner.player(member));
        assertEquals(HexClaimRules.Reason.ANCHOR, memberAt.apply(new HexCoord(5, 6)).result().reason());
        assertTrue(memberAt.apply(new HexCoord(0, 4)).ok(), "touches the estate");
        assertThrows(DomainException.class, () -> services.housing().claimCells(Owner.player(stranger), UUID.randomUUID(), UUID.randomUUID(), guild,
            HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, Set.of(new HexCoord(1, 4))), HousingService.ClaimScope.GUILD, guild, false),
            HexClaimRules.Candidate.of(HexClaimRules.Kind.GUILD_MEMBER, false), CONTEXT, Owner.player(stranger)), "only members attach");
    }

    @Test void hexAndRectangleClaimsDoNotOverlap() {
        UUID mira = account("Mira"), bo = account("Bo");
        home(mira, Set.of(SOUTH));
        var box = L.bounds(SOUTH);
        // A legacy rectangle on the hex cell's box corner, which belongs to a neighbour cell, does not overlap.
        var corner = new HousingService.ClaimLocation("housing", box.x(), box.z(), 2, 2, HousingService.ClaimScope.PUBLIC, null, false);
        assertDoesNotThrow(() -> services.housing().beginClaim(Owner.player(bo), UUID.randomUUID(), UUID.randomUUID(), null, corner));
        UUID cy = account("Cy");
        var middle = new HousingService.ClaimLocation("housing", (int) L.centerX(SOUTH), (int) L.centerZ(SOUTH), 2, 2, HousingService.ClaimScope.PUBLIC, null, false);
        assertThrows(DomainException.class, () -> services.housing().beginClaim(Owner.player(cy), UUID.randomUUID(), UUID.randomUUID(), null, middle));
    }
}
