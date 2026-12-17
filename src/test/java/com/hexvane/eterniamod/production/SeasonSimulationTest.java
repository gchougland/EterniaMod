package com.hexvane.eterniamod.production;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Keeps the season goal near mid season, and prints the tables used to tune level prices and build times. The printing
 * runs only when the SIM environment variable is 1: {@code SIM=1 gradlew test --tests '*SeasonSimulationTest*'}, then
 * read the output in build/test-results. Edit {@link #GRID} to try other curves: "scale:growth" then optional tier hours.
 */
class SeasonSimulationTest {
    static final String[] GRID = {"1:1.035", "1:1.035:0.4:7.4:100:900:5000:15000:25000", "1:1.035:0.4:7.4:100:1000:8000:25000:40000"};

    @Test @EnabledIfEnvironmentVariable(named = "SIM", matches = "1") void tuningGrid() {
        var base = ProductionRules.DEFAULT.tierHours();
        var players = new SeasonSimulation.Player[] {SeasonSimulation.Player.daily(), SeasonSimulation.Player.weekdays(), SeasonSimulation.Player.casual()};
        var b = new StringBuilder("scale growth | week to 100 (daily weekdays casual) | level at week 8 | daily score week 8\n");
        for (String spec : GRID) {
            // scale:growth, then optional hours for the first tiers in turn: those tiers are set, the rest scaled.
            var part = spec.split(":");
            double scale = Double.parseDouble(part[0]), growth = Double.parseDouble(part[1]);
            var hours = base.clone();
            for (int i = 0; i < hours.length; i++) hours[i] *= scale;
            for (int i = 2; i < part.length; i++) hours[i - 2] = Double.parseDouble(part[i]);
            var r = ProductionRules.DEFAULT.withTierHours(hours, ProductionRules.DEFAULT.tierSpread());
            var d = IdleRules.DEFAULT;
            var ir = new IdleRules(d.stopDays(), d.vacationDays(), d.bucketHours(), d.onlineBonus(), d.onlineHoursDaily(), d.spyBonus(),
                d.spyHours(), d.spiesDaily(), d.pressBonus(), d.firmGripBonus(), d.cartBase(), d.cartTop(), d.cartHalfRank(),
                d.buildFirstSeconds(), growth, d.buildMaxSeconds(), d.vacationCoins(), d.vacationCooldownDays(), d.spyWeekDays(), d.goalLevel());
            b.append(spec).append('\n');
            for (String id : new String[] {"Miner", "Farmer", "Fisher"}) {
                var p = Profession.load(getClass().getClassLoader(), id);
                b.append(String.format("  %-8s |", id));
                var levels = new StringBuilder();
                String score = "";
                for (var who : players) {
                    var weeks = SeasonSimulation.run(ir, r, p, who, 8);
                    b.append(String.format(" %3d", SeasonSimulation.weekReaching(weeks, 100)));
                    levels.append(String.format(" %4d", weeks.get(7).level()));
                    if (score.isEmpty()) score = ProductionMath.format(weeks.get(7).score());
                }
                b.append("        |").append(levels).append("      | ").append(score).append('\n');
            }
        }
        System.out.println(b);
    }

    @Test void theSeasonGoalLandsMidSeason() {
        // An 8 week season: a weekday player reaches the goal around week 4, a daily player sooner, an every other day
        // player later, and nobody in the first two weeks.
        for (String id : new String[] {"Miner", "Farmer", "Fisher", "Lumberjack"}) {
            var p = Profession.load(getClass().getClassLoader(), id);
            int goal = IdleRules.DEFAULT.goalLevel();
            int daily = SeasonSimulation.weekReaching(SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, p, SeasonSimulation.Player.daily(), 8), goal);
            int weekdays = SeasonSimulation.weekReaching(SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, p, SeasonSimulation.Player.weekdays(), 8), goal);
            int casual = SeasonSimulation.weekReaching(SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, p, SeasonSimulation.Player.casual(), 8), goal);
            org.junit.jupiter.api.Assertions.assertTrue(daily >= 2 && daily <= 4, id + " daily week " + daily);
            org.junit.jupiter.api.Assertions.assertTrue(weekdays >= 3 && weekdays <= 5, id + " weekdays week " + weekdays);
            org.junit.jupiter.api.Assertions.assertTrue(casual >= 4 && casual <= 7, id + " every other day week " + casual);
        }
    }

    @Test void aMineEarnsAboutWhatAFarmDoes() {
        var loader = getClass().getClassLoader();
        var miner = Profession.load(loader, "Miner");
        var farmer = Profession.load(loader, "Farmer");
        for (var who : new SeasonSimulation.Player[] {SeasonSimulation.Player.daily(), SeasonSimulation.Player.weekdays()}) {
            double mine = SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, miner, who, 8).get(7).score();
            double farm = SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, farmer, who, 8).get(7).score();
            org.junit.jupiter.api.Assertions.assertTrue(mine / farm > 0.75 && mine / farm < 1.33, who.name() + ": mine " + mine + ", farm " + farm);
        }
    }

    @Test @EnabledIfEnvironmentVariable(named = "SIM", matches = "1") void printSeasonTables() {
        var loader = getClass().getClassLoader();
        for (String id : new String[] {"Miner", "Farmer", "Fisher", "Lumberjack"}) {
            var p = Profession.load(loader, id);
            for (var who : new SeasonSimulation.Player[] {SeasonSimulation.Player.daily(), SeasonSimulation.Player.weekdays(), SeasonSimulation.Player.casual()})
                System.out.println(SeasonSimulation.table(id + ", " + who.name(),
                    SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, p, who, 8)));
        }
    }
}
