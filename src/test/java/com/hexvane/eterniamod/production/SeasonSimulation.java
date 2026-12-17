package com.hexvane.eterniamod.production;

import java.util.ArrayList;
import java.util.List;

/**
 * Plays one station through a season with the real Idle-Tale math, for tuning. A player visits on a fixed pattern,
 * collects, presses 20 times, spies, keeps the build queue full and spends what is left on tools and ore ranks.
 * Golden moments, Rush and rare finds are left out: they only add to what is shown here. Renown is left out too: a
 * rebuild starts again from level 1, so it trades season level for output.
 */
final class SeasonSimulation {
    static final long HOUR = 3_600_000L, DAY = 24 * HOUR;

    /** How a player plays: visit hours each play day, which days of the week they play (0 is Monday), minutes online per visit. */
    record Player(String name, int[] visitHours, boolean[] playDays, int onlineMinutes, int spies) {
        static Player daily() { return new Player("Daily", new int[] {8, 20}, week(true, true, true, true, true, true, true), 60, 3); }
        static Player weekdays() { return new Player("Weekdays", new int[] {19}, week(true, true, true, true, true, false, false), 60, 1); }
        static Player casual() { return new Player("Every 2 days", new int[] {19}, week(true, false, true, false, true, false, false), 45, 1); }
        private static boolean[] week(boolean... days) { return days; }
    }

    /** One line of the weekly table. */
    /** {@code costHours}: the next level's price in hours of income; {@code purseHours}: the unspent purse, likewise. */
    record Week(int week, int level, double perHour, double score, double buildHours, double costHours, double purseHours, int tools) {}

    /** The first week the station reached {@code level}, or 0 if it never did. */
    static int weekReaching(List<Week> weeks, int level) {
        for (var w : weeks) if (w.level() >= level) return w.week();
        return 0;
    }

    private static StationProgress last;
    static StationProgress lastStation() { return last; }

    static List<Week> run(IdleRules ir, ProductionRules r, Profession p, Player who, int weeks) {
        var s = new StationProgress();
        last = s;
        s.profession = p.id();
        long start = 0, end = weeks * 7 * DAY;
        var out = new ArrayList<Week>();
        int streak = 0;
        long lastCollectDay = -1, lastVisit = start;
        long[] spyEnds = new long[0];
        // Placed at the first visit.
        s.bankedAt = start + who.visitHours()[0] * HOUR;
        int nextWeek = 1;
        for (long day = 0; day < weeks * 7L; day++) {
            boolean plays = who.playDays()[(int) (day % 7)];
            for (int hour : plays ? who.visitHours() : new int[0]) {
                long t = day * DAY + hour * HOUR;
                bank(ir, r, p, s, new IdleMath.Visit(lastVisit, 0, false), spyEnds, t);
                lastVisit = t;
                // Streak: a day in a row adds one; a missed day takes two off.
                boolean firstToday = lastCollectDay != day;
                if (firstToday) {
                    long missed = lastCollectDay < 0 ? 0 : day - lastCollectDay - 1;
                    streak = Math.min(r.streakDays(), missed == 0 ? streak + 1 : Math.max(0, streak - 2 * (int) missed) + 1);
                    lastCollectDay = day;
                    s.workDay = day;
                    s.dailyPresses = 20;
                    spyEnds = new long[Math.min(who.spies(), ir.spiesDaily())];
                    java.util.Arrays.fill(spyEnds, t + Math.round(ir.spyHours() * HOUR));
                }
                var mods = Professions.mods(r, p, s, 1);
                IdleMath.collect(ir, r, s, mods, IdleMath.rates(r, p, s, mods), Math.min(streak, r.streakDays()), firstToday, -1, 0.5);
                // While at the station the player buys again each time a build finishes.
                long leave = t + who.onlineMinutes() * 60_000L, now = t;
                spend(ir, r, p, s, now);
                while (now < leave) {
                    long next = s.upgradeEndsAt > now ? Math.min(leave, s.upgradeEndsAt) : leave;
                    bank(ir, r, p, s, new IdleMath.Visit(t, 0, true), spyEnds, next);
                    now = next;
                    spend(ir, r, p, s, now);
                }
            }
            while (nextWeek <= weeks && (day + 1) == nextWeek * 7L) {
                long t = (day + 1) * DAY;
                bank(ir, r, p, s, new IdleMath.Visit(lastVisit, 0, false), spyEnds, t);
                var mods = Professions.mods(r, p, s, 1);
                int tools = 0;
                for (int i = 0; i < 4; i++) tools += s.tools[i];
                double perHour = IdleMath.perHour(r, p, s, mods);
                out.add(new Week(nextWeek, s.level, perHour, s.lifetime, IdleMath.buildMillis(ir, s.level) / (double) HOUR,
                    ProductionMath.levelCost(r, IdleMath.nextToBuy(s) + (s.queuedLevels > 0 ? 1 : 0)) / perHour, s.purse / perHour, tools));
                nextWeek++;
            }
        }
        return out;
    }

