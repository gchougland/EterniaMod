package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.production.IdleMath.Visit;
import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.Random;
import org.junit.jupiter.api.Test;

class IdleMathTest {
    private static final IdleRules IR = IdleRules.DEFAULT;
    private static final ProductionRules R = ProductionRules.DEFAULT;
    private static final long H = IdleMath.HOUR, D = IdleMath.DAY;
    /** Midnight, so days line up with the test's hours. */
    private static final long T0 = 20_000 * D;
    private static final long[] NO_SPIES = {};

    private static Profession profession(String id) { return new Professions(IdleMathTest.class.getClassLoader()).get(id); }

    private static StationProgress station(String profession, int level) {
        var s = new StationProgress();
        s.profession = profession;
        s.level = s.peakLevel = level;
        s.bankedAt = T0;
        return s;
    }

    /** 100 goods an hour at level 1, 100 more for each level, so a finished build shows. */
    private static final IdleMath.Rates FLAT = level -> 100.0 * level;

    private static void close(double expected, double actual) {
        assertEquals(expected, actual, Math.max(1e-6, Math.abs(expected) * 1e-9), "expected " + expected + " got " + actual);
    }

    @Test void awayEarnsTheRateUntilThreeDaysAfterTheLastVisit() {
        var s = station("farmer", 1);
        var banked = IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 + 5 * D);
        close(100 * 72, banked.made());
        close(100 * 72, s.purse);
        close(100 * 72, s.lifetime);
        close(100 * IR.bucketHours(), s.bucket);
        assertTrue(banked.stopped());
        assertEquals(T0 + 5 * D, s.bankedAt);
    }

    @Test void aVacationKeepsItEarningForSevenDays() {
        var s = station("farmer", 1);
        IdleMath.bank(IR, R, s, new Visit(T0, T0 + 7 * D, false), NO_SPIES, FLAT, T0 + 10 * D);
        close(100 * 7 * 24, s.purse);
    }

    @Test void theOnlineBonusLastsTenHoursADay() {
        var s = station("farmer", 1);
        IdleMath.bank(IR, R, s, new Visit(T0, 0, true), NO_SPIES, FLAT, T0 + 15 * H);
        close(100 * (15 + 10 * IR.onlineBonus()), s.purse);
        // The next day the allowance is fresh.
        IdleMath.bank(IR, R, s, new Visit(T0 + D, 0, true), NO_SPIES, FLAT, T0 + D + 2 * H);
        close(100 * (15 + 10 * IR.onlineBonus()) + 100 * 9 + 100 * 2 * (1 + IR.onlineBonus()), s.purse);
    }

    @Test void pressesRaiseOnlyThatDay() {
        var s = station("farmer", 1);
        s.workDay = IdleMath.day(T0);
        s.dailyPresses = 20;
        IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 + 2 * D);
        close(100 * 24 * 1.20 + 100 * 24, s.purse);
    }

    @Test void aBuildFinishingWhileAwayRaisesTheRateFromThen() {
        var s = station("farmer", 1);
        s.upgradeEndsAt = T0 + 2 * H;
        s.queuedLevels = 1;
        long second = IdleMath.buildMillis(IR, 2);
        IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 + 10 * H);
        assertEquals(3, s.level);
        assertEquals(0, s.upgradeEndsAt);
        assertEquals(3, s.seasonPeak);
        double hoursAt2 = second / (double) H;
        close(100 * 2 + 200 * hoursAt2 + 300 * (8 - hoursAt2), s.purse);
    }

    @Test void buildsStillFinishAfterTheStationStops() {
        var s = station("farmer", 1);
        s.upgradeEndsAt = T0 + 4 * D;
        var banked = IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 + 5 * D);
        assertEquals(2, s.level);
        assertEquals(1, banked.levelsFinished());
        close(100 * 72, s.purse);
    }

    @Test void spyBoostsEndOnTime() {
        var s = station("farmer", 1);
        IdleMath.bank(IR, R, s, new Visit(T0, 0, false), new long[] {T0 + 24 * H, T0 + 6 * H}, FLAT, T0 + 30 * H);
        close(100 * (6 * 1.04 + 18 * 1.02 + 6), s.purse);
    }

    @Test void bankingAtAnyMomentGivesTheSameTotal() {
        long end = T0 + 4 * D + 5 * H;
        long[] spies = {T0 + 7 * H, T0 + 30 * H};
        var once = station("miner", 30);
        once.upgradeEndsAt = T0 + 90 * 60_000L;
        once.queuedLevels = 1;
        once.workDay = IdleMath.day(T0) + 1;
        once.dailyPresses = 12;
        once.tools[StationProgress.HAND_EFFICIENCY] = 3;
        var often = once.copy();
        Visit visit = new Visit(T0 - 6 * H, T0 + 4 * D, true);
        IdleMath.bank(IR, R, once, visit, spies, FLAT, end);
        var rng = new Random(7);
        for (long t = T0; t < end; t += 1 + rng.nextLong(3 * H)) IdleMath.bank(IR, R, often, visit, spies, FLAT, t);
        IdleMath.bank(IR, R, often, visit, spies, FLAT, end);
        close(once.purse, often.purse);
        close(once.lifetime, often.lifetime);
        close(once.bucket, often.bucket);
        assertEquals(once.level, often.level);
        assertEquals(once.upgradeEndsAt, often.upgradeEndsAt);
        for (int i = 0; i < once.oreValue.length; i++) close(once.oreValue[i], often.oreValue[i]);
    }

    @Test void theLiveBonusIsPaidAtTheNextBank() {
        var s = station("fisher", 1);
        s.live = 250;
        IdleMath.bank(IR, R, s, new Visit(T0, 0, true), NO_SPIES, FLAT, T0);
        close(250, s.purse);
        assertEquals(0, s.live);
    }

    @Test void aClockThatRunsBackwardsChangesNothing() {
        var s = station("farmer", 1);
        IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 - H);
        assertEquals(0, s.purse);
        assertEquals(T0, s.bankedAt);
    }

    @Test void theRateHoldsTheQuirkAverage() {
        // Veins: a 2% strike gives 10 loads three times as rich, about a third more.
        var miner = profession("miner");
        var mods = new Mods();
        double veins = IdleMath.quirkAverage(R, miner, mods);
        assertEquals(1 + 2.0 * 10 / (50 + 10), veins, 1e-12);
        // Harvest Day: every 20th load is worth 5.
        assertEquals(24.0 / 20, IdleMath.quirkAverage(R, profession("farmer"), mods), 1e-12);
        assertEquals(1, IdleMath.quirkAverage(R, profession("fisher"), mods));
        assertEquals(1, IdleMath.quirkAverage(R, profession("lumberjack"), mods));
    }

    @Test void theAverageMatchesALongRun() {
        for (String id : new String[] {"miner", "farmer", "fisher", "lumberjack"}) {
            var p = profession(id);
            var s = new StationProgress();
            s.profession = id;
            s.level = 7;
            var mods = new Mods();
            double perHour = IdleMath.perHour(R, p, s, mods);
            var rng = new Random(11);
            double made = 0, hours = 2000;
            for (int step = 0; step < hours * 360; step++) made += ProductionMath.advance(R, p, s, mods, 10, rng).made();
            assertEquals(1, made / hours / perHour, 0.03, id);
        }
    }

    @Test void buyingQueuesOneLevelAndCancelGivesItBack() {
        var s = station("farmer", 4);
        s.purse = 1e12;
        assertTrue(IdleMath.buyLevel(IR, R, s, T0));
        assertEquals(T0 + IdleMath.buildMillis(IR, 4), s.upgradeEndsAt);
        double before = s.purse;
        assertTrue(IdleMath.buyLevel(IR, R, s, T0));
        assertEquals(1, s.queuedLevels);
        close(before - ProductionMath.levelCost(R, 5), s.purse);
        assertFalse(IdleMath.buyLevel(IR, R, s, T0));
        assertTrue(IdleMath.cancelQueued(R, s));
        close(before, s.purse);
        assertEquals(4, s.level);
        var poor = station("farmer", 4);
        assertFalse(IdleMath.buyLevel(IR, R, poor, T0));
    }

    @Test void buildsStartNearAMinuteAndStopAtEightHours() {
        assertEquals(60_000, IdleMath.buildMillis(IR, 1));
        assertEquals(8 * H, IdleMath.buildMillis(IR, 1000));
    }

    @Test void collectPaysTheBonusOnTheBucketAndEmptiesIt() {
        var s = station("farmer", 1);
        s.bucket = 1000;
        s.purse = 1000;
        s.tools[ProductionRules.STORES] = 4;
        assertEquals(0.15, IdleMath.cartTop(IR, s), 1e-12);
        var haul = IdleMath.collect(IR, R, s, new Mods(), FLAT, 2, true, -1, 1);
        assertEquals(Math.floor(1000 * (1.15 * (1 + 2 * R.streakStep()) - 1)), haul.amount());
        assertEquals(0, s.bucket);
        close(1000 + haul.amount(), s.purse);
    }

    @Test void aMineSellsOneOreFromItsBucket() {
        var s = station("miner", 30);
        IdleMath.bank(IR, R, s, new Visit(T0, 0, false), NO_SPIES, FLAT, T0 + H);
        double sum = 0;
        for (double v : s.oreValue) sum += v;
        close(s.bucket, sum);
        double copper = s.oreValue[0];
        IdleMath.collect(IR, R, s, new Mods(), FLAT, 0, false, 0, 0);
        assertEquals(0, s.oreValue[0]);
        close(sum - copper, s.bucket);
    }

    @Test void oldRowsKeepTheirStockpile() {
        var s = new StationProgress();
        s.purse = 50;
        s.lifetime = 400;
        s.stockpile = 120;
        s.waitingFinds.add("lantern");
        assertTrue(IdleMath.migrate(s, T0));
        assertEquals(170, s.purse);
        assertEquals(520, s.lifetime);
        assertEquals(120, s.bucket);
        assertEquals(0, s.stockpile);
        assertEquals(1, s.waitingFinds.size());
        assertFalse(IdleMath.migrate(s, T0 + H));
    }
}
