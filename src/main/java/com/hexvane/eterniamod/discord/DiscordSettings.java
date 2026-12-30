package com.hexvane.eterniamod.discord;

import java.time.Duration;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The Discord bot's settings. Blank settings, or ones that cannot be right, leave a feature off with a warning: Discord
 * must never keep the game server from starting.
 */
public record DiscordSettings(String token, String playersChannel, Duration playersEvery, String purchasesChannel, boolean purchaseNames) {
    /** Discord allows about two renames of one channel in ten minutes. One is kept free for "Server offline". */
    static final int DEFAULT_MINUTES = 10, FEWEST_MINUTES = 5;

    public static DiscordSettings from(Map<String, String> settings, Consumer<String> warn) {
        String token = settings.getOrDefault("ETERNIA_DISCORD_BOT_TOKEN", "").strip();
        if (token.startsWith("Bot ")) token = token.substring(4).strip();
        if (!token.isEmpty() && !token.matches("[A-Za-z0-9._-]{20,200}")) {
            warn.accept("ETERNIA_DISCORD_BOT_TOKEN does not look like a bot token, so the Discord bot is off");
            token = "";
        }
        String channel = channel(settings, "ETERNIA_DISCORD_PLAYERS_CHANNEL", "the player count channel is", warn);
        String purchases = channel(settings, "ETERNIA_DISCORD_PURCHASES_CHANNEL", "purchase posts are", warn);
        boolean names = settings.getOrDefault("ETERNIA_DISCORD_PURCHASES_NAMES", "").strip().equalsIgnoreCase("on");
        int minutes = DEFAULT_MINUTES;
        String every = settings.getOrDefault("ETERNIA_DISCORD_PLAYERS_MINUTES", "").strip();
        if (!every.isEmpty()) {
            if (every.matches("[0-9]{1,4}") && Integer.parseInt(every) >= FEWEST_MINUTES) minutes = Integer.parseInt(every);
            else warn.accept("ETERNIA_DISCORD_PLAYERS_MINUTES must be " + FEWEST_MINUTES + " or more, so " + DEFAULT_MINUTES + " is used");
        }
        if (token.isEmpty() && !(channel + purchases).isEmpty()) warn.accept("The Discord channels need a working ETERNIA_DISCORD_BOT_TOKEN too, so they are off");
        return new DiscordSettings(token, channel, Duration.ofMinutes(minutes), purchases, names);
    }

    private static String channel(Map<String, String> settings, String key, String feature, Consumer<String> warn) {
        String id = settings.getOrDefault(key, "").strip();
        if (id.isEmpty() || id.matches("[0-9]{15,22}")) return id;
        warn.accept(key + " must be a channel ID (a long number), so " + feature + " off");
        return "";
    }

    public boolean showsPlayers() { return !token.isEmpty() && !playersChannel.isEmpty(); }
    public boolean postsPurchases() { return !token.isEmpty() && !purchasesChannel.isEmpty(); }

    @Override public String toString() { return "DiscordSettings[bot=" + (token.isEmpty() ? "off" : "on") + ", player count channel=" + (showsPlayers() ? "on" : "off")
        + ", purchase posts=" + (!postsPurchases() ? "off" : purchaseNames ? "on, with names" : "on, without names") + "]"; }
}
