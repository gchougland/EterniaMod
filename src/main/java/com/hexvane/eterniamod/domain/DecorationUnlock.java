package com.hexvane.eterniamod.domain;

/** A decoration grant licenses the design even if its original copy is already on a plot. */
public final class DecorationUnlock {
    private DecorationUnlock() {}

    public static boolean applies(String content) {
        return content.startsWith("eternia:prop/") && !content.startsWith("eternia:prop/station_")
            && !content.equals("eternia:prop/guild_waygate");
    }
}
