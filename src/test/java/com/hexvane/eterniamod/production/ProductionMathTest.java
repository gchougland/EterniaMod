package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ProductionMathTest {
    private static final ProductionRules R = ProductionRules.DEFAULT;
    private static final Profession MINER = Profession.load(ProductionMathTest.class.getClassLoader(), "Miner");

    @Test void timberPaysOneFullTreePerMinuteAndPaceShortensTheWait() throws Exception {
        var lumberjack = new Professions(getClass().getClassLoader()).get("lumberjack");
        assertEquals("Lumber Yard", lumberjack.station());
        assertEquals(R.tiers(), lumberjack.goods().size());
        for (int milestone = 1; milestone <= R.milestones().length; milestone++)
            assertEquals(3, lumberjack.deal(milestone).size());
        var station = new StationProgress();
        station.profession = lumberjack.id();
        var mods = new Mods();
        var rng = new Random(42);
        assertEquals(0, ProductionMath.advance(R, lumberjack, station, mods, 59, rng).made());
        assertEquals("Next tree falls in 1 second.", ProductionMath.quirkStatus(R, lumberjack, station, mods));
        assertEquals(6, ProductionMath.advance(R, lumberjack, station, mods, 1, rng).made());
        mods.pace = 0.5;
        mods.output = 2;
        assertEquals(24, ProductionMath.perMinute(R, lumberjack, station, mods));
        var timber = ProductionMath.advance(R, lumberjack, station, mods, 60, rng);
        assertEquals(2, timber.cycles());
        assertEquals(24, timber.made());
        assertFalse(timber.veinStruck());
        assertEquals(30, ProductionMath.collect(R, lumberjack, station, mods, 0, false).base());
    }

    @Test void fishingRollsEachCastAndBanksTheBigCatchAndRareFind() throws Exception {
        var fisher = new Professions(getClass().getClassLoader()).get("fisher");
        assertEquals("Fishing Pond", fisher.station());
        assertEquals(R.tiers(), fisher.goods().size());
        for (int milestone = 1; milestone <= R.milestones().length; milestone++)
            assertEquals(3, fisher.deal(milestone).size());
        var station = new StationProgress();
        station.profession = fisher.id();
        var mods = new Mods();
        var rolls = new Random(0) {
            final double[] values = {0.2, 1.5 * R.findsPerHour() * 20 / 3600, 0.19, 0.99};
            int next;
            @Override public double nextDouble() { return values[next++]; }
        };
        assertEquals(0, ProductionMath.advance(R, fisher, station, mods, 19, rolls).cycles());
        var catches = ProductionMath.advance(R, fisher, station, mods, 21, rolls);
        assertEquals(2, catches.cycles());
        assertEquals(7, catches.made());
        assertTrue(catches.veinStruck());
        assertEquals(6, ProductionMath.perMinute(R, fisher, station, mods));
        assertEquals(1, catches.finds().size());
        var haul = ProductionMath.collect(R, fisher, station, mods, 0, false);
        assertEquals(7, haul.base());
        assertEquals(catches.finds(), haul.finds());
        assertTrue(station.finds.containsAll(haul.finds()));
        assertEquals(0, station.stockpile);
    }

    @Test void oldEstateBonusesAreRetiredAndDailyOrderProgressSurvives() {
        var saved = new com.hexvane.eterniamod.persistence.TransactionalStore.Row(ProductionStore.PLOTS,
            java.util.UUID.randomUUID().toString(), 1, java.util.Map.of("seals", "90", "estate", "10,9,8",
                "orders", "hand:20:8:1:false;levels:10:10:1:true;", "streak", "3"));
        var row = ProductionStore.plot(saved);
        assertEquals(8, row.plot.orders.getFirst().done);
        assertTrue(row.plot.orders.getLast().complete());
        var fields = ProductionStore.fields(row);
        assertFalse(fields.containsKey("seals"));
        assertFalse(fields.containsKey("estate"));
        assertEquals(3, row.plot.streak);
        assertEquals("hand:20.0:8.0;levels:10.0:10.0;", fields.get("orders"));
    }

    @Test void handWorkRechargesOfflineAndUpgradesChangeItsPaceAndYield() {
        long start = 1_000_000L;
        var row = new ProductionStore.StationRow();
        row.id = java.util.UUID.randomUUID();
        var s = row.progress;
        for (int press = 0; press < 60; press++) {
            long now = start + press * 1_000L;
            assertEquals(1, s.spendEnergy(now));
            assertEquals(0, s.spendEnergy(now + 999));
        }
        assertEquals(0, s.energyLeft(start + 59_999));
        var reload = ProductionStore.station(new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
            ProductionStore.STATIONS, row.id.toString(), 1, ProductionStore.fields(row))).progress;
        assertEquals(1, reload.energyLeft(start + 60_000));
        assertEquals(479, reload.energyLeft(start + 8 * 3_600_000 - 1));
        assertEquals(480, reload.energyLeft(start + 8 * 3_600_000));
        assertEquals(0.125, reload.spendEnergy(start + 60_000));
        var upgraded = new StationProgress();
        upgraded.purse = 1e12;
        for (int rank = 0; rank < 10; rank++) {
            for (int tool = StationProgress.HAND_YIELD; tool <= StationProgress.HAND_EFFICIENCY; tool++)
                assertTrue(ProductionMath.buyTool(R, upgraded, tool));
        }
        long now = start;
        int strokes = 0;
        while (upgraded.spendEnergy(now) > 0) {
            now += upgraded.handInterval();
            assertTrue(++strokes <= 100);
        }
        assertTrue(strokes > 60);
        assertTrue(now - start >= 29_000 && now - start <= 32_000);
        assertTrue(ProductionMath.handWork(R, upgraded, new Mods()) > ProductionMath.handWork(R, s, new Mods()));
    }

    @Test void toolsKeepImprovingPastTenAndRestoreTheirRanksAndBalance() {
        var row = new ProductionStore.StationRow();
        row.id = java.util.UUID.randomUUID();
        var station = row.progress;
        var farm = Profession.load(getClass().getClassLoader(), "Farmer");
        java.util.Arrays.fill(station.tools, 0, 4, 10);
        var previous = Professions.mods(R, farm, station, 1);
        double previousGain = Double.POSITIVE_INFINITY;
        for (int rank = 10; rank < 15; rank++) {
            double cost = ProductionMath.stationToolCost(R, rank);
            assertTrue(cost > ProductionMath.stationToolCost(R, rank - 1));
            station.purse = cost * 4 - 1;
            for (int tool = 0; tool < 3; tool++) assertTrue(ProductionMath.buyTool(R, station, tool));
            assertFalse(ProductionMath.buyTool(R, station, ProductionRules.FORTUNE));
            station.purse++;
            assertTrue(ProductionMath.buyTool(R, station, ProductionRules.FORTUNE));
            assertEquals(0, station.purse);
            var improved = Professions.mods(R, farm, station, 1);
            assertTrue(improved.pace < previous.pace && improved.pace > 0.25);
            assertTrue(improved.cap > previous.cap && improved.luck > previous.luck);
            assertTrue(improved.harvestWorth > previous.harvestWorth);
            double gain = improved.output - previous.output;
            assertTrue(gain > 0 && gain < previousGain);
            previousGain = gain;
            previous = improved;
        }
        var loaded = ProductionStore.station(new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
            ProductionStore.STATIONS, row.id.toString(), 1, ProductionStore.fields(row))).progress;
        assertArrayEquals(new int[]{15, 15, 15, 15, 0, 0, 0}, loaded.tools);
        assertEquals(0, loaded.purse);
        assertTrue(Double.isFinite(ProductionMath.stationToolCost(R, Integer.MAX_VALUE)));
    }

    @Test void silverCoinsFollowTheMaterialProducedAndExistingStockKeepsItsValue() {
        var mine = new StationProgress();
        mine.level = R.milestones()[2];
        var mods = new Mods();
        double unitsPerOre = mine.level * 8.0 / 4;
        ProductionMath.addStock(R, mine, ProductionMath.perCycle(R, mine, mods));
        // Copper, iron, silver and thorium split an ordinary load equally before their sale prices apply.
        assertEquals(unitsPerOre, mine.oreValue[0]);
        assertEquals(2 * unitsPerOre, mine.oreValue[1]);
        assertEquals(3 * unitsPerOre, mine.oreValue[2]);
        assertEquals(4 * unitsPerOre, mine.oreValue[3]);
        var sale = ProductionMath.collect(R, MINER, mine, mods, 0, false, 3);
        assertEquals(4 * unitsPerOre, sale.base());
        assertEquals(sale.amount(), mine.purse);

        var farm = new StationProgress();
        farm.profession = "farmer";
        ProductionMath.addStock(R, farm, ProductionMath.perCycle(R, farm, mods));
        farm.level = R.milestones()[0];
        ProductionMath.addStock(R, farm, ProductionMath.perCycle(R, farm, mods));
        assertEquals(1 + farm.level * 2 * 2, farm.stockpile);
        var farmer = Profession.load(getClass().getClassLoader(), "Farmer");
        var harvest = ProductionMath.collect(R, farmer, farm, mods, 0, false);
        assertEquals(harvest.amount(), farm.purse);
        assertEquals("Silver Coins", farmer.unit());
        assertEquals(farmer.unit(), MINER.unit());
    }

    @Test
    void stoneAndCopperMergeOnceAndEveryOtherOreKeepsItsRanksAndStock() {
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        mine.progress.stockpile = 36;
        var fields = ProductionStore.fields(mine);
        fields.remove("oreSchema");
        for (int i = 0; i < 8; i++) {
            fields.put("oreValue" + i, Integer.toString(i + 1));
            fields.put("oreRank" + i, Integer.toString(i + 2));
        }
        for (int read = 0; read < 2; read++) {
            var restored = ProductionStore.station(new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
                ProductionStore.STATIONS, mine.id.toString(), 1, fields));
            assertArrayEquals(new double[]{3, 3, 4, 5, 6, 7, 8}, restored.progress.oreValue);
            assertArrayEquals(new int[]{5, 4, 5, 6, 7, 8, 9}, restored.progress.oreRanks);
            assertEquals(36, restored.progress.stockpile);
            fields = ProductionStore.fields(restored);
        }
    }

    @Test
    void legacyMineValueSurvivesSplitSalesAndNewRanksSurviveReload() {
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        mine.progress.stockpile = 150;
        mine.progress.level = R.milestones()[1];
        mine.progress.purse = 1e12;
        var fields = ProductionStore.fields(mine);
        fields.keySet().removeIf(name -> name.startsWith("ore"));
        var restored = ProductionStore.station(new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
            ProductionStore.STATIONS, mine.id.toString(), 1, fields));
        var s = restored.progress;
        assertEquals(150, s.oreValue[0]);
        for (int rank = 0; rank < 11; rank++) assertTrue(ProductionMath.upgradeOre(R, s, 1));
        assertFalse(ProductionMath.upgradeOre(R, s, 3));
        assertEquals(0, s.oreRanks[2]);
        ProductionMath.addStock(R, s, 270);
        assertEquals(420, java.util.Arrays.stream(s.oreValue).sum(), 1e-8);
        assertTrue(s.oreValue[1] > s.oreValue[2]);
        double other = s.oreValue[2];
        s.waitingFinds.add("lost_lantern");
        var part = ProductionMath.collect(R, MINER, s, new Mods(), 1, false, 1);
        assertTrue(part.base() > 0);
        assertEquals(other, s.oreValue[2]);
        assertEquals(420 - part.base(), s.stockpile, 1e-8);
        assertTrue(part.finds().isEmpty());
        var reload = ProductionStore.station(new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
            ProductionStore.STATIONS, mine.id.toString(), 2, ProductionStore.fields(restored))).progress;
        assertEquals(11, reload.oreRanks[1]);
        assertEquals(s.oreValue[1], reload.oreValue[1]);
        assertEquals(other, reload.oreValue[2]);
        var rest = ProductionMath.collect(R, MINER, reload, new Mods(), 1, false);
        assertEquals(java.util.List.of("lost_lantern"), rest.finds());
        assertEquals(420, part.base() + rest.base());
        assertEquals(0, java.util.Arrays.stream(reload.oreValue).sum());
    }

    @Test
    void stationBoardsSeparateGoodsAndKeepTiesAndPackedScores() {
        var database = new com.hexvane.eterniamod.persistence.InMemoryStore();
        var owners = java.util.List.of("PLAYER:a", "GUILD:b", "PLAYER:c");
        database.transaction(tx -> {
            for (String owner : owners) {
                String id = owner.substring(owner.indexOf(':') + 1);
                tx.save(owner.startsWith("GUILD") ? "guild" : "account", id, 0, java.util.Map.of("name", id));
                tx.save(ProductionStore.STATIONS, id, 0, java.util.Map.of("owner", owner, "profession", "miner",
                    "lifetime", id.equals("c") ? "9" : "20", "placed", "false"));
            }
            tx.save("housing_slot","field",0,java.util.Map.of("owner","PLAYER:a","plotName","Sunny Field"));
            tx.save(ProductionStore.STATIONS, "yard", 0, java.util.Map.of("owner", "GUILD:b", "profession", "lumberjack", "lifetime", "48"));
            tx.save(ProductionStore.STATIONS, "pond", 0, java.util.Map.of("owner", "PLAYER:c", "profession", "fisher", "lifetime", "62"));
            tx.save(ProductionStore.STATIONS, "farm", 0, java.util.Map.of("owner", "PLAYER:a", "profession", "farmer", "lifetime", "100","plot","field"));
            return null;
        });
        var boards = new ProductionStore(database).leaderboards();
        assertEquals(java.util.List.of("1.  a     20", "1.  b (guild)     20", "3.  c     9"), boards.get("miner"));
        assertEquals(java.util.List.of("1.  Sunny Field (a)     100"), boards.get("farmer"));
        assertEquals(java.util.List.of("1.  c     62"), boards.get("fisher"));
        assertEquals(java.util.List.of("1.  b (guild)     48"), boards.get("lumberjack"));
    }

    @Test
    void seasonAdvanceArchivesScoresAndKeepsAlbumsAndLandOnRepeatedBoots() {
        var database = new com.hexvane.eterniamod.persistence.InMemoryStore();
        var services = new com.hexvane.eterniamod.domain.EterniaServices(database);
        var scores = new ProductionStore(services.store());
        var plot = new ProductionStore.PlotRow();
        plot.id = java.util.UUID.randomUUID();
        plot.plot.roles = "0:0=HOUSE";
        plot.plot.streak = 7;
        scores.save(plot);
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        var player = java.util.UUID.randomUUID();
        mine.placeOn("PLAYER:" + player, plot.id);
        mine.placed = true;
        mine.world = "housing";
        mine.progress.level = 15;
        mine.progress.renown = 2;
        mine.progress.oreRanks[1] = 12;
        mine.progress.oreValue[1] = 85;
        mine.progress.stockpile = 85;
        mine.progress.lifetime = 600;
        mine.progress.talents.add("bounty");
        mine.progress.finds.add("lost_lantern");
        scores.save(mine);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> ProductionStore.startSeason(services, 3));
        ProductionStore.startSeason(services, 1);
        assertEquals(600, scores.stations().getFirst().progress.lifetime);
        ProductionStore.startSeason(services, 2);
        assertTrue(services.ownership().owns(com.hexvane.eterniamod.domain.Owner.player(player), "eternia:title/champion_miner"));
        var fresh = scores.stations().getFirst();
        assertTrue(fresh.placed);
        assertEquals(plot.id, fresh.plot);
        assertEquals("housing", fresh.world);
        assertEquals(1, fresh.progress.level);
        assertEquals(0, fresh.progress.renown);
        assertEquals(0, fresh.progress.lifetime);
        assertEquals(0, fresh.progress.stockpile);
        assertArrayEquals(new double[7], fresh.progress.oreValue, 0.0);
        assertArrayEquals(new int[7], fresh.progress.oreRanks);
        assertTrue(fresh.progress.talents.isEmpty());
        assertTrue(fresh.progress.finds.contains("lost_lantern"));
        assertTrue(scores.leaderboards().get("miner").isEmpty());
        var estate = scores.plots().getFirst().plot;
        assertEquals(plot.plot.roles, estate.roles);
        assertEquals(0, estate.streak);
        database.transaction(tx -> {
            var archived = tx.find("production_station_archive", "1/" + mine.id).orElseThrow();
            assertEquals("600.0", archived.value("lifetime"));
            assertEquals("12", archived.value("oreRank1"));
            assertEquals("85.0", archived.value("oreValue1"));
            assertEquals("7", tx.find("production_plot_archive", "1/" + plot.id).orElseThrow().value("streak"));
            return null;
        });
        fresh.progress.lifetime = 23;
        scores.save(fresh);
        ProductionStore.startSeason(new com.hexvane.eterniamod.domain.EterniaServices(database), 2);
        assertEquals(23, scores.stations().getFirst().progress.lifetime);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> ProductionStore.startSeason(services, 1));
    }

    @Test
    void seasonArchiveConflictRollsBackStationAndPlotChangesTogether() {
        var database = new com.hexvane.eterniamod.persistence.InMemoryStore();
        var services = new com.hexvane.eterniamod.domain.EterniaServices(database);
        var scores = new ProductionStore(services.store());
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        mine.progress.level = 9;
        scores.save(mine);
        var plot = new ProductionStore.PlotRow();
        plot.id = java.util.UUID.randomUUID();
        plot.plot.streak = 3;
        scores.save(plot);
        database.transaction(tx -> tx.save("production_plot_archive", "1/" + plot.id, 0, java.util.Map.of("streak","8")));
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> ProductionStore.startSeason(services, 2));
        assertEquals(9, scores.stations().getFirst().progress.level);
        assertEquals(3, scores.plots().getFirst().plot.streak);
        database.transaction(tx -> {
            assertTrue(tx.scan("production_station_archive").isEmpty());
            assertTrue(tx.scan("production_season").isEmpty());
            assertEquals("8", tx.find("production_plot_archive", "1/" + plot.id).orElseThrow().value("streak"));
            return null;
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"farmer", "fisher", "lumberjack"})
    void seasonalTitlesGoToEveryTiedPlotAndCurrentGuildMembersOnce(String profession) throws Exception {
        var services = new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore());
        var db = services.store();
        var solo = java.util.UUID.randomUUID();
        var member = java.util.UUID.randomUUID();
        var former = java.util.UUID.randomUUID();
        var runner = java.util.UUID.randomUUID();
        var guild = java.util.UUID.randomUUID();
        var scores = new ProductionStore(db);
        for (var owner : java.util.List.of("PLAYER:" + solo, "GUILD:" + guild, "PLAYER:" + runner, "PLAYER:" + runner)) {
            var station = new ProductionStore.StationRow();
            station.id = java.util.UUID.randomUUID();
            station.placeOn(owner, java.util.UUID.randomUUID());
            station.progress.profession = profession;
            station.progress.lifetime = owner.endsWith(runner.toString()) ? 90 : 100;
            scores.save(station);
        }
        db.transaction(tx -> {
            for (var player : java.util.List.of(solo,member,former))
                tx.save("guild_member",player.toString(),0,java.util.Map.of("guild",guild.toString(),"active",String.valueOf(!player.equals(former))));
            return null;
        });
        ProductionStore.startSeason(services,2);
        ProductionStore.startSeason(services,2);
        var grants=db.transaction(tx -> tx.scan("grant"));
        String title = "eternia:title/champion_" + profession;
        try (var resource = getClass().getResourceAsStream("/Server/EterniaMod/Collections/champion_" + profession + ".json")) {
            assertNotNull(resource);
            var definition = new com.google.gson.Gson().fromJson(new String(resource.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),
                com.hexvane.eterniamod.domain.CollectionService.Definition.class);
            services.collection().register(definition);
        }
        services.accounts().recordAuthenticatedLogin(member,"HarvestWinner");
        services.accounts().recordAuthenticatedLogin(former,"FormerMember");
        assertEquals(title,services.collection().equip(member,title).suffix());
        org.junit.jupiter.api.Assertions.assertThrows(com.hexvane.eterniamod.domain.DomainException.class,
            () -> services.collection().equip(former,title));
        assertEquals(2,grants.size());
        assertTrue(grants.stream().allMatch(g -> title.equals(g.value("content"))));
        assertEquals(java.util.Set.of("PLAYER:"+solo,"PLAYER:"+member),grants.stream().map(g -> g.value("owner")).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void prizeConflictLeavesClosingSeasonAndScoresIntact() {
        var services = new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore());
        var scores = new ProductionStore(services.store());
        var winner = com.hexvane.eterniamod.domain.Owner.player(java.util.UUID.randomUUID());
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        mine.placeOn(winner.key(), java.util.UUID.randomUUID());
        mine.progress.lifetime = 100;
        scores.save(mine);
        services.ownership().grant(new com.hexvane.eterniamod.domain.OwnershipService.GrantRequest(
            "production-champion:1:miner:" + winner.id(),winner,"eternia:title/wayfarer",
            com.hexvane.eterniamod.domain.OwnershipService.Kind.UNLOCK,1,null));
        org.junit.jupiter.api.Assertions.assertThrows(com.hexvane.eterniamod.domain.DomainException.class,
            () -> ProductionStore.startSeason(services,2));
        assertEquals(100,scores.stations().getFirst().progress.lifetime);
        assertFalse(services.ownership().owns(winner,"eternia:title/champion_miner"));
        services.store().transaction(tx -> {
            assertTrue(tx.scan("production_station_archive").isEmpty());
            assertTrue(tx.scan("production_season").isEmpty());
            return null;
        });
    }

    @Test
    void scoresStayWhereTheyWereEarnedAcrossMovingPackingAndRestart() {
        var database = new com.hexvane.eterniamod.persistence.InMemoryStore();
        var scores = new ProductionStore(database);
        var first = java.util.UUID.randomUUID();
        var second = java.util.UUID.randomUUID();
        String owner = "GUILD:builders";
        database.transaction(tx -> {
            tx.save("guild", "builders", 0, java.util.Map.of("name", "Builders"));
            tx.save("housing_slot", first.toString(), 0, java.util.Map.of("owner", owner, "plotName", "North"));
            tx.save("housing_slot", second.toString(), 0, java.util.Map.of("owner", owner, "plotName", "South"));
            return null;
        });
        var moved = new ProductionStore.StationRow();
        moved.id = java.util.UUID.randomUUID();
        moved.placeOn(owner, first);
        moved.progress.lifetime = 30;
        moved.placeOn(owner, second);
        moved.progress.lifetime += 12;
        scores.save(moved);
        var restored = scores.stations().getFirst();
        restored.placeOn(owner, first);
        restored.progress.lifetime += 3;
        scores.save(restored);
        var other = new ProductionStore.StationRow();
        other.id = java.util.UUID.randomUUID();
        other.placeOn(owner, first);
        other.progress.lifetime = 7;
        scores.save(other);
        assertEquals(java.util.List.of("1.  North (Builders (guild))     40", "2.  South (Builders (guild))     12"), scores.leaderboards().get("miner"));
    }

    @Test
    void mineRecoveryCoversThePitButLeavesTheRimAndGroundBelowAlone() {
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            assertTrue(StationVisuals.insideShaft(x + 0.5, -5, z + 0.5));
            assertTrue(StationVisuals.insideShaft(x + 0.5, -1, z + 0.5));
            assertFalse(StationVisuals.insideShaft(x + 0.5, 0, z + 0.5));
            assertFalse(StationVisuals.insideShaft(x + 0.5, -6, z + 0.5));
        }
        assertFalse(StationVisuals.insideShaft(-1.01, -2, 0));
        assertFalse(StationVisuals.insideShaft(2, -2, 0));
        assertFalse(StationVisuals.insideShaft(0, -2, -1.01));
        assertFalse(StationVisuals.insideShaft(0, -2, 2));
    }

    @Test
    void dailyWorkFollowsEachStationThroughSavesAndResetsAtMidnight() {
        var mine = new ProductionStore.StationRow();
        mine.id = java.util.UUID.randomUUID();
        var farm = new StationProgress();
        for (int press = 1; press <= 20; press++) {
            assertTrue(mine.progress.recordWork(R, 10));
            assertEquals(press, mine.progress.pressesOn(10));
        }
        var fields = ProductionStore.fields(mine);
        var saved = new com.hexvane.eterniamod.persistence.TransactionalStore.Row(
            ProductionStore.STATIONS, mine.id.toString(), 1, fields);
        var loaded = ProductionStore.station(saved).progress;
        assertFalse(loaded.recordWork(R, 10));
        assertTrue(farm.recordWork(R, 10));
        assertEquals(1, farm.pressesOn(10));
        assertEquals(0, loaded.pressesOn(11));
        assertTrue(loaded.recordWork(R, 11));
        assertEquals(1, loaded.pressesOn(11));
    }

    @Test
    void theMinerFileIsWhole() {
        assertEquals(7, MINER.goods().size());
        assertEquals(java.util.List.of("Copper", "Iron", "Silver", "Thorium", "Cobalt", "Gold", "Adamantite"), MINER.goods().stream().map(Profession.Good::name).toList());
        assertEquals(R.tiers(), MINER.layout().prefabs().size());
        for (int milestone = 1; milestone <= R.milestones().length; milestone++) {
            var dealt = MINER.deal(milestone);
            assertEquals(3, dealt.size(), "milestone " + milestone);
            assertEquals(Profession.PATHS, dealt.stream().map(Profession.Card::path).toList());
        }
        var s = new StationProgress();
        for (var card : MINER.cards()) s.talents.add(card.id());
        assertNotNull(Professions.mods(R, MINER, s, 1));
    }

    @Test
    void tiersFollowMilestones() {
        assertEquals(1, ProductionMath.tier(R, 9));
        assertEquals(2, ProductionMath.tier(R, 10));
        assertEquals(8, ProductionMath.tier(R, 200));
        assertEquals(25, ProductionMath.nextMilestone(R, 10));
        assertEquals(0, ProductionMath.nextMilestone(R, 200));
    }

    @Test
    void eachTierTakesItsHoursOfPlainWork() {
        // Buying every level of a tier the moment it can be afforded takes that tier's hours.
        int from = 1;
        for (int tier = 0; tier < R.milestones().length; tier++) {
            double minutes = 0;
            for (int level = from; level < R.milestones()[tier]; level++) minutes += ProductionMath.levelCost(R, level) / ProductionMath.plainPerMinute(R, level);
            assertEquals(R.tierHours()[tier] * 60, minutes, R.tierHours()[tier] * 60 * 0.05 + 2, "tier " + (tier + 1));
            from = R.milestones()[tier];
        }
        // The first upgrade is a short wait, and prices never fall as the level climbs.
        assertTrue(ProductionMath.levelCost(R, 1) <= 12);
        for (int level = 1; level < 260; level++) assertTrue(ProductionMath.levelCost(R, level + 1) >= ProductionMath.levelCost(R, level), "level " + level);
    }

    @Test
    void buyingLevelsSpendsExactlyTheirCost() {
        var s = new StationProgress();
        s.purse = 1000;
        int can = ProductionMath.affordableLevels(R, 1, 1000);
        double cost = ProductionMath.levelsCost(R, 1, can);
        assertEquals(can, ProductionMath.buyLevels(R, s, 9999));
        assertEquals(1000 - cost, s.purse, 1e-6);
        assertEquals(1 + can, s.level);
        assertTrue(ProductionMath.levelCost(R, s.level) > s.purse);
    }

    @Test
    void aStationKeepsProducingAfterTheFirstFullNotification() {
        var s = new StationProgress();
        var m = new Mods();
        double cap = ProductionMath.cap(R, MINER, s, m);
        var tick = ProductionMath.advance(R, MINER, s, m, 60 * 60 * 5, new Random(1));
        assertTrue(tick.becameFull());
        assertTrue(s.stockpile > cap);
        double previous = s.stockpile;
        var later = ProductionMath.advance(R, MINER, s, m, 600, new Random(1));
        assertTrue(later.made() > 0);
        assertEquals(previous + later.made(), s.stockpile, 1e-9);
        assertEquals(s.stockpile, java.util.Arrays.stream(s.oreValue).sum(), 1e-9);
        assertFalse(later.becameFull());
    }

    @Test
    void aMilestoneDoublesOutput() {
        var s = new StationProgress();
        var m = new Mods();
        s.level = 9;
        double before = ProductionMath.perCycle(R, s, m) / 9;
        s.level = 10;
        assertEquals(before * 2 * 1.5, ProductionMath.perCycle(R, s, m) / 10, 1e-9);
    }

    @Test
    void collectingEmptiesTheStockpileIntoThePurse() {
        var s = new StationProgress();
        var m = new Mods();
        s.level = 30;
        s.stockpile = ProductionMath.cap(R, MINER, s, m);
        double base = s.stockpile;
        var haul = ProductionMath.collect(R, MINER, s, m, 7, true);
        assertEquals(0, s.stockpile, 1e-9);
        assertEquals(Math.floor(base * 1.05 * 1.21), haul.amount(), 1);
        assertEquals(haul.amount(), s.purse, 1e-6);
        assertEquals(haul.amount(), haul.pieces().stream().mapToDouble(ProductionMath.Piece::value).sum(), 1e-6);
        assertTrue(haul.pieces().size() <= 36);
        assertEquals("Bountiful haul", ProductionMath.haulWord(haul));
    }

    @Test
    void overflowPaysItsSaleValueAndOnlyOneCartEarnsTheStorageBonus() {
        var s = new StationProgress();
        var m = new Mods();
        double cap = ProductionMath.cap(R, MINER, s, m);
        s.stockpile = cap * 3;
        s.oreValue[0] = cap * 2;
        s.oreValue[1] = cap;
        var overflow = ProductionMath.collect(R, MINER, s, m, 0, false, 0);
        assertEquals(cap * 2, overflow.amount());
        assertTrue(s.full);
        var cart = ProductionMath.collect(R, MINER, s, m, 0, false, 1);
        assertEquals(Math.floor(cap * 1.05), cart.amount());
        assertFalse(s.full);
        s.tools[ProductionRules.STORES] = 5;
        assertEquals(0.10, ProductionMath.maxCartBonus(R, s), 1e-9);
        for (int i = 0; i < 50; i++) {
            s.stockpile = cap;
            var haul = ProductionMath.collect(R, MINER, s, m, 0, false);
            assertTrue(haul.fullCart() >= 0.05 && haul.fullCart() <= 0.10);
        }
        s.tools[ProductionRules.STORES] = Integer.MAX_VALUE;
        assertTrue(ProductionMath.maxCartBonus(R, s) < 0.15);
    }

    @Test
    void piecesAlwaysAddUp() {
        for (double amount : new double[] {1, 2, 7, 43, 999, 12_345, 9.9e9}) {
            var pieces = ProductionMath.pieces(amount, 4);
            assertEquals(amount, pieces.stream().mapToDouble(ProductionMath.Piece::value).sum(), amount * 1e-9, "amount " + amount);
            assertTrue(pieces.stream().allMatch(p -> p.value() >= 1 && p.tier() >= 1 && p.tier() <= 4));
        }
        assertTrue(ProductionMath.pieces(0.4, 1).isEmpty());
    }

    @Test
    void renownKeepsEverythingButTheLevel() {
        var s = new StationProgress();
        s.level = s.peakLevel = 120;
        s.tools[1] = 4;
        s.talents.add("wide_tunnels");
        assertTrue(ProductionMath.rebuild(R, s));
        assertEquals(1, s.level);
        assertEquals(1, s.renown);
        assertEquals(4, s.tools[1]);
        assertEquals(ProductionMath.milestonesPassed(R, 120) - 1, ProductionMath.talentPicksOwed(R, s));
        assertFalse(ProductionMath.rebuild(R, s));
    }

    @Test
    void threeCardsOfAPathGiveItsSet() {
        var s = new StationProgress();
        s.talents.addAll(java.util.List.of("wide_tunnels", "deep_carts"));
        double two = Professions.mods(R, MINER, s, 1).cap;
        s.talents.add("sturdy_props");
        assertEquals(two * 1.5, Professions.mods(R, MINER, s, 1).cap, 1e-9);
    }

    @Test
    void aMissedDayCostsTwoDaysOfStreak() {
        var plot = new PlotProduction();
        for (long day = 100; day < 105; day++) assertTrue(plot.countCollect(day));
        assertEquals(5, plot.streak);
        assertFalse(plot.countCollect(104));
        plot.countCollect(106);
        assertEquals(4, plot.streak);
        plot.countCollect(200);
        assertEquals(1, plot.streak);
    }

    @Test
    void ordersCompleteOnce() {
        var plot = new PlotProduction();
        plot.dealOrders(10, 100);
        assertEquals(3, plot.orders.size());
        assertEquals(1, plot.progress("collect", 1e9));
        assertEquals(0, plot.progress("collect", 1e9));
        assertTrue(plot.orders.getFirst().complete());
    }

    @Test
    void numbersStayShort() {
        assertEquals("1,284", ProductionMath.format(1284.9));
        assertEquals("12.3K", ProductionMath.format(12_345));
        assertEquals("3.21M", ProductionMath.format(3_210_000));
        assertEquals("22 minutes", ProductionMath.duration(22 * 60));
    }
}
