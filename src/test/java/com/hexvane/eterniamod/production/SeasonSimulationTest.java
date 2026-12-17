package com.hexvane.eterniamod.production;

import org.junit.jupiter.api.Test;

/** Prints the season tables used to tune {@link IdleRules}. Run it alone: gradlew test --tests '*SeasonSimulationTest*' -i */
class SeasonSimulationTest {
    @Test void printSeasonTables() {
        var loader = getClass().getClassLoader();
        for (String id : new String[] {"Miner", "Lumberjack"}) {
            var p = Profession.load(loader, id);
            for (var who : new SeasonSimulation.Player[] {SeasonSimulation.Player.daily(), SeasonSimulation.Player.weekdays(), SeasonSimulation.Player.casual()})
                System.out.println(SeasonSimulation.table(id + ", " + who.name(),
                    SeasonSimulation.run(IdleRules.DEFAULT, ProductionRules.DEFAULT, p, who, 12)));
        }
    }
}
