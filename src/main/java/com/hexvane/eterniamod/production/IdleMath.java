package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionMath.Haul;
import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.ArrayList;
import java.util.List;

/**
 * Idle-Tale Lite: a station's purse, score and bonus bucket at any moment, worked out from a few saved numbers instead
 * of being stepped every quarter second. No server types, so it is unit tested.
 *
 * <p>A station earns its average rate (its quirk included) from {@link StationProgress#bankedAt} until it stops, three
 * days after its owner's last visit or when a Vacation ends. The rate steps up when a build finishes. On top of it come
 * the day's hand presses, the online bonus (up to its daily allowance) and spy boosts. {@link #bank} writes the total
 * back; banking at any moment gives the same result as banking once at the end.
 */
public final class IdleMath {
    private IdleMath() {}

    public static final long HOUR = 3_600_000L, DAY = 86_400_000L;

    /** What a station's owner did that changes its earnings. {@code online} holds for the whole time being banked. */
    public record Visit(long lastVisitAt, long vacationUntil, boolean online) {}

    /** Goods an hour at a level, before any bonus. */
    @FunctionalInterface
    public interface Rates { double perHour(int level); }

    /** What one bank added. {@code stopped} is true when the station had stopped earning by then. */
    public record Banked(double made, int levelsFinished, boolean stopped) {
        static final Banked NOTHING = new Banked(0, 0, false);
    }

    public static long day(long millis) { return Math.floorDiv(millis, DAY); }

    /** When a station stops earning: three days after the last visit, or the end of a Vacation if that is later. */
    public static long stopsAt(IdleRules ir, Visit v) {
        return Math.max(v.lastVisitAt() + Math.round(ir.stopDays() * DAY), v.vacationUntil());
    }

    // ---- the rate ----

    /**
     * The average goods an hour, with the quirk's average folded in: veins, Harvest Day, the big catch and timber. Only
     * permanent things count here (level, tools, cards, album, Renown, ores); the day's presses are added by the bank.
     */
    public static double perHour(ProductionRules r, Profession p, StationProgress s, Mods m) {
        return ProductionMath.perMinute(r, p, s, m) * 60 * quirkAverage(r, p, m);
    }

    /** How much richer the quirk makes loads on average. The big catch and timber are already in the per minute rate. */
    public static double quirkAverage(ProductionRules r, Profession p, Mods m) {
        if (p.harvest()) {
            int every = ProductionMath.harvestEvery(r, m);
            return (every - 1 + ProductionMath.harvestWorth(r, m)) / every;
        }
        if (Profession.VEINS.equals(p.quirkKind())) {
            double chance = r.veinChance() * m.veinChance;
            int rich = r.veinCycles() + m.veinCycles;
            if (chance <= 0 || rich <= 0) return 1;
            // A vein is struck on an ordinary load after 1/chance of them on average, then runs for its rich loads.
            return 1 + (r.veinBoost() - 1) * rich / (1 / chance + rich);
        }
        return 1;
    }

    /** The rate at any level, with everything else about the station as it is now. Mods never depend on the level. */
    public static Rates rates(ProductionRules r, Profession p, StationProgress s, Mods m) {
        var probe = new StationProgress();
        probe.profession = s.profession;
        System.arraycopy(s.oreRanks, 0, probe.oreRanks, 0, s.oreRanks.length);
        return level -> {
            synchronized (probe) {
                probe.level = level;
                return perHour(r, p, probe, m);
            }
        };
    }

    public static double pressBonus(IdleRules ir, StationProgress s, long day) {
        int grip = s.tools[StationProgress.HAND_EFFICIENCY];
        return s.pressesOn(day) * (ir.pressBonus() + ir.firmGripBonus() * grip / (grip + 5.0));
    }

    /** How much the day's presses, the online bonus and spy boosts multiply the base rate. Used by banking and screens alike. */
    static double boost(IdleRules ir, StationProgress s, long day, boolean online, int spies) {
        return (1 + pressBonus(ir, s, day)) * (1 + (online ? ir.onlineBonus() : 0) + spies * ir.spyBonus());
    }

    /**
     * The rate right now and what makes it up. {@code base} already holds the level, tools, talents, album and Renown;
     * the other parts are fractions added on top. {@code onlineLeft} is the online bonus time left today.
     */
    public record Rate(double base, double perHour, boolean earning, boolean online, long onlineLeft, int spies, double spyBonus, double presses) {}

    public static Rate rate(IdleRules ir, StationProgress s, Visit v, long[] spyEnds, Rates rates, long now) {
        long day = day(now);
        boolean earning = now < stopsAt(ir, v);
        long used = s.onlineDay == day ? s.onlineMsToday : 0;
        long left = Math.max(0, Math.round(ir.onlineHoursDaily() * HOUR) - used);
        boolean online = earning && v.online() && left > 0;
        int spies = 0;
        for (long end : spyEnds) if (end > now) spies++;
        double base = rates.perHour(s.level);
        return new Rate(base, earning ? base * boost(ir, s, day, online, spies) : 0, earning, online, left, spies, spies * ir.spyBonus(), pressBonus(ir, s, day));
    }

