package com.hexvane.eterniamod.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.hexplots.PlotRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Prowl's plot design (2026-11-19): several plots per owner, their prices, refunds and guild Crowns. */
class PlotOwnershipTest {
    private static final HexLattice L = HexLattice.DEFAULT;
    /** A long public road along row 0, so every cell of rows -1 and 1 sits beside it. */
    private static final Set<HexCoord> STREET = HexClaimRules.streetCells(L, List.of(new PlotRect(-2000, 15, 4000, 5)), List.of());
    /** One hexagon start shapes for everyone, so the test is about plots and Crowns rather than shapes. */
    private static final HexPlotSettings CROWNS = new HexPlotSettings(44, 28, singles(), 10, 22, 0, 0, 0, 24, 2, 5, 3, 500);

    private static java.util.Map<HexPlotSettings.StartKey, com.hexvane.eterniamod.hexplots.HexShape> singles() {
        var m = new java.util.EnumMap<HexPlotSettings.StartKey, com.hexvane.eterniamod.hexplots.HexShape>(HexPlotSettings.StartKey.class);
        for (var key : HexPlotSettings.StartKey.values()) m.put(key, com.hexvane.eterniamod.hexplots.HexShape.SINGLE);
        return m;
    }
    private static final HousingService.HexContext CONTEXT = new HousingService.HexContext(L, STREET, Set.of(), CROWNS);

    private final InMemoryStore backing = new InMemoryStore();
    private final EterniaServices services = new EterniaServices(backing, Clock.systemUTC(), UUID::randomUUID);
    private int next = 0;

    private UUID account(String name, long crowns) {
        UUID id = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(id, name);
        if (crowns > 0) services.premium().creditLocalExample(id, crowns, "local-playground:" + id);
        return id;
    }

    @Test void onlyUnpublishedRectangleReservationsMayBeCancelled() {
        var owner=Owner.player(account("RectangleTester",0));
        var housing=services.housing();
        var site=new HousingService.ClaimLocation("housing",1,2,24,24,HousingService.ClaimScope.PUBLIC,null,false);
        UUID plot=UUID.randomUUID(), op=UUID.randomUUID();
        housing.beginClaim(owner,plot,op,null,site);
        assertThrows(DomainException.class,()->housing.cancelUnpublishedRectangle(plot,UUID.randomUUID()));
        housing.cancelUnpublishedRectangle(plot,op);
        assertTrue(housing.slot(plot).isEmpty());
        assertEquals(JournalService.State.CANCELLED,services.journal().find(op).orElseThrow().state());
        var next=UUID.randomUUID();
        housing.beginClaim(owner,plot,next,null,site);
        var j=services.journal().find(next).orElseThrow();
        services.journal().advance(next,j.revision(),JournalService.State.WORLD_APPLIED);
        assertThrows(DomainException.class,()->housing.cancelUnpublishedRectangle(plot,next));
        housing.activate(plot,next);
        assertThrows(DomainException.class,()->housing.cancelUnpublishedRectangle(plot,next));
        assertEquals(HousingService.State.ACTIVE,housing.slot(plot).orElseThrow().state());
        var hexOp=UUID.randomUUID();var hexId=UUID.randomUUID();
        housing.beginClaim(owner,hexId,hexOp,null,HousingService.ClaimLocation.ofCells("other",
            PlotCells.of(L,List.of(HexCoord.ORIGIN)),HousingService.ClaimScope.PUBLIC,null,false));
        assertThrows(DomainException.class,()->housing.cancelUnpublishedRectangle(hexId,hexOp));
        assertTrue(housing.slot(hexId).isPresent());
    }

    /** A fresh road-side cell nobody has claimed yet. */
    private HexCoord freeCell() {
        int q = (next++) * 3;
        return new HexCoord(q - (1 >> 1), 1);
    }

