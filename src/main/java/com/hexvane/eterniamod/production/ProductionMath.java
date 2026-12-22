package com.hexvane.eterniamod.production;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/** The rules of production as plain functions over {@link StationProgress}. No server types, so it is unit tested. */
public final class ProductionMath {
    private ProductionMath() {}

    private static final double BIG_CATCH_CHANCE = 0.2;
    private static final int BIG_CATCH_LOADS = 6;

    /**
     * Everything outside the level that bends a station: tools, talents, album, Renown, the Estate tree and boosts,
     * folded into a few multipliers. Built by {@link Professions#mods}.
     */
    public static final class Mods {
        public double output = 1, cap = 1, pace = 1, luck = 1, veinChance = 1, rareValue = 1, hand = 1, firstCollect = 1;
        public int veinCycles;
        public double rushSeconds;
        /** Harvest Day: loads added to (negative: taken off) the wait, extra loads it is worth, and hand work that moves it on. */
        public int harvestEvery;
        public double harvestWorth;
        public int handHarvest;
    }

    /** What happened while time passed, for the effects layer. {@code veinStruck} is the quirk firing: a vein, or Harvest Day. */
    public record Tick(int cycles, double made, boolean veinStruck, List<String> finds, boolean becameFull) {}

    /** One collect: the total, how it was earned and the pieces that fly out, smallest first. */
    public record Haul(double amount, double base, double fill, double fullCart, double streak, boolean doubled,
                       List<String> finds, List<Piece> pieces, boolean record) {}

    /** One flying piece. {@code size} 0 is a single good, 1 a sack, 2 a crate, 3 a chest. */
    public record Piece(double value, int size, int tier) {}

    // ---- levels and tiers ----

    /** Past the last listed milestone (200), another comes every this many levels, each doubling output again. */
    public static final int EXTRA_MILESTONE_EVERY = 50;

    /** Milestones reached past the last listed one. Each makes the top good one grade better: "Adamantite +2". */
    public static int extraMilestones(ProductionRules r, int level) {
        int[] listed = r.milestones();
        int last = listed[listed.length - 1];
        return level < last ? 0 : (level - last) / EXTRA_MILESTONE_EVERY;
    }

    public static int milestonesPassed(ProductionRules r, int level) {
        int n = 0;
        for (int m : r.milestones()) if (level >= m) n++;
        return n + extraMilestones(r, level);
    }

    /**
     * The station's tier: one more for each milestone, with no top. Goods, looks and prices of goods stop at the last
     * listed tier ({@link ProductionRules#tiers}); past it only output and grades grow.
     */
    public static int tier(ProductionRules r, int level) { return 1 + milestonesPassed(r, level); }

    /** The tier that picks goods and looks: never past the last listed tier. */
    public static int goodsTier(ProductionRules r, int level) { return Math.min(tier(r, level), r.tiers()); }

    /** The next milestone level above {@code level}. There is always one. */
    public static int nextMilestone(ProductionRules r, int level) {
        for (int m : r.milestones()) if (level < m) return m;
        int[] listed = r.milestones();
        return listed[listed.length - 1] + (extraMilestones(r, level) + 1) * EXTRA_MILESTONE_EVERY;
    }

    public static int previousMilestone(ProductionRules r, int level) {
        int at = 1;
        for (int m : r.milestones()) if (level >= m) at = m;
        int extra = extraMilestones(r, level);
        return extra > 0 ? at + extra * EXTRA_MILESTONE_EVERY : at;
    }

    /** A good's name with its grade past level 200: "Adamantite", then "Adamantite +1" at 250 and so on. */
    public static String goodName(ProductionRules r, Profession p, int tier) {
        String name = p.good(tier).name();
        int grade = tier - Math.max(r.tiers(), p.goods().size());
        return grade > 0 ? name + " +" + grade : name;
    }

