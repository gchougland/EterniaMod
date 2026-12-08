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

    private HousingService.HexOutcome claim(Owner owner, HexCoord cell, Owner payer, UUID actor) {
        var location = HousingService.ClaimLocation.ofCells("housing", PlotCells.of(L, List.of(cell)),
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
        voucher(mira, RankRewards.PLOT, 1);
        var sixth = claim(me, freeCell(), me, mira);
        assertEquals(HexClaimRules.Reason.PLOT_LIMIT, sixth.result().reason());
        assertEquals(1, services.ownership().available(me, RankRewards.PLOT), "a refused claim keeps the rank voucher");
        assertEquals(10_000 - 4 * 1500, services.premium().balance(mira).available());
        assertEquals(plots.getFirst().propertyId(), services.housing().home(me).orElseThrow().propertyId(), "the oldest plot is home");
        assertEquals(5, services.housing().properties(me).size());
    }

    @Test void anotherPlotCannotChargeMoreCrownsThanConfirmedOrKeepCoinsForARefusal() {
        UUID player=account("Mira",0);
        Owner owner=Owner.player(player);
        activate(claim(owner,freeCell(),owner,player));
        var settings=new HexPlotSettings(44,28,singles(),10,22,75,0,0,24,2,5,3,500);
        var context=new HousingService.HexContext(L,STREET,Set.of(),settings);
        var destination=HousingService.ClaimLocation.ofCells("housing",PlotCells.of(L,List.of(freeCell())),HousingService.ClaimScope.PUBLIC,null,false);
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
        var worlds = Set.of("housing");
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

    @Test void sellingTheDefaultPlotsFinalHexagonLeavesTheOtherHomeAvailable() {
        UUID player = account("Builder", 2000);
        Owner owner = Owner.player(player);
        var firstCell = freeCell();
        var first = activate(claim(owner, firstCell, owner, player));
        var second = activate(claim(owner, freeCell(), owner, player));
        var worlds = Set.of("housing");
        assertTrue(services.housing().setTravelHome(player, first.propertyId(), worlds));
        var quote = services.housing().saleQuote(first.propertyId());
        var sale = services.housing().sellCell(owner, first.propertyId(), firstCell, quote.revision(), UUID.randomUUID(),
            HexClaimRules.Kind.PUBLIC, CROWNS, Set.of(), Set.of(), owner);
        assertTrue(sale.ok(), sale.result().message());
        assertTrue(services.housing().propertyNow(first.propertyId()).isEmpty());
        assertEquals(List.of(second.propertyId()), services.housing().propertiesNow(owner).stream().map(p -> p.slot().propertyId()).toList());
        assertEquals(second.propertyId(), services.housing().travelHome(player, worlds).orElseThrow().slot().propertyId());
        assertEquals(1, services.housing().plotCount(owner));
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

    @Test void alphaCrownsPayForASecondProductionHexWithoutCoins() {
        UUID player = account("AlphaTester", 0);
        Owner owner = Owner.player(player);
        assertTrue(services.playtest().grantStartingAllowance(player, 4900, 0));
        var start = freeCell();
        var slot = activate(claim(owner, start, owner, player));
        var cells = services.housing().property(slot.propertyId()).orElseThrow().location().cells();
        var roles = PlotRoles.resolve(cells, "", Set.of(start), java.util.Map.of());
        var candidates = start.neighbors().stream().filter(cell -> cell.r() != 0).toList();
        for (int count = 0; count < 2; count++) {
            var cell = candidates.get(count);
            var operation = UUID.randomUUID();
            roles = roles.withAddedCell(cell, PlotRoles.Role.PRODUCTION);
            long price = PlotRules.current().hexagonPrice(false, true, count, false);
            assertEquals(count == 0 ? 0 : 500, price);
            var result = services.housing().expandPlot(owner, slot.propertyId(), cell, slot.revision(), operation,
                HexClaimRules.Kind.PUBLIC, CONTEXT, owner, price, player, RankRewards.PRODUCTION_HEX, roles.text(), price);
            assertTrue(result.ok(), result.result().message());
            assertEquals(price, result.charged());
            var replay = services.housing().expandPlot(owner, slot.propertyId(), cell, slot.revision(), operation,
                HexClaimRules.Kind.PUBLIC, CONTEXT, owner, price, player, RankRewards.PRODUCTION_HEX, roles.text(), price);
            assertTrue(replay.ok());
            slot = services.housing().completeExpansion(slot.propertyId(), operation);
        }
        assertEquals(4400, services.premium().balance(player).available());
        assertEquals(0, services.economy().balance(owner).available());
    }

    @Test void aSoldHexagonGivesBackOnlyWhatItCost() {
        UUID mira = account("Mira", 2000);
        Owner me = Owner.player(mira);
        var home = activate(claim(me, freeCell(), me, mira));
        var location = services.housing().property(home.propertyId()).orElseThrow().location();
        HexCoord start = location.cells().cells().getFirst();
        var neighbours = start.neighbors().stream().filter(c -> c.r() != 0).toList();
        // A free hexagon (price 0) and a bought one (500).
        var free = services.housing().expandPlot(me, home.propertyId(), neighbours.get(0), home.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CONTEXT, me, 0L, mira);
        assertTrue(free.ok(), free.result().message());
        services.housing().completeExpansion(home.propertyId(), services.journal().unfinished().stream().filter(o -> o.kind().equals("EXPAND")).findFirst().orElseThrow().id());
        var slot = services.housing().slot(home.propertyId()).orElseThrow();
        var paid = services.housing().expandPlot(me, home.propertyId(), neighbours.get(1), slot.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CONTEXT, me, 500L, mira);
        assertTrue(paid.ok(), paid.result().message());
        assertEquals(1500, services.premium().balance(mira).available());
        services.housing().completeExpansion(home.propertyId(), services.journal().unfinished().stream().filter(o -> o.kind().equals("EXPAND")).findFirst().orElseThrow().id());
        assertEquals(0, services.housing().paidPrice(home.propertyId(), neighbours.get(0)));
        assertEquals(500, services.housing().paidPrice(home.propertyId(), neighbours.get(1)));
        slot = services.housing().slot(home.propertyId()).orElseThrow();
        assertEquals(java.util.Map.of(start, 0L, neighbours.get(0), 0L, neighbours.get(1), 500L),
            services.housing().salePrices(home.propertyId()));
        var soldFree = services.housing().sellCell(me, home.propertyId(), neighbours.get(0), slot.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CROWNS, Set.of(), Set.of(), me);
        assertTrue(soldFree.ok(), soldFree.result().message());
        assertEquals(0, soldFree.charged(), "a free hexagon gives nothing back");
        slot = services.housing().slot(home.propertyId()).orElseThrow();
        var soldPaid = services.housing().sellCell(me, home.propertyId(), neighbours.get(1), slot.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CROWNS, Set.of(), Set.of(), me);
        assertEquals(500, soldPaid.charged());
        assertEquals(2000, services.premium().balance(mira).available());
    }

    @Test void sellingTheConnectingHexagonRetainsBothEndsOfTheSameProperty() {
        UUID player = account("Builder", 1000);
        Owner owner = Owner.player(player);
        var start = freeCell();
        var middle = new HexCoord(start.q() + 1, start.r());
        var end = new HexCoord(start.q() + 2, start.r());
        var slot = activate(claim(owner, start, owner, player));
        for (var cell : List.of(middle, end)) {
            UUID op = UUID.randomUUID();
            var grew = services.housing().expandPlot(owner, slot.propertyId(), cell, slot.revision(), op,
                HexClaimRules.Kind.PUBLIC, CONTEXT, owner, 500, player);
            assertTrue(grew.ok(), grew.result().message());
            slot = services.housing().completeExpansion(slot.propertyId(), op);
        }
        var sold = services.housing().sellCell(owner, slot.propertyId(), middle, slot.revision(), UUID.randomUUID(),
            HexClaimRules.Kind.PUBLIC, CROWNS, Set.of(), Set.of(), owner);
        assertTrue(sold.ok(), sold.result().message());
        var saved = services.housing().property(slot.propertyId()).orElseThrow();
        assertEquals(Set.of(start, end), saved.location().cells().asSet());
        assertEquals(1, services.housing().plotCount(owner));
        assertEquals(500, services.premium().balance(player).available());
        assertEquals(java.util.Map.of(start, 0L, end, 500L), services.housing().salePrices(slot.propertyId()));
    }

    @Test void guildHexSaleReturnsCrownsToTheGuildOnce() {
        UUID leader = account("Leader", 1500);
        var guild = services.guilds().create(leader, "Builders", "create");
        for(int n=0;n<2;n++){UUID id=account("GuildMember"+n,0);services.guilds().acceptInvite(id,services.guilds().invite(leader,id));}
        services.guildCrowns().give(leader, 1000, "deposit");
        Owner estate = Owner.guild(guild.id());
        HexCoord start = freeCell();
        var plot = activate(claim(estate, start, estate, leader));
        var added = start.neighbors().stream().filter(c -> c.r() == start.r()).findFirst().orElseThrow();
        UUID expand = UUID.randomUUID();
        var purchase = services.housing().expandPlot(estate, plot.propertyId(), added, plot.revision(), expand,
            HexClaimRules.Kind.GUILD_ESTATE, CONTEXT, estate, 1000, leader);
        assertTrue(purchase.ok(), purchase.result().message());
        var grown = services.housing().completeExpansion(plot.propertyId(), expand);
        UUID sale = UUID.randomUUID();
        for (int attempt = 0; attempt < 2; attempt++) {
            var sold = services.housing().sellCell(estate, plot.propertyId(), added, grown.revision(), sale,
                HexClaimRules.Kind.GUILD_ESTATE, CROWNS, Set.of(), Set.of(), Owner.player(leader));
            assertTrue(sold.ok(), sold.result().message());
            assertEquals(1000, services.guildCrowns().balance(guild.id()));
            assertEquals(500, services.premium().balance(leader).available());
        }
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

    @Test void theDesignNumbersAreShipped() {
        var rules = PlotRules.load(PlotRules.class.getClassLoader());
        assertEquals(5, rules.player().maxPlots());
        assertEquals(1500, rules.player().extraPlotCrowns());
        assertEquals(4, rules.player().houseMax());
        assertEquals(6, rules.player().productionMax());
        assertEquals(2, rules.productionFree(false, true), "the season bonus adds a free production hexagon");
        assertEquals(1, rules.productionFree(false, false));
        assertEquals(0, rules.hexagonPrice(false, true, 0, false), "the first production hexagon is free");
        assertEquals(500, rules.hexagonPrice(false, true, 1, false));
        assertEquals(0, rules.hexagonPrice(false, true, 1, true), "with the bonus, the second is free too");
        assertEquals(500, rules.hexagonPrice(false, false, 1, false), "a second housing hexagon costs 500");
        assertEquals(2, rules.guild().maxPlots());
        assertEquals(2500, rules.guild().extraPlotCrowns());
        assertEquals(10, rules.guild().houseMax());
        assertEquals(12, rules.guild().productionMax());
        assertEquals(0, rules.hexagonPrice(true, false, 3, false), "a guild's first four housing hexagons are free");
        assertEquals(1000, rules.hexagonPrice(true, false, 4, false));
        assertEquals(0, rules.hexagonPrice(true, true, 1, false));
        assertEquals(1000, rules.hexagonPrice(true, true, 2, false));
        assertEquals(1, rules.player().samePerPlot());
        assertEquals(2, rules.guild().samePerPlot());
    }

    @Test void boughtHexagonPricesMoveWithARestoredPlot() {
        var from = PlotCells.of(L, List.of(new HexCoord(0, 1), new HexCoord(1, 1)));
        var to = PlotCells.of(L, List.of(new HexCoord(5, 3), new HexCoord(6, 3)));
        var row = new com.hexvane.eterniamod.persistence.TransactionalStore.Row("housing_slot", "p", 3, java.util.Map.of(
            "lattice", from.latticeId(), "cells", from.text(), "paid", "1:1=500"));
        var destination = HousingService.ClaimLocation.ofCells("housing", to, HousingService.ClaimScope.PUBLIC, null, false);
        String moved = HousingService.movedPaid(row, destination);
        assertEquals(500, HousingService.paidFor(moved, new HexCoord(6, 3)), "the bought hexagon keeps its price after the move");
        assertEquals(0, HousingService.paidFor(moved, new HexCoord(5, 3)), "the free one still gives nothing back");
    }

    @Test void reshapedHexagonsKeepTheirIndividualRefunds() {
        var from = PlotCells.of(L, List.of(new HexCoord(0,0), new HexCoord(1,0), new HexCoord(2,0)));
        var third = new HexCoord(0,1);
        var destination = HousingService.ClaimLocation.ofCells("housing",
            PlotCells.of(L, List.of(new HexCoord(0,0), new HexCoord(1,0), third)), HousingService.ClaimScope.PUBLIC, null, false);
        var row = new com.hexvane.eterniamod.persistence.TransactionalStore.Row("housing_slot", "p", 3, java.util.Map.of(
            "lattice", from.latticeId(), "cells", from.text(), "paid", "1:0=200;2:0=500"));
        var moved = HousingService.movedPaid(row, destination);
        assertEquals(0, HousingService.paidFor(moved, new HexCoord(0,0)));
        assertEquals(200, HousingService.paidFor(moved, new HexCoord(1,0)));
        assertEquals(500, HousingService.paidFor(moved, third));
        assertEquals(0, HousingService.paidFor(moved, new HexCoord(2,0)));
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

    @Test void aHexagonVoucherPaysForAHexagonOfItsKindOnly() {
        UUID mira = account("Mira", 0);
        Owner me = Owner.player(mira);
        voucher(mira, RankRewards.HOUSE_HEX, 1);
        var home = activate(claim(me, freeCell(), me, mira));
        var start = services.housing().property(home.propertyId()).orElseThrow().location().cells().cells().getFirst();
        var neighbours = start.neighbors().stream().filter(c -> c.r() != 0).toList();
        var wrongKind = services.housing().expandPlot(me, home.propertyId(), neighbours.get(0), home.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CONTEXT, me, 500L, mira, RankRewards.PRODUCTION_HEX);
        assertEquals(HexClaimRules.Reason.CROWNS, wrongKind.result().reason(), "a house hexagon voucher does not pay for a production hexagon");
        var house = services.housing().expandPlot(me, home.propertyId(), neighbours.get(0), home.revision(), UUID.randomUUID(), HexClaimRules.Kind.PUBLIC, CONTEXT, me, 500L, mira, RankRewards.HOUSE_HEX, "", 0);
        assertTrue(house.ok(), house.result().message());
        assertEquals(0, house.charged());
        assertEquals(0, services.ownership().available(me, RankRewards.HOUSE_HEX));
        services.housing().completeExpansion(home.propertyId(), services.journal().unfinished().stream().filter(o -> o.kind().equals("EXPAND")).findFirst().orElseThrow().id());
        assertEquals(0, services.housing().paidPrice(home.propertyId(), neighbours.get(0)), "selling it later gives no Crowns back");
    }

    @Test void aMissingVoucherCannotTurnAConfirmedFreeExpansionIntoAPaidPurchase() {
        UUID player = account("Mira", 1000);
        Owner owner = Owner.player(player);
        var home = activate(claim(owner, freeCell(), owner, player));
        var cells = services.housing().property(home.propertyId()).orElseThrow().location().cells();
        var next = cells.cells().getFirst().neighbors().stream().filter(c -> c.r() != 0).findFirst().orElseThrow();
        UUID operation = UUID.randomUUID();
        var denied = services.housing().expandPlot(owner, home.propertyId(), next, home.revision(), operation,
            HexClaimRules.Kind.PUBLIC, CONTEXT, owner, 500, player, RankRewards.HOUSE_HEX, "", 0);
        assertEquals(HexClaimRules.Reason.PRICE_CHANGED, denied.result().reason());
        assertEquals(1000, services.premium().balance(player).available());
        assertEquals(cells, services.housing().property(home.propertyId()).orElseThrow().location().cells());
        assertTrue(services.journal().find(operation).isEmpty());
        var approved = services.housing().expandPlot(owner, home.propertyId(), next, home.revision(), operation,
            HexClaimRules.Kind.PUBLIC, CONTEXT, owner, 500, player, RankRewards.HOUSE_HEX, "", 500);
        assertTrue(approved.ok());
        assertEquals(500, services.premium().balance(player).available());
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
