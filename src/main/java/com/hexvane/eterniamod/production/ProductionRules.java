package com.hexvane.eterniamod.production;

/**
 * Tuning shared by every station. Level prices come from {@code tierHours}: how long each tier should take a station
 * with no boosts, with the last level of a tier taking {@code tierSpread} times as long as its first
 * ({@code levelCostBase} and {@code levelCostGrowth} are no longer read).
 *
 * <p>Tuning shared by every station. One place to turn the knobs; nothing here is per profession (that lives in the
 * profession's own definition file). Values are the design's starting numbers, with the level cost growth lowered from
 * 12% to 7% so a doubling every milestone does not leave the last tiers out of reach.
 */
public record ProductionRules(
    double levelCostBase,
    double levelCostGrowth,
    int[] milestones,
    double stockpileMinutes,
    int startingToolRanks,
    double toolCostBase,
    double toolCostGrowth,
    double paceStep,
    double haulStep,
    double storesStep,
    double fortuneStep,
    double veinChance,
    int veinCycles,
    double veinBoost,
    double findsPerHour,
    double findBonus,
    int renownLevel,
    double renownBonus,
    double fullCartBonus,
    double streakStep,
    int streakDays,
    double handShare,
    double rushStep,
    double rushBoost,
    double rushSeconds,
    int dailyEnergy,
    double goldenMinSeconds,
    double goldenMaxSeconds,
    double goldenWindowSeconds,
    double windfallMinutes,
    double frenzyBoost,
    double frenzySeconds,
    int setSize,
    double pairBonus,
    double reshuffleCostCycles,
    double[] tierHours,
    double tierSpread,
    int harvestEvery,
    double harvestWorth) {

    public static final int PACE = 0, HAUL = 1, STORES = 2, FORTUNE = 3;

    public static final ProductionRules DEFAULT = new ProductionRules(
        10, 1.07, new int[] {10, 25, 50, 75, 100, 150, 200},
        30, 10, 100, 3,
        0.04, 0.10, 1.5, 0.10,
        0.02, 10, 3,
        1, 0.01,
        100, 0.5,
        0.05, 0.03, 7,
        0.5, 0.05, 2, 60, 20,
        300, 900, 30, 10, 7, 30,
        3, 0.20, 600,
        // Hours of plain work each tier takes, from its first level to the next milestone. Stations earn around the
        // clock, and tools, talents, ores, veins and hand work multiply the plain rate many times over, so the real time
        // is far shorter. Set with SeasonSimulationTest for an 8 week season: a player who visits every weekday reaches
        // level 100 in week 3 to 5 depending on the station, a daily player in week 2 or 3, a player every other day in
        // week 5 or 6. The early tiers rise gradually so a new station levels up within its first visit.
        new double[] {0.4, 7.4, 100, 1000, 6500, 20000, 33000}, 4,
        // Harvest Day (the Farmer's quirk): every 20th load is worth 5 loads, about a fifth more on average. Plain veins
        // give the Miner about a third more, but vary; the Farmer's cards shorten and enrich Harvest Day to close it.
        20, 5);

    public int tiers() { return milestones.length + 1; }

    /** The same rules with other level prices: hours of plain work per tier, and how much longer a tier's last level takes. */
    public ProductionRules withTierHours(double[] hours, double spread) {
        return new ProductionRules(levelCostBase, levelCostGrowth, milestones, stockpileMinutes, startingToolRanks, toolCostBase,
            toolCostGrowth, paceStep, haulStep, storesStep, fortuneStep, veinChance, veinCycles, veinBoost, findsPerHour, findBonus,
            renownLevel, renownBonus, fullCartBonus, streakStep, streakDays, handShare, rushStep, rushBoost, rushSeconds, dailyEnergy,
            goldenMinSeconds, goldenMaxSeconds, goldenWindowSeconds, windfallMinutes, frenzyBoost, frenzySeconds, setSize, pairBonus,
            reshuffleCostCycles, hours, spread, harvestEvery, harvestWorth);
    }
}