    /** Goods to go from {@code level} to the next. */
    public static double levelCost(ProductionRules r, int level) {
        double cost = Math.ceil(levelMinutes(r, level) * plainPerMinute(r, level));
        // A new tier starts with shorter waits, but its first levels never cost less than the level before them.
        int from = previousMilestone(r, level);
        return from > 1 && level >= from ? Math.max(cost, levelCost(r, from - 1)) : cost;
    }

    /** What a station with no boosts makes each minute at {@code level}: six loads of the level, doubled per milestone. */
    public static double plainPerMinute(ProductionRules r, int level) {
        return 6.0 * level * Math.pow(2, milestonesPassed(r, level));
    }

    /**
     * Minutes of plain work the step from {@code level} to the next should take. Each tier's levels share that tier's
     * hours ({@link ProductionRules#tierHours}), the wait growing evenly so the tier's last level takes
     * {@code tierSpread} times as long as its first. Past the last milestone the wait keeps growing at the last
     * tier's pace.
     */
    public static double levelMinutes(ProductionRules r, int level) {
        int[] milestones = r.milestones();
        double[] hours = r.tierHours();
        int tier = Math.min(milestonesPassed(r, level), Math.min(milestones.length, hours.length) - 1);
        int from = tier == 0 ? 1 : milestones[tier - 1], to = milestones[tier];
        int steps = Math.max(1, to - from);
        double grow = steps <= 1 ? 1 : Math.pow(Math.max(1, r.tierSpread()), 1.0 / (steps - 1));
        double sum = 0;
        for (int i = 0; i < steps; i++) sum += Math.pow(grow, i);
        return hours[tier] * 60 / sum * Math.pow(grow, Math.max(1, level) - from);
    }

    public static double levelsCost(ProductionRules r, int level, int count) {
        double total = 0;
        for (int i = 0; i < count; i++) total += levelCost(r, level + i);
        return total;
    }

    public static int affordableLevels(ProductionRules r, int level, double purse) {
        int n = 0;
        double left = purse;
        while (n < 10_000) {
            double cost = levelCost(r, level + n);
            if (cost > left) break;
            left -= cost;
            n++;
        }
        return n;
    }

    /** Talent choices owed: one per milestone ever reached, less the cards already held. */
    public static int talentPicksOwed(ProductionRules r, StationProgress s) {
        // Cards are dealt at the listed milestones only; those past level 200 deal none.
        return Math.max(0, Math.min(milestonesPassed(r, s.peakLevel), r.milestones().length) - s.talents.size());
    }

    public static double toolCost(ProductionRules r, int rank) { return r.toolCostBase() * Math.pow(r.toolCostGrowth(), rank); }

    /** Existing ranks retain their prices. Later prices grow quadratically without exponential overflow. */
    static double stationToolCost(ProductionRules r, int rank) {
        int start = r.startingToolRanks();
        if (rank < start) return toolCost(r, rank);
        double step = 1.0 + rank - start;
        return toolCost(r, start) * step * step;
    }

    // ---- output ----

    public static double cycleSeconds(Profession p, Mods m) { return Math.max(p.cycleSeconds() * 0.25, p.cycleSeconds() * m.pace); }

    /** Sale value of a load. Farms grow the current crop; mines split the load across unlocked ores. */
    public static double perCycle(ProductionRules r, StationProgress s, Mods m) {
        double base = s.level * Math.pow(2, milestonesPassed(r, s.level)) * m.output;
        if (!"miner".equals(s.profession)) return base * goodsTier(r, s.level);
        int ores = openOres(r, s);
        double total = 0;
        for (int i = 0; i < ores; i++) total += oreWeight(s, i);
        return base * total / ores;
    }

    static int openOres(ProductionRules r, StationProgress s) {
        return Math.min(s.oreRanks.length, tier(r, s.level));
    }

    static int orePrice(int index) { return index + 1; }