    /** The first housing world where this owner has nothing standing: an owner has one plot in each. */
    private String freeWorld(Owner owner) {
        var used = services.housing().properties(owner).stream().filter(p -> p.location() != null).map(p -> p.location().worldId()).toList();
        for (int i = 1; ; i++) { String world = i == 1 ? "housing" : "housing" + i; if (!used.contains(world)) return world; }
    }
    private HousingService.HexOutcome claim(Owner owner, HexCoord cell, Owner payer, UUID actor) {
        return claim(owner, cell, payer, actor, freeWorld(owner));
    }
    private HousingService.HexOutcome claim(Owner owner, HexCoord cell, Owner payer, UUID actor, String world) {
        var location = HousingService.ClaimLocation.ofCells(world, PlotCells.of(L, List.of(cell)),
            owner.kind() == Owner.Kind.GUILD ? HousingService.ClaimScope.GUILD : HousingService.ClaimScope.PUBLIC,
            owner.kind() == Owner.Kind.GUILD ? owner.id() : null, false);
        var kind = owner.kind() == Owner.Kind.GUILD ? HexClaimRules.Kind.GUILD_ESTATE : HexClaimRules.Kind.PUBLIC;
        var candidate = new HexClaimRules.Candidate(kind, false, 3, false, true);
        return services.housing().claimCells(owner, UUID.randomUUID(), UUID.randomUUID(), null, location, candidate, CONTEXT, payer, actor);
    }

    private HousingService.Slot activate(HousingService.HexOutcome outcome) {
        var op = outcome.slot().operationId();
        var journal = services.journal().find(op).orElseThrow();
        services.journal().advance(op, journal.revision(), JournalService.State.WORLD_APPLIED);
        return services.housing().activate(outcome.slot().propertyId(), op);
    }

    @Test void aPlayerHoldsUpToFivePlotsAndEveryOneAfterTheFirstCostsCrowns() {
        UUID mira = account("Mira", 10_000);
        Owner me = Owner.player(mira);
        var plots = new ArrayList<HousingService.Slot>();
        for (int i = 0; i < 5; i++) {
            var outcome = claim(me, freeCell(), me, mira);
            assertTrue(outcome.ok(), "plot " + (i + 1) + ": " + outcome.result().message());
            assertEquals(i == 0 ? 0 : 1500, outcome.charged(), "the first plot is free, the rest cost 1,500 Crowns");
            plots.add(activate(outcome));
        }
        assertEquals(10_000 - 4 * 1500, services.premium().balance(mira).available());
        assertEquals(5, services.housing().plotCount(me));
        var sixth = claim(me, freeCell(), me, mira);
        assertEquals(HexClaimRules.Reason.PLOT_LIMIT, sixth.result().reason());
        voucher(mira, RankRewards.PLOT, 1);
        var extra = claim(me, freeCell(), me, mira);
        assertTrue(extra.ok(), "an extra plot goes past the number Crowns can buy: " + extra.result().message());
        assertEquals(0, extra.charged());
        assertEquals(10_000 - 4 * 1500, services.premium().balance(mira).available());
        assertEquals(plots.getFirst().propertyId(), services.housing().home(me).orElseThrow().propertyId(), "the oldest plot is home");
        assertEquals(6, services.housing().properties(me).size());
    }

