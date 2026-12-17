package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import org.junit.jupiter.api.Test;

class MilestonesPastTwoHundredTest {
    private static final ProductionRules R = ProductionRules.DEFAULT;
    private static final Profession FARMER = Profession.load(MilestonesPastTwoHundredTest.class.getClassLoader(), "Farmer");
    private static final Profession MINER = Profession.load(MilestonesPastTwoHundredTest.class.getClassLoader(), "Miner");

    @Test void aMilestoneComesEveryFiftyLevelsPastTwoHundred() {
        assertEquals(7, ProductionMath.milestonesPassed(R, 200));
        assertEquals(7, ProductionMath.milestonesPassed(R, 249));
        assertEquals(8, ProductionMath.milestonesPassed(R, 250));
        assertEquals(10, ProductionMath.milestonesPassed(R, 351));
        assertEquals(250, ProductionMath.nextMilestone(R, 200));
        assertEquals(300, ProductionMath.nextMilestone(R, 260));
        assertEquals(250, ProductionMath.previousMilestone(R, 260));
        assertEquals(200, ProductionMath.previousMilestone(R, 249));
        assertEquals(150, ProductionMath.previousMilestone(R, 199));
    }

    @Test void eachOneDoublesOutputButKeepsTheTopGood() {
        var s = new StationProgress();
        s.profession = "farmer";
        s.level = 249;
        double before = ProductionMath.perCycle(R, s, new Mods()) / 249;
        s.level = 250;
        double after = ProductionMath.perCycle(R, s, new Mods()) / 250;
        assertEquals(2 * before, after, 1e-6);
        assertEquals(R.tiers(), ProductionMath.goodsTier(R, 250));
        assertEquals(FARMER.goods().getLast().name(), ProductionMath.goodName(R, FARMER, ProductionMath.tier(R, 200)));
        assertEquals(FARMER.goods().getLast().name() + " +1", ProductionMath.goodName(R, FARMER, ProductionMath.tier(R, 250)));
        assertEquals(MINER.goods().getLast().name() + " +3", ProductionMath.goodName(R, MINER, ProductionMath.tier(R, 350)));
    }

    @Test void noCardsAreOwedPastTwoHundred() {
        var s = new StationProgress();
        s.profession = "farmer";
        s.level = s.peakLevel = 400;
        assertEquals(R.milestones().length, ProductionMath.talentPicksOwed(R, s));
        for (int i = 0; i < R.milestones().length; i++) s.talents.add("card" + i);
        assertEquals(0, ProductionMath.talentPicksOwed(R, s));
    }

    @Test void pricesKeepClimbingPastTwoHundred() {
        for (int level = 190; level < 500; level++)
            assertTrue(ProductionMath.levelCost(R, level + 1) >= ProductionMath.levelCost(R, level), "level " + level);
        // Each new milestone costs more time than the last, even though output doubles.
        double hours249 = ProductionMath.levelCost(R, 249) / ProductionMath.plainPerMinute(R, 249);
        double hours299 = ProductionMath.levelCost(R, 299) / ProductionMath.plainPerMinute(R, 299);
        assertTrue(hours299 > hours249);
    }
}