    /**
     * An ore's share of each load. Each rank raises it a little less than the one before, so a well kept mine earns
     * about what a farm does (checked by SeasonSimulationTest).
     */
    static double oreWeight(StationProgress s, int index) {
        return orePrice(index) * (1 + 0.25 * Math.log1p(s.oreRanks[index]));
    }

    static boolean upgradeOre(ProductionRules r, StationProgress s, int index) {
        if (!"miner".equals(s.profession) || index < 0 || index >= openOres(r, s)) return false;
        double cost = Math.ceil(toolCost(r, s.oreRanks[index]));
        if (!Double.isFinite(cost) || s.purse < cost) return false;
        s.purse -= cost;
        s.oreRanks[index]++;
        return true;
    }

    static void addStock(ProductionRules r, StationProgress s, double value) {
        if (value <= 0) return;
        if ("miner".equals(s.profession)) {
            int count = openOres(r, s);
            double weights = 0;
            for (int i = 0; i < count; i++) weights += oreWeight(s, i);
            double left = value;
            for (int i = 0; i < count; i++) {
                double share = i == count - 1 ? left : value * (oreWeight(s, i) / weights);
                s.oreValue[i] += share;
                left -= share;
            }
        }
        s.stockpile += value;
    }

    public static double perMinute(ProductionRules r, Profession p, StationProgress s, Mods m) {
        double expectedLoads = p.bigCatch() ? 1 + BIG_CATCH_CHANCE * (BIG_CATCH_LOADS - 1) : 1;
        return expectedLoads * automaticLoad(r, p, s, m) * 60 / cycleSeconds(p, m);
    }

    private static double automaticLoad(ProductionRules r, Profession p, StationProgress s, Mods m) {
        // A tree pays out all the ordinary ten-second loads that went into felling it.
        double loads = p.timber() ? p.cycleSeconds() / 10.0 : 1;
        return loads * perCycle(r, s, m);
    }

    /** The bonus bucket's size: {@link IdleRules#bucketHours} of the station's average output. */
    public static double cap(ProductionRules r, Profession p, StationProgress s, Mods m) {
        return Math.ceil(IdleMath.perHour(r, p, s, m) * IdleRules.DEFAULT.bucketHours());
    }

    /** Seconds until the bucket is full at the average rate, or 0 when it already is. */
    public static double secondsToFull(ProductionRules r, Profession p, StationProgress s, Mods m) {
        double left = cap(r, p, s, m) - s.bucket;
        double perHour = IdleMath.perHour(r, p, s, m);
        return left <= 0 || perHour <= 0 ? 0 : left / perHour * 3600;
    }

    /** How much faster than normal the station runs right now (Rush from hand work). */
    public static double speed(ProductionRules r, StationProgress s) { return 1 + (r.rushBoost() - 1) * Math.clamp(s.rush, 0, 1); }

    /** Lets {@code seconds} pass. The full mark unlocks the best collection bonus; loads keep accumulating beyond it. */
    public static Tick advance(ProductionRules r, Profession p, StationProgress s, Mods m, double seconds, RandomGenerator rng) {
        double cap = cap(r, p, s, m), cycle = cycleSeconds(p, m), made = 0;
        boolean wasFull = s.full, vein = false;
        var finds = new ArrayList<String>();
        int done = 0;
        s.cycleSeconds += seconds * speed(r, s);
        while (s.cycleSeconds >= cycle && done < 2_000) {
            s.cycleSeconds -= cycle;
            s.cycles++;
            done++;
            double goods = automaticLoad(r, p, s, m);
            if (p.bigCatch()) {
                if (rng.nextDouble() < BIG_CATCH_CHANCE) {
                    goods *= BIG_CATCH_LOADS;
                    vein = true;
                }
            } else if (p.harvest()) {
                int every = harvestEvery(r, m);
                if (s.harvestLeft <= 0 || s.harvestLeft > every) s.harvestLeft = every;
                if (--s.harvestLeft <= 0) { goods *= harvestWorth(r, m); s.harvestLeft = every; vein = true; }
            }
            else if (Profession.VEINS.equals(p.quirkKind())) {
                if (s.veinLeft > 0) { goods *= r.veinBoost(); s.veinLeft--; }
                else if (rng.nextDouble() < r.veinChance() * m.veinChance) { s.veinLeft = r.veinCycles() + m.veinCycles; vein = true; }
            }
            if (s.frenzySeconds > 0) goods *= r.frenzyBoost();
            addStock(r, s, goods);
            made += goods;
            double findsPerHour = r.findsPerHour() * (p.bigCatch() ? 2 : 1);
            if (!p.finds().isEmpty() && rng.nextDouble() < findsPerHour * m.luck * cycle / 3600) {
                finds.add(p.finds().get(rng.nextInt(p.finds().size())).id());
            }
        }
        s.waitingFinds.addAll(finds);
        s.rush = Math.max(0, s.rush - seconds / Math.max(1, r.rushSeconds() + m.rushSeconds));
        s.frenzySeconds = Math.max(0, s.frenzySeconds - seconds);
        s.full = s.stockpile >= cap;
        return new Tick(done, made, vein, finds, s.full && !wasFull);
    }

