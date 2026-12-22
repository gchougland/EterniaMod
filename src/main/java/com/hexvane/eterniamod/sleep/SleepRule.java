package com.hexvane.eterniamod.sleep;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** How many players in one world must be in bed to skip the night, and when morning is. Hytale-free so it can be tested. */
public final class SleepRule {
    private SleepRule() {}

    /** Half the players in the world, rounded up, and never fewer than one. */
    public static int needed(int players) { return Math.max(1, (players + 1) / 2); }

    /** True when enough players are asleep, but not all of them: the game skips the night itself when everyone sleeps. */
    public static boolean skipsNight(int asleep, int players) { return asleep < players && asleep >= needed(players); }

    /** The next time the clock reads {@code wakeUpHour}, such as 4.79, counted the way the game counts it. */
    public static Instant morning(Instant now, float wakeUpHour) {
        var time = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        int hour = (int) wakeUpHour;
        var morning = time.toLocalDate().atTime(hour, (int) ((wakeUpHour - hour) * 60));
        if (!time.isBefore(morning)) morning = morning.plusDays(1);
        return morning.toInstant(ZoneOffset.UTC);
    }
}