    private static void bank(IdleRules ir, ProductionRules r, Profession p, StationProgress s, IdleMath.Visit v, long[] spyEnds, long now) {
        var mods = Professions.mods(r, p, s, 1);
        IdleMath.bank(ir, r, s, v, spyEnds, IdleMath.rates(r, p, s, mods), now);
        // Talent cards as they are owed: one per milestone, taken in turn from each path.
        while (ProductionMath.talentPicksOwed(r, s) > 0) {
            // Cards are dealt by milestone number: the first milestone deals set 1.
            var deal = p.deal(s.talents.size() + 1);
            if (deal.isEmpty()) break;
            var card = deal.get(s.talents.size() % deal.size());
            if (s.talents.contains(card.id())) break;
            s.talents.add(card.id());
        }
    }

    /** Keeps a level building and one waiting, then buys tools that cost less than the next level. */
    private static void spend(IdleRules ir, ProductionRules r, Profession p, StationProgress s, long now) {
        while (IdleMath.canQueue(s) && IdleMath.buyLevel(ir, r, s, now)) { }
        int[] tools = {ProductionRules.PACE, ProductionRules.HAUL, ProductionRules.FORTUNE, ProductionRules.STORES};
        double nextLevel = ProductionMath.levelCost(r, IdleMath.nextToBuy(s) + 1);
        boolean bought = true;
        while (bought) {
            bought = false;
            int cheapest = -1;
            double best = Double.MAX_VALUE;
            for (int tool : tools) {
                double cost = ProductionMath.stationToolCost(r, s.tools[tool]);
                if (cost < best) { best = cost; cheapest = tool; }
            }
            // A mine's ore ranks raise each ore's worth: bought by the same rule.
            int ore = -1;
            if ("miner".equals(s.profession))
                for (int i = 0; i < ProductionMath.openOres(r, s); i++) {
                    double cost = Math.ceil(ProductionMath.toolCost(r, s.oreRanks[i]));
                    if (cost < best) { best = cost; ore = i; }
                }
            if (best > s.purse || best >= nextLevel) break;
            bought = ore >= 0 ? ProductionMath.upgradeOre(r, s, ore) : cheapest >= 0 && ProductionMath.buyTool(r, s, cheapest);
        }
    }

    static String table(String title, List<Week> weeks) {
        var b = new StringBuilder(title).append('\n');
        b.append(String.format("%5s %6s %12s %14s %8s %8s %8s %6s%n", "week", "level", "goods/hour", "season score", "build h", "cost h", "purse h", "tools"));
        for (var w : weeks)
            b.append(String.format("%5d %6d %12s %14s %8.2f %8.2f %8.1f %6d%n", w.week(), w.level(), ProductionMath.format(w.perHour()),
                ProductionMath.format(w.score()), w.buildHours(), w.costHours(), w.purseHours(), w.tools()));
        return b.toString();
    }
}