    /** Share of the ordinary rate a station keeps while nobody is there to run it, so being online still pays a little more. */
    public static final double OFFLINE_RATE = 0.95;

    /**
     * Time that passed while the owner was away, worked out in one go when they come back instead of simulated step by
     * step. The station fills at {@link #OFFLINE_RATE} of its ordinary rate and stops at the full mark: the overflow,
     * Rush, frenzy, veins and rare finds only happen while someone is there. Rush and frenzy run out as usual.
     */
    public static Tick catchUp(ProductionRules r, Profession p, StationProgress s, Mods m, double seconds) {
        if (!(seconds > 0)) return new Tick(0, 0, false, List.of(), false);
        boolean wasFull = s.full;
        double cap = cap(r, p, s, m), room = Math.max(0, cap - s.stockpile);
        double made = Math.min(room, perMinute(r, p, s, m) / 60 * OFFLINE_RATE * seconds);
        addStock(r, s, made);
        double load = automaticLoad(r, p, s, m);
        int cycles = load > 0 ? (int) Math.min(Integer.MAX_VALUE, Math.floor(made / load)) : 0;
        s.cycles += cycles;
        s.rush = Math.max(0, s.rush - seconds / Math.max(1, r.rushSeconds() + m.rushSeconds));
        s.frenzySeconds = Math.max(0, s.frenzySeconds - seconds);
        s.full = s.stockpile >= cap;
        return new Tick(cycles, made, false, List.of(), s.full && !wasFull);
    }

    /**
     * Working the station by hand: a share of a cycle straight to the purse, and Rush. A card with {@code handHarvest}
     * also brings Harvest Day a load nearer, never past the last load, so the big load itself still comes from work.
     * Returns the goods popped.
     */
    public static double handWork(ProductionRules r, StationProgress s, Mods m) {
        return handWork(r, s, m, 1);
    }

    static double handWork(ProductionRules r, StationProgress s, Mods m, double stroke) {
        double yieldMultiplier = 1 + 0.5 * Math.log1p(s.tools[StationProgress.HAND_YIELD]);
        double goods = stroke * yieldMultiplier * Math.max(1, Math.round(perCycle(r, s, m) * r.handShare() * m.hand));
        s.purse += goods;
        s.lifetime += goods;
        s.rush = Math.min(1, s.rush + r.rushStep());
        if (m.handHarvest > 0 && s.harvestLeft > 1) s.harvestLeft = Math.max(1, s.harvestLeft - m.handHarvest);
        return goods;
    }

    // ---- Harvest Day ----

    /** Loads from one Harvest Day to the next: the rule, shortened by cards, never fewer than 2. */
    public static int harvestEvery(ProductionRules r, Mods m) { return Math.max(2, r.harvestEvery() + m.harvestEvery); }