    @Test void anotherPlotCannotChargeMoreCrownsThanConfirmedOrKeepCoinsForARefusal() {
        UUID player=account("Mira",0);
        Owner owner=Owner.player(player);
        activate(claim(owner,freeCell(),owner,player));
        var settings=new HexPlotSettings(44,28,singles(),10,22,75,0,0,24,2,5,3,500);
        var context=new HousingService.HexContext(L,STREET,Set.of(),settings);
        var destination=HousingService.ClaimLocation.ofCells("housing2",PlotCells.of(L,List.of(freeCell())),HousingService.ClaimScope.PUBLIC,null,false);
        var candidate=HexClaimRules.Candidate.of(HexClaimRules.Kind.PUBLIC,false);
        UUID property=UUID.randomUUID(),operation=UUID.randomUUID();
        services.economy().credit(owner,100,"plot-coins");
        java.util.function.LongFunction<HousingService.HexOutcome> buy=cap->services.housing().claimCells(owner,property,operation,null,destination,candidate,context,owner,player,cap);
        assertEquals(HexClaimRules.Reason.PLOT_CROWNS,buy.apply(1500).result().reason());
        assertEquals(100,services.economy().balance(owner).available());
        services.premium().creditLocalExample(player,1500,"local-playground:plot-price");
        assertEquals(HexClaimRules.Reason.PRICE_CHANGED,buy.apply(0).result().reason());
        assertTrue(services.housing().property(property).isEmpty());
        assertEquals(1500,services.premium().balance(player).available());
        assertEquals(100,services.economy().balance(owner).available());
        voucher(player,RankRewards.PLOT,1);
        assertTrue(buy.apply(0).ok());
        assertTrue(buy.apply(0).ok());
        assertEquals(25,services.economy().balance(owner).available());
        assertEquals(1500,services.premium().balance(player).available());
        assertEquals(0,services.ownership().available(owner,RankRewards.PLOT));
    }

    @Test void plotNamesArePersonalAndRefreshBothDirectoryAndMap() {
        UUID mira = account("Mira",3000), lee = account("Lee",0);
        Owner owner = Owner.player(mira);
        var first = activate(claim(owner, freeCell(), owner, mira)).propertyId();
        var second = activate(claim(owner, freeCell(), owner, mira)).propertyId();
        var housing = services.housing();
        housing.renamePersonalPlot(mira,second,""," West Orchard ");
        assertEquals("West Orchard",housing.property(second).orElseThrow().name());
        assertEquals("",housing.property(first).orElseThrow().name());
        assertEquals("West Orchard",housing.plotNamesNow().get(second));
        assertThrows(DomainException.class,()->housing.renamePersonalPlot(lee,second,"West Orchard","Other"));
        assertThrows(DomainException.class,()->housing.renamePersonalPlot(mira,second,"","Old draft"));
        assertThrows(DomainException.class,()->housing.renamePersonalPlot(mira,second,"West Orchard","Bad\nName"));
        housing.renamePersonalPlot(mira,second,"West Orchard","");
        assertFalse(housing.plotNamesNow().containsKey(second));
    }

    @Test void homeTravelDefaultsToFirstClaimAndRemembersOnlyEligiblePersonalPlots() {
        UUID mira = account("Mira", 3000);
        UUID lee = account("Lee", 0);
        Owner owner = Owner.player(mira);
        var first = activate(claim(owner, freeCell(), owner, mira)).propertyId();
        var second = activate(claim(owner, freeCell(), owner, mira)).propertyId();
        var housing = services.housing();
        var worlds = Set.of("housing", "housing2");
        assertEquals(first, housing.travelHome(mira, worlds).orElseThrow().slot().propertyId());
        assertEquals(List.of(first, second), housing.propertiesNow(owner).stream().map(p -> p.slot().propertyId()).toList());
        assertTrue(housing.propertiesNow(Owner.player(lee)).isEmpty());
        assertFalse(housing.setTravelHome(lee, second, worlds));
        assertFalse(housing.setTravelHome(mira, second, Set.of("anotherWorld")));
        assertTrue(housing.setTravelHome(mira, second, worlds));
        assertEquals(housing.property(second), housing.journalHome(owner, worlds));
        assertEquals(housing.property(second), housing.propertyNow(second));
        assertEquals(housing.property(first), housing.journalHome(owner, Set.of("anotherWorld")));
        assertTrue(housing.journalHome(Owner.player(lee), worlds).isEmpty());
        assertEquals(second, housing.travelHome(mira, worlds).orElseThrow().slot().propertyId());
        assertEquals(first, housing.travelHome(mira, worlds, first).orElseThrow().slot().propertyId());
        assertTrue(housing.travelHome(lee, worlds, first).isEmpty());
        assertTrue(housing.travelHome(mira, Set.of("anotherWorld"), first).isEmpty());
        assertTrue(housing.travelHome(mira, worlds, UUID.randomUUID()).isEmpty());
        assertEquals(second, housing.travelHome(mira, worlds).orElseThrow().slot().propertyId());
        assertTrue(housing.travelHome(mira, Set.of("anotherWorld")).isEmpty());
        assertTrue(housing.travelHome(lee, worlds).isEmpty());
        assertTrue(housing.setTravelHome(mira, first, worlds));
        assertEquals(first, housing.travelHome(mira, worlds).orElseThrow().slot().propertyId());
    }

