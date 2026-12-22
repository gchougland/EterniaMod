package com.hexvane.eterniamod.production;

/**
 * Tuning for Idle-Tale Lite: how stations earn while their owner is away. Kept apart from {@link ProductionRules} so
 * the season simulation can turn these knobs without touching the older ones.
 *
 * @param stopDays         days a station keeps earning after its owner's last visit
 * @param vacationDays     days a bought Vacation keeps it earning
 * @param bucketHours      hours of production the collect bonus can hold
 * @param onlineBonus      extra output while the owner is online
 * @param onlineHoursDaily hours a day the online bonus lasts
 * @param spyBonus         extra output for each player spied on, while the boost lasts
 * @param vacationCoins    what a Vacation costs, in Coins earned in game
 * @param vacationCooldownDays days from buying one Vacation until the next can be bought
 * @param spyWeekDays      days before the same player can be spied on again
 * @param goalLevel        the level any one station must reach this season for the season title
 * @param spyHours         how long one spy boost lasts
 * @param spiesDaily       spy boosts a player can earn a day
 * @param pressBonus       extra output for the rest of the day from each hand press
 * @param firmGripBonus    most a fully ranked Firm Grip adds to {@code pressBonus}
 * @param cartBase         lowest cart roll
 * @param cartTop          most the Cart tool can raise the top of the roll, reached slowly
 * @param cartHalfRank     Cart rank that gives half of {@code cartTop}
 * @param buildFirstSeconds build time of the first level bought
 * @param buildGrowth      how much longer each level takes to build than the one before
 * @param buildMaxSeconds  the longest a build can take
 */
public record IdleRules(
    double stopDays,
    double vacationDays,
    double bucketHours,
    double onlineBonus,
    double onlineHoursDaily,
    double spyBonus,
    double spyHours,
    int spiesDaily,
    double pressBonus,
    double firmGripBonus,
    double cartBase,
    double cartTop,
    double cartHalfRank,
    double buildFirstSeconds,
    double buildGrowth,
    double buildMaxSeconds,
    long vacationCoins,
    double vacationCooldownDays,
    double spyWeekDays,
    int goalLevel) {

    public static final IdleRules DEFAULT = new IdleRules(
        3, 7, 12,
        0.02, 10,
        0.02, 24, 3,
        0.01, 0.005,
        0.05, 0.20, 4,
        // About a minute at level 2, reaching the 8 hour ceiling near level 180, which daily players reach late in an
        // 8 week season. Checked with SeasonSimulationTest, which also pins the goal level near mid season.
        60, 1.035, 8 * 3600,
        5_000, 30, 7,
        100);
}