    /** How many ordinary loads Harvest Day's load is worth. */
    public static double harvestWorth(ProductionRules r, Mods m) { return Math.max(1, r.harvestWorth() + m.harvestWorth); }

    /** Loads until Harvest Day, that load included. A countdown that has not started counts as a full wait. */
    public static int harvestIn(ProductionRules r, StationProgress s, Mods m) {
        int every = harvestEvery(r, m);
        return s.harvestLeft <= 0 || s.harvestLeft > every ? every : s.harvestLeft;
    }

    /**
     * The quirk's line on the station screen and in the Journal: how many rich loads a vein still has, or how far off
     * Harvest Day is. Empty when a vein station has no vein running.
     */
    public static String quirkStatus(ProductionRules r, Profession p, StationProgress s, Mods m) {
        if (p.bigCatch()) return "Every cast has a chance to land a big catch.";
        if (p.timber()) return "Next tree falls in " + duration(Math.max(0, cycleSeconds(p, m) - s.cycleSeconds) / speed(r, s)) + ".";
        if (p.harvest()) {
            int in = harvestIn(r, s, m);
            return in <= 1 ? "Harvest Day on the next load!" : "Harvest Day in " + in + " loads.";
        }
        return s.veinLeft > 0 ? "Vein struck: " + s.veinLeft + " rich loads still to come." : "";
    }

    // ---- collecting ----

    /**
     * Empties the stockpile into the purse. {@code streakDays} is the plot's streak after today's collect counted;
     * {@code firstToday} is true for the plot's first collect of the day.
     */
    public static Haul collect(ProductionRules r, Profession p, StationProgress s, Mods m, int streakDays, boolean firstToday) {
        return collect(r, p, s, m, streakDays, firstToday, -1);
    }

    static double maxCartBonus(ProductionRules r, StationProgress s) {
        int rank = s.tools[ProductionRules.STORES];
        return r.fullCartBonus() + 0.10 * rank / (rank + 5.0);
    }

    static Haul collect(ProductionRules r, Profession p, StationProgress s, Mods m, int streakDays, boolean firstToday, int ore) {
        double cap = cap(r, p, s, m);
        double base = Math.floor(ore < 0 ? s.stockpile : s.oreValue[ore]);
        double fill = cap <= 0 ? 0 : Math.clamp(s.stockpile / cap, 0, 1);
        // An overflowing cart keeps every load. Only the first cartful earns a bonus.
        // Selling overflow first also prevents splitting ore sales from paying the same bonus twice.
        double eligible = Math.clamp(cap - (s.stockpile - base), 0, base);
        double bonusRate = r.fullCartBonus() + java.util.concurrent.ThreadLocalRandom.current().nextDouble()
            * (maxCartBonus(r, s) - r.fullCartBonus());
        double fullCart = base == 0 ? 0 : eligible / base * fill * bonusRate;
        double streak = r.streakStep() * Math.clamp(streakDays, 0, r.streakDays());
        boolean doubled = firstToday && m.firstCollect > 1;
        double amount = Math.floor(base * (1 + fullCart) * (1 + streak) * (doubled ? m.firstCollect : 1));
        var finds = ore < 0 ? new ArrayList<>(s.waitingFinds) : List.<String>of();
        for (String find : finds) amount += Math.floor(perCycle(r, s, m) * 30 * m.rareValue);
        boolean record = amount > s.bestHaul && s.bestHaul > 0;
        if (ore < 0) {
            java.util.Arrays.fill(s.oreValue, 0);
            s.stockpile = 0;
            s.waitingFinds.clear();
        } else {
            s.oreValue[ore] -= base;
            s.stockpile = Math.max(0, s.stockpile - base);
        }
        s.full = s.stockpile >= cap;
        s.finds.addAll(finds);
        s.purse += amount;
        s.lifetime += amount;
        s.bestHaul = Math.max(s.bestHaul, amount);
        return new Haul(amount, base, fill, fullCart, streak, doubled, finds, pieces(amount, tier(r, s.level)), record);
    }