    public static double bucketCap(IdleRules ir, Rates rates, int level) { return rates.perHour(level) * ir.bucketHours(); }

    // ---- banking ----

    /**
     * Brings the station up to {@code now}: pays what it earned into the purse, the score and the bucket, finishes any
     * builds that came due, and moves {@code bankedAt} to {@code now}. Builds finish even after the station has stopped
     * earning. {@code spyEnds} are the end times of the plot's spy boosts. The live bonus is paid too.
     */
    public static Banked bank(IdleRules ir, ProductionRules r, StationProgress s, Visit v, long[] spyEnds, Rates rates, long now) {
        if (s.bankedAt <= 0) {
            s.bankedAt = now;
            s.seasonPeak = Math.max(s.seasonPeak, s.level);
            return Banked.NOTHING;
        }
        double made = 0;
        int levels = 0;
        long t = s.bankedAt, stop = stopsAt(ir, v);
        levels += finishBuilds(ir, s, t);
        while (t < now) {
            long day = day(t);
            long next = Math.min(now, (day + 1) * DAY);
            if (s.upgradeEndsAt > t) next = Math.min(next, s.upgradeEndsAt);
            if (stop > t) next = Math.min(next, stop);
            for (long end : spyEnds) if (end > t) next = Math.min(next, end);
            boolean earning = t < stop;
            boolean onlineBonus = false;
            if (earning && v.online()) {
                if (s.onlineDay != day) { s.onlineDay = day; s.onlineMsToday = 0; }
                long left = Math.round(ir.onlineHoursDaily() * HOUR) - s.onlineMsToday;
                if (left > 0) { onlineBonus = true; next = Math.min(next, t + left); }
            }
            long span = next - t;
            if (earning && span > 0) {
                int spies = 0;
                for (long end : spyEnds) if (end > t) spies++;
                double base = rates.perHour(s.level);
                double boost = boost(ir, s, day, onlineBonus, spies);
                double goods = base * boost * span / HOUR;
                pay(r, s, goods, bucketCap(ir, rates, s.level));
                made += goods;
                if (onlineBonus) s.onlineMsToday += span;
            }
            t = next;
            levels += finishBuilds(ir, s, t);
        }
        if (s.live > 0) pay(r, s, s.live, bucketCap(ir, rates, s.level));
        else if (s.live < 0) {
            // Unlucky watched loads: the average was paid in advance, so take back the difference.
            s.purse = Math.max(0, s.purse + s.live);
            s.lifetime = Math.max(0, s.lifetime + s.live);
        }
        made += s.live;
        s.live = 0;
        s.bankedAt = Math.max(s.bankedAt, now);
        s.seasonPeak = Math.max(s.seasonPeak, s.level);
        return new Banked(made, levels, now >= stop);
    }

    /** The station as it would be at {@code now}, without changing it. For screens, the HUD and the leaderboard. */
    public static StationProgress at(IdleRules ir, ProductionRules r, StationProgress s, Visit v, long[] spyEnds, Rates rates, long now) {
        var copy = s.copy();
        bank(ir, r, copy, v, spyEnds, rates, now);
        return copy;
    }

    /** Goods into the purse and the score, and into the bucket up to its cap. A mine keeps the bucket by ore. */
    static void pay(ProductionRules r, StationProgress s, double goods, double cap) {
        if (!(goods > 0)) return;
        s.purse += goods;
        s.lifetime += goods;
        double room = Math.max(0, cap - s.bucket);
        double toBucket = Math.min(room, goods);
        if (toBucket <= 0) return;
        s.bucket += toBucket;
        if (!"miner".equals(s.profession)) return;
        int ores = ProductionMath.openOres(r, s);
        double weights = 0;
        for (int i = 0; i < ores; i++) weights += ProductionMath.oreWeight(s, i);
        for (int i = 0; i < ores; i++) s.oreValue[i] += toBucket * ProductionMath.oreWeight(s, i) / weights;
    }

    private static int finishBuilds(IdleRules ir, StationProgress s, long t) {
        int done = 0;
        while (s.upgradeEndsAt > 0 && s.upgradeEndsAt <= t) {
            long finished = s.upgradeEndsAt;
            s.level++;
            s.peakLevel = Math.max(s.peakLevel, s.level);
            s.seasonPeak = Math.max(s.seasonPeak, s.level);
            done++;
            if (s.queuedLevels > 0) {
                s.queuedLevels--;
                s.upgradeEndsAt = finished + buildMillis(ir, s.level);
            } else s.upgradeEndsAt = 0;
        }
        return done;
    }

