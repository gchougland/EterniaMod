package com.hexvane.eterniamod.discord;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;

/** A voice channel nobody joins, whose name shows how many players are online. Used by one thread at a time. */
final class PlayerCountChannel {
    static final String OFFLINE = "🔴 Server offline";
    private static final int VOICE = 2;
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final DiscordApi api;
    private final String path;
    private final Duration every;
    private final Consumer<String> warn;
    private String shown;
    private Instant next = Instant.MIN;
    private boolean off, unreachable;

    PlayerCountChannel(DiscordApi api, String channel, Duration every, Consumer<String> warn) {
        this.api = api; this.path = "/channels/" + channel; this.every = every; this.warn = warn;
    }

    static String name(int players) { return "🟢 Players online: " + players; }

    /** Renames the channel if the number changed and the last rename is long enough ago. */
    void update(int players, Instant now) throws InterruptedException {
        if (off || players < 0 || now.isBefore(next)) return;
        try {
            if (shown == null && !look(now)) return;
            String name = name(players);
            if (name.equals(shown)) return;
            var reply = rename(name, WAIT);
            if (reply.ok()) { shown = name; next = now.plus(every); unreachable = false; }
            else failed(reply, now);
        } catch (IOException failure) { lost(now, "it could not be reached"); }
    }

    /** One try, while the server closes. */
    void offline(Duration timeout) throws InterruptedException {
        // Not once connected yet: the channel was never this server's to change.
        if (off || shown == null || shown.equals(OFFLINE)) return;
        try {
            var reply = rename(OFFLINE, timeout);
            if (reply.ok()) shown = OFFLINE;
            else warn.accept("The Discord player count channel could not be set to offline (answer " + reply.status() + ")");
        } catch (IOException failure) { warn.accept("The Discord player count channel could not be set to offline"); }
    }

    /** Reads the name it has now, so a restart does not spend a rename, and makes sure this is a voice channel. */
    private boolean look(Instant now) throws IOException, InterruptedException {
        var reply = api.call("GET", path, null, WAIT);
        if (!reply.ok()) { failed(reply, now); return false; }
        if (!reply.body().has("type") || reply.body().get("type").getAsInt() != VOICE) {
            off = true;
            warn.accept("ETERNIA_DISCORD_PLAYERS_CHANNEL is not a voice channel, so it is left alone. Make a voice channel for the player count and use its ID");
            return false;
        }
        shown = reply.body().has("name") && !reply.body().get("name").isJsonNull() ? reply.body().get("name").getAsString() : "";
        unreachable = false;
        return true;
    }

    private DiscordApi.Reply rename(String name, Duration timeout) throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("name", name);
        return api.call("PATCH", path, body, timeout);
    }

    private void failed(DiscordApi.Reply reply, Instant now) {
        if (reply.limited()) { next = now.plus(reply.retryAfter()); return; }
        if (!reply.refused()) { lost(now, "it answered " + reply.status()); return; }
        off = true;
        warn.accept("The Discord player count channel is off until the next restart: " + switch (reply.status()) {
            case 401 -> "Discord did not accept the bot token";
            case 403 -> "the bot may not change that channel. Give it View Channel, Connect and Manage Channel there";
            case 404 -> "Discord has no channel with that ID, or the bot is not in that server";
            default -> "Discord answered " + reply.status();
        });
    }

    /** Discord trouble passes by itself: say so once, and try again after the usual wait. */
    private void lost(Instant now, String why) {
        next = now.plus(every);
        if (!unreachable) warn.accept("Discord: " + why + ". The player count channel tries again in " + every.toMinutes() + " minutes");
        unreachable = true;
    }
}