    /**
     * Splits a haul into the pieces that fly out: few for a small haul, never more than 36, each a little bigger than
     * the one before so the shower builds. Values add up to {@code amount} exactly.
     */
    public static List<Piece> pieces(double amount, int tier) {
        var out = new ArrayList<Piece>();
        if (amount < 1) return out;
        int count = (int) Math.clamp(Math.round(4 + 6 * Math.log10(amount + 1)), 1, 36);
        count = (int) Math.min(count, amount);
        double[] weights = new double[count];
        double sum = 0;
        for (int i = 0; i < count; i++) sum += weights[i] = Math.pow(1.13, i);
        double given = 0;
        for (int i = 0; i < count; i++) {
            double value = i == count - 1 ? amount - given : Math.max(1, Math.floor(amount * weights[i] / sum));
            if (value <= 0) continue;
            given += value;
            int size = value >= 1000 ? 3 : value >= 100 ? 2 : value >= 10 ? 1 : 0;
            int goodTier = 1 + (int) Math.min(tier - 1, (long) i * tier / count);
            out.add(new Piece(value, size, goodTier));
        }
        return out;
    }

    public static String haulWord(Haul haul) {
        return haul.record() ? "Record haul" : haul.fill() >= 0.9 ? "Bountiful haul" : haul.fill() >= 0.5 ? "Great haul" : "Nice haul";
    }

    // ---- upgrades ----

    /** Buys up to {@code count} levels. Returns how many were bought. */
    public static int buyLevels(ProductionRules r, StationProgress s, int count) {
        int n = Math.min(count, affordableLevels(r, s.level, s.purse));
        if (n <= 0) return 0;
        s.purse -= levelsCost(r, s.level, n);
        s.level += n;
        s.peakLevel = Math.max(s.peakLevel, s.level);
        return n;
    }

    public static boolean buyTool(ProductionRules r, StationProgress s, int tool) {
        if (tool < 0 || tool >= s.tools.length || s.tools[tool] == Integer.MAX_VALUE) return false;
        double cost = stationToolCost(r, s.tools[tool]);
        if (cost > s.purse) return false;
        s.purse -= cost;
        s.tools[tool]++;
        return true;
    }

    public static boolean canRebuild(ProductionRules r, StationProgress s) { return s.level >= r.renownLevel(); }

    /** Renown: back to level 1 for a star. Tools, talents and the album stay; the stockpile is kept too. */
    public static boolean rebuild(ProductionRules r, StationProgress s) {
        if (!canRebuild(r, s)) return false;
        s.level = 1;
        s.renown++;
        s.veinLeft = 0;
        return true;
    }

    // ---- words ----

    /** 1,284 then 12.4K, 3.21M and so on: short enough for a HUD, exact while it still matters. */
    public static String format(double value) {
        double v = Math.floor(value);
        if (v < 10_000) return String.format("%,d", (long) v);
        String[] units = {"K", "M", "B", "T", "Qa", "Qi"};
        int unit = -1;
        while (v >= 1000 && unit < units.length - 1) { v /= 1000; unit++; }
        return (v >= 100 ? String.format("%.0f", Math.floor(v)) : v >= 10 ? String.format("%.1f", Math.floor(v * 10) / 10)
            : String.format("%.2f", Math.floor(v * 100) / 100)) + units[unit];
    }

    public static String duration(double seconds) {
        long s = (long) Math.ceil(seconds);
        if (s < 60) return s + (s == 1 ? " second" : " seconds");
        if (s < 3600) { long m = Math.round(s / 60.0); return m + (m == 1 ? " minute" : " minutes"); }
        long h = s / 3600, m = (s % 3600) / 60;
        return h + (h == 1 ? " hour" : " hours") + (m >= 5 ? " " + m + " minutes" : "");
    }
}
