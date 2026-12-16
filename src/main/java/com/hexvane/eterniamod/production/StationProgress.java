package com.hexvane.eterniamod.production;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Everything one station remembers. Plain mutable data: {@link ProductionMath} holds the rules that change it, so the
 * rules can be tested without a server. Goods are doubles because late stations count in the billions.
 */
public final class StationProgress {
    public String profession = "miner";
    public int level = 1;
    /** Highest level ever reached. Talents outlive a Renown rebuild, so picks are counted against this. */
    public int peakLevel = 1;
    public int renown;
    public double purse;
    public double stockpile;
    /** Stored sale value by mine tier. The purse and leaderboard use the same unit. */
    public final double[] oreValue = new double[7];
    public final int[] oreRanks = new int[7];
    /** Total value ever collected this season: the leaderboard score. Spending never lowers it. */
    public double lifetime;
    public double bestHaul;
    static final int HAND_YIELD = 4, HAND_SPEED = 5, HAND_EFFICIENCY = 6;
    static final int MAX_ENERGY = 480;
    private static final long MINUTE = 60_000;
    public final int[] tools = new int[7];
    long energyFullAt, nextHandAt;

    public final List<String> talents = new ArrayList<>();
    public int reshuffles;
    /** Album: every rare find ever discovered here. Kept across seasons. */
    public final Set<String> finds = new LinkedHashSet<>();
    /** Rare finds waiting in the stockpile, shown off by the next collect. */
    public final List<String> waitingFinds = new ArrayList<>();
    public long cycles;
    public double cycleSeconds;
    public int veinLeft;
    /**
     * Harvest Day (Farmer): loads left until the next one, that load included. 0 means the countdown has not started
     * (a new station, or a row saved before Harvest Day existed) and starts in full on the next load.
     */
    public int harvestLeft;
    /** 0 to 1. Filled by hand work, drains on its own. */
    public double rush;
    public long workDay;
    public int dailyPresses;

    public int pressesOn(long day) { return day == workDay ? dailyPresses : 0; }

    public boolean recordWork(ProductionRules rules, long day) {
        int used = pressesOn(day);
        if (used >= rules.dailyEnergy()) return false;
        workDay = day;
        dailyPresses = used + 1;
        return true;
    }
    public double frenzySeconds;
    public boolean full;
    /** When the station last ran (epoch milliseconds), so the time away can be caught up. 0 when unknown or packed. */
    public long ranAt;

    // ---- Idle-Tale Lite (see IdleMath) ----
    /** When the purse, score and bucket were last brought up to date (epoch ms). 0 until the first bank. */
    public long bankedAt;
    /** Goods waiting for a collect bonus, at most {@link IdleRules#bucketHours} of production. Already in the purse. */
    public double bucket;
    /** Highest level reached this season, for the season goal. */
    public int seasonPeak;
    /** When the level being built finishes (epoch ms), 0 for none. */
    public long upgradeEndsAt;
    /** Levels paid for and waiting behind the one being built: 0 or 1. */
    public int queuedLevels;
    /** Day number and milliseconds of the online bonus already used that day. */
    public long onlineDay;
    public long onlineMsToday;
    /** Lifetime goods and level when the owner last left, for the welcome back summary. */
    public double awayLifetime;
    public int awayLevel;
    /** Goods made at the station beyond the average while someone watched it. Held in memory until the next bank. */
    public double live;

    int energyLeft(long now) {
        long debt = Math.clamp(energyFullAt - now, 0L, MAX_ENERGY * MINUTE);
        return MAX_ENERGY - (int) Math.ceilDiv(debt, MINUTE);
    }

    long handInterval() {
        int rank = tools[HAND_SPEED];
        return Math.round(1500 * (1 - 0.8 * rank / (rank + 3.0)));
    }

    /** Returns the paid share of a stroke; a nearly empty station can spend its last point. */
    double spendEnergy(long now) {
        if (now < nextHandAt || energyLeft(now) < 1) return 0;
        int efficiency = tools[HAND_EFFICIENCY];
        long cost = Math.round(8 * MINUTE / (1 + 0.5 * efficiency / (efficiency + 5.0)));
        long debt = Math.max(0, energyFullAt - now);
        long spent = Math.min(cost, MAX_ENERGY * MINUTE - debt);
        energyFullAt = now + debt + spent;
        nextHandAt = now + handInterval();
        return (double) spent / cost;
    }
    public StationProgress copy() {
        var c = new StationProgress();
        c.profession = profession; c.level = level; c.peakLevel = peakLevel; c.renown = renown; c.purse = purse;
        c.stockpile = stockpile; c.lifetime = lifetime; c.bestHaul = bestHaul;
        System.arraycopy(oreValue, 0, c.oreValue, 0, oreValue.length);
        System.arraycopy(oreRanks, 0, c.oreRanks, 0, oreRanks.length);
        System.arraycopy(tools, 0, c.tools, 0, tools.length);
        c.energyFullAt = energyFullAt; c.nextHandAt = nextHandAt;
        c.talents.addAll(talents); c.reshuffles = reshuffles; c.finds.addAll(finds); c.waitingFinds.addAll(waitingFinds);
        c.cycles = cycles; c.cycleSeconds = cycleSeconds; c.veinLeft = veinLeft; c.harvestLeft = harvestLeft; c.rush = rush;
        c.frenzySeconds = frenzySeconds; c.full = full; c.workDay = workDay; c.dailyPresses = dailyPresses; c.ranAt = ranAt;
        c.bankedAt = bankedAt; c.bucket = bucket; c.seasonPeak = seasonPeak; c.upgradeEndsAt = upgradeEndsAt;
        c.queuedLevels = queuedLevels; c.onlineDay = onlineDay; c.onlineMsToday = onlineMsToday; c.live = live;
        c.awayLifetime = awayLifetime; c.awayLevel = awayLevel;
        return c;
    }
}