    @Test void reopenedPlotDirectoryCanReadTwoOwnersWhileStorageIsBusy() throws Exception {
        var first = Owner.player(account("Fern", 0));
        var second = Owner.player(account("Ash", 0));
        var firstPlot = activate(claim(first, freeCell(), first, first.id())).propertyId();
        var secondPlot = activate(claim(second, freeCell(), second, second.id())).propertyId();
        var pendingOwner = Owner.player(account("Thorn", 0));
        var pendingId = UUID.randomUUID();
        services.housing().beginClaim(pendingOwner, pendingId, UUID.randomUUID(), null,
            new HousingService.ClaimLocation("north", 0, 0, 16, 16, HousingService.ClaimScope.PUBLIC, null, false));
        var reopened = new EterniaServices(backing);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var held = java.util.concurrent.CompletableFuture.runAsync(() -> backing.transaction(tx -> {
            entered.countDown();
            try { assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return null;
        }));
        try {
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(List.of(firstPlot), reopened.housing().propertiesNow(first).stream().map(p -> p.slot().propertyId()).toList());
            assertEquals(secondPlot, reopened.housing().travelHome(second.id(), Set.of("housing")).orElseThrow().slot().propertyId());
            assertEquals(Set.of(firstPlot, secondPlot), reopened.housing().reservedPropertiesNow("housing").stream()
                .map(p -> p.slot().propertyId()).collect(java.util.stream.Collectors.toSet()));
            var north = reopened.housing().reservedPropertiesNow("north");
            assertEquals(List.of(pendingId), north.stream().map(p -> p.slot().propertyId()).toList());
            assertEquals(HousingService.State.CLAIMING, north.getFirst().slot().state());
            assertEquals("Ash", reopened.accounts().displayNameNow(second.id()).orElseThrow());
            assertTrue(reopened.accounts().displayNameNow(UUID.randomUUID()).isEmpty());
            assertFalse(reopened.journal().hasHousingLockNow(first));
        } finally { release.countDown(); }
        held.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test void anotherPlotNeedsTheCrownsForIt() {
        UUID poor = account("Poor", 100);
        Owner me = Owner.player(poor);
        activate(claim(me, freeCell(), me, poor));
        var second = claim(me, freeCell(), me, poor);
        assertEquals(HexClaimRules.Reason.PLOT_CROWNS, second.result().reason());
        assertEquals(100, services.premium().balance(poor).available(), "nothing taken when refused");
    }

    @Test void hexesAreBoughtOnceAtTheConfirmedPrice() {
        UUID mira = account("Mira", 1700);
        Owner me = Owner.player(mira);
        UUID receipt = UUID.randomUUID();
        for (int press = 0; press < 2; press++) assertEquals(new HexCounts.Count(0, 3), services.hexes().buy(me, mira, true, 3, 1500, receipt), "a double press buys once");
        assertEquals(200, services.premium().balance(mira).available());
        assertThrows(DomainException.class, () -> services.hexes().buy(me, mira, false, 1, 400, UUID.randomUUID()), "a price they did not agree to");
        assertThrows(DomainException.class, () -> services.hexes().buy(me, mira, false, 1, 500, UUID.randomUUID()), "too few Crowns");
        assertThrows(DomainException.class, () -> services.hexes().buy(me, mira, false, 0, 0, UUID.randomUUID()));
        assertThrows(DomainException.class, () -> services.hexes().buy(me, account("Bo", 900), false, 1, 500, UUID.randomUUID()), "for someone else");
        assertEquals(200, services.premium().balance(mira).available());
        assertEquals(new HexCounts.Count(0, 3), services.hexes().count(me));
    }

    @Test void guildHexesArePaidWithGuildCrownsByThoseWhoMaySpendThem() {
        UUID leader = account("Leader", 5000), member = account("Member", 5000);
        var guild = services.guilds().create(leader, "Builders", "create-hexes");
        services.guilds().acceptInvite(member, services.guilds().invite(leader, member));
        services.guildCrowns().give(leader, 2500, "gift-hexes");
        Owner estate = Owner.guild(guild.id());
        assertThrows(DomainException.class, () -> services.hexes().buy(estate, member, false, 1, 1000, UUID.randomUUID()));
        assertEquals(new HexCounts.Count(2, 0), services.hexes().buy(estate, leader, false, 2, 2000, UUID.randomUUID()));
        assertEquals(500, services.guildCrowns().balance(guild.id()));
        assertEquals(HexCounts.Count.NONE, services.hexes().count(Owner.player(leader)), "guild hexes belong to the guild");
    }

    @Test void vouchersPlayersAlreadyHoldAreHexesNow() {
        UUID mira = account("Mira", 0);
        voucher(mira, RankRewards.HOUSE_HEX, 2);
        voucher(mira, RankRewards.PRODUCTION_HEX, 1);
        assertEquals(new HexCounts.Count(2, 1), services.hexes().count(Owner.player(mira)));
    }

    @Test void freeHexesAreGivenOncePerPlot() {
        UUID mira = account("Mira", 0);
        Owner me = Owner.player(mira);
        var plot = activate(claim(me, freeCell(), me, mira));
        for (int look = 0; look < 3; look++) services.hexes().settleFree(me);
        assertEquals(new HexCounts.Count(0, 1), services.hexes().count(me));
        // The season's bonus adds one more to every plot, once.
        services.ownership().grant(new OwnershipService.GrantRequest("bonus", me, PlotRules.current().productionBonus(), OwnershipService.Kind.UNLOCK, 1, null));
        for (int look = 0; look < 3; look++) services.hexes().settleFree(me);
        assertEquals(new HexCounts.Count(0, 2), services.hexes().count(me));
        // Plots from before counting: one that never took its free hex is owed it, one that placed it is not.
        backing.transaction(tx -> { tx.delete(HexCounts.FREE, plot.propertyId().toString(), tx.find(HexCounts.FREE, plot.propertyId().toString()).orElseThrow().revision()); return null; });
        services.hexes().settleFree(me);
        assertEquals(new HexCounts.Count(0, 4), services.hexes().count(me), "nothing is placed on it, so both are owed");
        var cells = services.housing().property(plot.propertyId()).orElseThrow().location().cells();
        var side = cells.cells().getFirst().neighbors().stream().filter(c -> c.r() != 0).findFirst().orElseThrow();
        var roles = PlotRoles.resolve(cells, "", Set.of(), java.util.Map.of()).withAddedCell(side, PlotRoles.Role.PRODUCTION).text();
        UUID op = UUID.randomUUID();
        var placed = services.housing().placeHex(new HousingService.HexChange(me, plot.propertyId(), side, services.housing().slot(plot.propertyId()).orElseThrow().revision(), op, mira, true, roles),
            HexClaimRules.Kind.PUBLIC, CONTEXT);
        assertTrue(placed.ok(), placed.result().message());
        services.housing().completeExpansion(plot.propertyId(), op);
        backing.transaction(tx -> {
            tx.save("production_plot", plot.propertyId().toString(), 0, java.util.Map.of("roles", roles));
            tx.delete(HexCounts.FREE, plot.propertyId().toString(), tx.find(HexCounts.FREE, plot.propertyId().toString()).orElseThrow().revision());
            return null;
        });
        services.hexes().settleFree(me);
        assertEquals(new HexCounts.Count(0, 4), services.hexes().count(me), "three left in hand, and the plot still owed one of its two");
    }

    @Test void guildCrownsGoOneWayAndOnlyTheSpendPermissionSpendsThem() {
        UUID leader = account("Leader", 5000), member = account("Member", 1000);
        var guild = services.guilds().create(leader, "Builders", "create-1");
        for(int n=0;n<2;n++){UUID id=account("GuildMember"+n,0);services.guilds().acceptInvite(id,services.guilds().invite(leader,id));}
        services.guilds().acceptInvite(member, services.guilds().invite(leader, member));
        assertEquals(800, services.guildCrowns().give(member, 800, "gift-1"));
        assertEquals(800, services.guildCrowns().give(member, 800, "gift-1"), "a retried gift is not paid twice");
        assertEquals(200, services.premium().balance(member).available());
        Owner estate = Owner.guild(guild.id());
        activate(claim(estate, freeCell(), estate, leader));
        // A plain member may give Crowns but cannot spend them.
        var refused = assertThrows(DomainException.class, () -> claim(estate, freeCell(), estate, member));
        assertEquals(DomainException.Code.FORBIDDEN, refused.code());
        var poor = claim(estate, freeCell(), estate, leader);
        assertEquals(HexClaimRules.Reason.GUILD_CROWNS, poor.result().reason(), "the guild has 800 of the 2,500 a second plot costs");
        services.guildCrowns().give(leader, 2000, "gift-2");
        var second = claim(estate, freeCell(), estate, leader);
        assertTrue(second.ok(), second.result().message());
        assertEquals(300, services.guildCrowns().balance(guild.id()));
        assertEquals(3000, services.premium().balance(leader).available(), "the leader's own Crowns were not touched by the guild purchase");
        activate(second);
        assertEquals(HexClaimRules.Reason.GUILD_PLOT_LIMIT, claim(estate, freeCell(), estate, leader).result().reason());
    }

    @Test void anOwnerHasOnePlotInEachHousingWorld() {
        UUID mira = account("Mira", 10_000);
        Owner me = Owner.player(mira);
        voucher(mira, RankRewards.PLOT, 1);
        activate(claim(me, freeCell(), me, mira, "meadows"));
        assertEquals(HexClaimRules.Reason.PLOT_IN_WORLD, claim(me, freeCell(), me, mira, "meadows").result().reason());
        assertEquals(1, services.ownership().available(me, RankRewards.PLOT), "a refused claim keeps the voucher");
        assertEquals(10_000, services.premium().balance(mira).available());
        var frost = claim(me, freeCell(), me, mira, "frost");
        assertTrue(frost.ok());
        assertEquals(0, frost.charged(), "the voucher pays in the other world");
        UUID wren = account("Wren", 0);
        assertTrue(claim(Owner.player(wren), freeCell(), Owner.player(wren), wren, "meadows").ok(), "the limit is for each owner");
    }

    @Test void packedPlotsNeverJoinAnotherPlotOfTheirOwnerButAreNeverStuck() {
        UUID mira = account("Mira", 10_000);
        Owner me = Owner.player(mira);
        activate(claim(me, freeCell(), me, mira, "meadows"));
        var frost = activate(claim(me, freeCell(), me, mira, "frost"));
        UUID op = UUID.randomUUID();
        // Packed: only the row matters here, so it is written straight into the store.
        backing.transaction(tx -> {
            var row = tx.find("housing_slot", frost.propertyId().toString()).orElseThrow();
            var data = new java.util.HashMap<>(row.fields());
            data.put("state", "PACKED");
            data.put("operation", op.toString());
            return tx.save("housing_slot", row.key(), row.revision(), data);
        });
        var housing = services.housing();
        java.util.function.Function<String, HousingService.ClaimLocation> at = world -> HousingService.ClaimLocation.ofCells(world,
            PlotCells.of(L, List.of(freeCell())), HousingService.ClaimScope.PUBLIC, null, false);
        var refused = assertThrows(DomainException.class, () -> housing.reserveRestore(frost.propertyId(), op, mira, at.apply("meadows")));
        assertEquals(HexClaimRules.Reason.PLOT_IN_WORLD.message(), refused.getMessage());
        assertEquals(HousingService.State.PACKED, housing.slot(frost.propertyId()).orElseThrow().state());
        // The world it came from takes no plots any more, so it may stand beside the other one.
        housing.openWorlds(world -> !world.equals("frost"));
        assertEquals(HousingService.State.RESTORING, housing.reserveRestore(frost.propertyId(), op, mira, at.apply("meadows")).state());
    }

    @Test void twoPlotsFromBeforeTheLimitStayAndCanBePackedAndSetDownThere() {
        var rules = PlotRules.current();
        assertTrue(rules.roomForPacked(false, 1, "meadows", "meadows", true));
        assertFalse(rules.roomForPacked(false, 1, "meadows", "frost", true));
        assertTrue(rules.roomForPacked(false, 0, "meadows", "frost", true));
        assertTrue(rules.roomForPacked(false, 1, "meadows", "frost", false));
    }

    @Test void theDesignNumbersAreShipped() {
        var rules = PlotRules.load(PlotRules.class.getClassLoader());
        assertEquals(5, rules.player().maxPlots());
        assertEquals(1, rules.player().plotsPerWorld());
        assertEquals(1, rules.guild().plotsPerWorld());
        assertEquals(1500, rules.player().extraPlotCrowns());
        assertEquals(4, rules.player().houseMax());
        assertEquals(6, rules.player().productionMax());
        assertEquals(2, rules.productionFree(false, true), "the season bonus adds a free production hexagon");
        assertEquals(1, rules.productionFree(false, false));
        assertEquals(500, rules.player().houseCrowns());
        assertEquals(500, rules.player().productionCrowns());
        assertEquals(1000, rules.guild().houseCrowns());
        assertEquals(1000, rules.guild().productionCrowns());
        assertEquals(2, rules.productionFree(true, true), "the season bonus is for player plots");
        assertEquals(2, rules.guild().maxPlots());
        assertEquals(2500, rules.guild().extraPlotCrowns());
        assertEquals(10, rules.guild().houseMax());
        assertEquals(12, rules.guild().productionMax());
        assertEquals(1, rules.player().samePerPlot());
        assertEquals(2, rules.guild().samePerPlot());
    }

    private void voucher(UUID player, String content, long count) {
        services.ownership().grant(new OwnershipService.GrantRequest("test-voucher:" + UUID.randomUUID(), Owner.player(player), content, OwnershipService.Kind.QUANTITY, count, null));
    }

    @Test void aPlotVoucherPaysForAnotherPlotInsteadOfCrowns() {
        UUID mira = account("Mira", 0);
        Owner me = Owner.player(mira);
        voucher(mira, RankRewards.PLOT, 1);
        activate(claim(me, freeCell(), me, mira));
        var second = claim(me, freeCell(), me, mira);
        assertTrue(second.ok(), second.result().message());
        assertEquals(0, second.charged(), "the voucher pays");
        assertEquals(0, services.ownership().available(me, RankRewards.PLOT), "and is spent");
        activate(second);
        assertEquals(HexClaimRules.Reason.PLOT_CROWNS, claim(me, freeCell(), me, mira).result().reason(), "with no voucher left, Crowns again");
    }

    @Test void aGuildPlotVoucherComesFromTheSpender() {
        UUID leader = account("Leader", 0);
        UUID guild = services.guilds().create(leader, "Voucher Guild", "voucher-guild").id();
        for(int n=0;n<2;n++){UUID id=account("GuildMember"+n,0);services.guilds().acceptInvite(id,services.guilds().invite(leader,id));}
        Owner estate = Owner.guild(guild);
        voucher(leader, RankRewards.GUILD_PLOT, 1);
        activate(claim(estate, freeCell(), estate, leader));
        var second = claim(estate, freeCell(), estate, leader);
        assertTrue(second.ok(), second.result().message());
        assertEquals(0, second.charged());
        assertEquals(0, services.ownership().available(Owner.player(leader), RankRewards.GUILD_PLOT));
    }
}