    // ---- levels ----

    /** How long building from {@code level} to the next takes. */
    public static long buildMillis(IdleRules ir, int level) {
        double seconds = ir.buildFirstSeconds() * Math.pow(ir.buildGrowth(), Math.max(0, level - 1));
        return Math.round(Math.min(ir.buildMaxSeconds(), seconds) * 1000);
    }

    /** The level the next purchase would build to the one after: past the build in progress. */
    public static int nextToBuy(StationProgress s) { return s.level + (s.upgradeEndsAt > 0 ? 1 : 0); }

    public static boolean canQueue(StationProgress s) { return s.upgradeEndsAt == 0 || s.queuedLevels == 0; }

    /**
     * Pays for one level. With nothing building it starts at once; while one builds it waits behind it. Only one can
     * wait. Bank first. Returns false when it cannot be bought.
     */
    public static boolean buyLevel(IdleRules ir, ProductionRules r, StationProgress s, long now) {
        if (!canQueue(s)) return false;
        double cost = ProductionMath.levelCost(r, nextToBuy(s));
        if (!(cost <= s.purse)) return false;
        s.purse -= cost;
        if (s.upgradeEndsAt == 0) s.upgradeEndsAt = now + buildMillis(ir, s.level);
        else s.queuedLevels = 1;
        return true;
    }

    /** Hands back the waiting level's price. The one already building cannot be cancelled. */
    public static boolean cancelQueued(ProductionRules r, StationProgress s) {
        if (s.queuedLevels <= 0) return false;
        s.purse += ProductionMath.levelCost(r, s.level + 1);
        s.queuedLevels = 0;
        return true;
    }

    // ---- collecting ----

    /** The best roll the Cart tool allows: from 5%, slowly towards 25%. */
    public static double cartTop(IdleRules ir, StationProgress s) {
        int rank = s.tools[ProductionRules.STORES];
        return ir.cartBase() + ir.cartTop() * rank / (rank + ir.cartHalfRank());
    }

    /**
     * Pays the bucket's bonus. The goods themselves are already in the purse; this adds the cart roll (from
     * {@code roll}, 0 to 1), the streak and the first collect card on top, plus any rare finds waiting. {@code ore} sells
     * one ore's share of a mine's bucket, -1 for all of it. Bank first.
     */
    public static Haul collect(IdleRules ir, ProductionRules r, StationProgress s, Mods m, Rates rates,
                               int streakDays, boolean firstToday, int ore, double roll) {
        double base = ore < 0 ? s.bucket : s.oreValue[ore];
        double cap = bucketCap(ir, rates, s.level);
        double fill = cap <= 0 ? 0 : Math.clamp(s.bucket / cap, 0, 1);
        double cart = ir.cartBase() + Math.clamp(roll, 0, 1) * (cartTop(ir, s) - ir.cartBase());
        double streak = r.streakStep() * Math.clamp(streakDays, 0, r.streakDays());
        boolean doubled = firstToday && m.firstCollect > 1;
        double bonus = Math.floor(base * ((1 + cart) * (1 + streak) * (doubled ? m.firstCollect : 1) - 1));
        var finds = ore < 0 ? new ArrayList<>(s.waitingFinds) : List.<String>of();
        double findValue = 0;
        for (String find : finds) findValue += Math.floor(ProductionMath.perCycle(r, s, m) * 30 * m.rareValue);
        double amount = bonus + findValue;
        boolean record = amount > s.bestHaul && s.bestHaul > 0;
        if (ore < 0) {
            java.util.Arrays.fill(s.oreValue, 0);
            s.bucket = 0;
            s.waitingFinds.clear();
        } else {
            s.oreValue[ore] = 0;
            s.bucket = Math.max(0, s.bucket - base);
        }
        s.finds.addAll(finds);
        s.purse += amount;
        s.lifetime += amount;
        s.bestHaul = Math.max(s.bestHaul, amount);
        return new Haul(amount, base, fill, cart, streak, doubled, finds,
            ProductionMath.pieces(base + amount, ProductionMath.goodsTier(r, s.level)), record);
    }

    // ---- old rows ----

    /**
     * Turns a station saved before Idle-Tale Lite into the new shape. The old stockpile had not reached the purse or
     * the score yet, so it is paid into both and becomes the bucket; waiting finds stay. Returns false if it was
     * already converted.
     */
    public static boolean migrate(StationProgress s, long now) {
        if (s.bankedAt > 0) return false;
        double stock = Math.max(0, s.stockpile);
        s.purse += stock;
        s.lifetime += stock;
        s.bucket = stock;
        s.stockpile = 0;
        s.full = false;
        s.seasonPeak = Math.max(s.seasonPeak, s.level);
        s.bankedAt = now;
        return true;
    }
}
