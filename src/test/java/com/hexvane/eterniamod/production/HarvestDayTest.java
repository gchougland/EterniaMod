package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The Farmer's file and its quirk, Harvest Day: every Nth load is worth several. */
class HarvestDayTest {
    private static final ProductionRules R = ProductionRules.DEFAULT;
    private static final Profession FARMER = Profession.load(HarvestDayTest.class.getClassLoader(), "Farmer");
    private static final Profession MINER = Profession.load(HarvestDayTest.class.getClassLoader(), "Miner");

    @Test
    void theFarmerFileIsWhole() {
        assertEquals("farmer", FARMER.id());
        assertEquals("Crop Plot", FARMER.station());
        assertTrue(FARMER.harvest());
        assertFalse(MINER.harvest());
        assertEquals("Mining", MINER.doing());
        assertEquals(List.of("Wheat", "Carrots", "Potatoes", "Onions", "Corn", "Tomatoes", "Chillies", "Pumpkins"),
            FARMER.goods().stream().map(Profession.Good::name).toList());
        assertEquals(R.tiers(), FARMER.layout().prefabs().size());
        assertEquals(R.tiers(), FARMER.upgradeItems().size());
        assertEquals(12, FARMER.finds().size());
        // The watering can bobs over the south east bed, above its crops, and hangs on no rope.
        assertEquals(1.5, FARMER.layout().lift()[0]);
        assertEquals(1.5, FARMER.layout().lift()[2]);
        assertTrue(FARMER.layout().liftLow() >= 1.9);
        assertTrue(FARMER.layout().liftItem());
        assertFalse(FARMER.layout().liftRope());
        assertTrue(MINER.layout().liftRope());
        for (int milestone = 1; milestone <= R.milestones().length; milestone++) {
            var dealt = FARMER.deal(milestone);
            assertEquals(3, dealt.size(), "milestone " + milestone);
            assertEquals(Profession.PATHS, dealt.stream().map(Profession.Card::path).toList());
        }
        // Every card and set bonus is an effect the game knows (an unknown one throws), and none of them touch veins,
        // which a Harvest Day station never has.
        var s = new StationProgress();
        s.profession = "farmer";
        for (var card : FARMER.cards()) {
            s.talents.add(card.id());
            assertFalse(card.effects().containsKey("veinChance") || card.effects().containsKey("veinCycles"), card.id());
        }
        Mods all = Professions.mods(R, FARMER, s, new int[3], 1);
        assertNotNull(all);
        assertTrue(ProductionMath.harvestEvery(R, all) >= 2);
        // A pit-less station never picks a shallow twin, at any height.
        assertFalse(StationPlacement.shallow(FARMER, 0));
        assertTrue(StationPlacement.shallow(MINER, 0));
        assertEquals("EterniaMod/Stations/Station_Farm_T3.prefab.json", FARMER.prefabFile(3, StationPlacement.shallow(FARMER, 0)));
    }

    /** Runs the station for exactly {@code loads} loads, with the stockpile never full. */
    private static ProductionMath.Tick run(Profession p, StationProgress s, Mods m, int loads) {
        s.purse = 0;
        return ProductionMath.advance(R, p, s, m, ProductionMath.cycleSeconds(p, m) * loads + 1e-6, new Random(1));
    }

    private static StationProgress roomy() {
        var s = new StationProgress();
        s.profession = "farmer";
        s.level = 9;
        return s;
    }

    @Test
    void everyTwentiethLoadIsWorthFive() {
        var s = roomy();
        var m = new Mods();
        m.cap = 1e9;
        double one = ProductionMath.perCycle(R, s, m);
        var first = run(FARMER, s, m, 19);
        assertFalse(first.veinStruck());
        assertEquals(19 * one, first.made(), 1e-6);
        assertEquals(1, s.harvestLeft);
        assertEquals("Harvest Day on the next load!", ProductionMath.quirkStatus(R, FARMER, s, m));
        var day = run(FARMER, s, m, 1);
        assertTrue(day.veinStruck());
        assertEquals(5 * one, day.made(), 1e-6);
        // The countdown starts again in full, and veins never strike at a Harvest Day station.
        assertEquals(20, s.harvestLeft);
        assertEquals(0, s.veinLeft);
        assertEquals("Harvest Day in 20 loads.", ProductionMath.quirkStatus(R, FARMER, s, m));
    }

    @Test
    void aCountdownThatHasNotStartedIsAFullWait() {
        // Rows saved before Harvest Day existed load with 0: that is a fresh countdown, not Harvest Day now.
        var s = roomy();
        var m = new Mods();
        m.cap = 1e9;
        assertEquals(0, s.harvestLeft);
        assertEquals("Harvest Day in 20 loads.", ProductionMath.quirkStatus(R, FARMER, s, m));
        assertFalse(run(FARMER, s, m, 1).veinStruck());
        assertEquals(19, s.harvestLeft);
    }

    @Test
    void cardsShortenAndEnrichHarvestDay() {
        var s = roomy();
        s.harvestLeft = 18;
        var m = new Mods();
        m.cap = 1e9;
        m.harvestEvery = -5;
        m.harvestWorth = 3;
        // A countdown longer than the new wait is cut down to it.
        assertEquals(15, ProductionMath.harvestIn(R, s, m));
        double one = ProductionMath.perCycle(R, s, m);
        var t = run(FARMER, s, m, 15);
        assertTrue(t.veinStruck());
        assertEquals(14 * one + 8 * one, t.made(), 1e-6);
    }

    @Test
    void rainDanceBringsHarvestDayNearerButNeverPastIt() {
        var s = roomy();
        s.harvestLeft = 3;
        var m = new Mods();
        m.handHarvest = 1;
        ProductionMath.handWork(R, s, m);
        assertEquals(2, s.harvestLeft);
        ProductionMath.handWork(R, s, m);
        ProductionMath.handWork(R, s, m);
        assertEquals(1, s.harvestLeft);
        // Without the card, hand work leaves the countdown alone.
        var plain = roomy();
        plain.harvestLeft = 3;
        ProductionMath.handWork(R, plain, new Mods());
        assertEquals(3, plain.harvestLeft);
    }

    @Test
    void theScarecrowMakesHarvestDayRicher() {
        var s = roomy();
        s.tools[ProductionRules.FORTUNE] = 10;
        Mods m = Professions.mods(R, FARMER, s, null, 1);
        assertEquals(R.harvestWorth() + 2, ProductionMath.harvestWorth(R, m), 1e-9);
        // The Miner's lantern does not touch Harvest Day.
        var mine = new StationProgress();
        mine.tools[ProductionRules.FORTUNE] = 10;
        assertEquals(0, Professions.mods(R, MINER, mine, null, 1).harvestWorth, 1e-9);
    }

    @Test
    void theMinerStillStrikesVeins() {
        var s = new StationProgress();
        s.level = 9;
        var m = new Mods();
        m.cap = 1e9;
        m.veinChance = 1e9; // every load strikes
        var t = run(MINER, s, m, 1);
        assertTrue(t.veinStruck());
        assertEquals(R.veinCycles(), s.veinLeft);
        assertEquals(0, s.harvestLeft);
        assertEquals("Vein struck: " + R.veinCycles() + " rich loads still to come.", ProductionMath.quirkStatus(R, MINER, s, m));
        assertEquals("", ProductionMath.quirkStatus(R, MINER, new StationProgress(), m));
    }

    @Test
    void theCountdownIsCopied() {
        var s = roomy();
        s.harvestLeft = 7;
        assertEquals(7, s.copy().harvestLeft);
    }
}
