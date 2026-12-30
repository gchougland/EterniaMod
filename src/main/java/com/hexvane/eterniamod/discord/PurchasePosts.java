package com.hexvane.eterniamod.discord;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.hexvane.eterniamod.domain.StoreSale;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Consumer;

/** Posts each store purchase to one channel, in order. Posts wait in memory while Discord is away. Used by one thread at a time. */
final class PurchasePosts {
    static final int MOST_WAITING = 200;
    private static final Duration AGAIN = Duration.ofSeconds(30);
    private record Post(String text, String nonce) {}

    private final DiscordApi api;
    private final String path;
    private final Consumer<String> warn;
    private final ArrayDeque<Post> waiting = new ArrayDeque<>();
    private Instant next = Instant.MIN;
    private boolean off, unreachable, full;

    PurchasePosts(DiscordApi api, String channel, Consumer<String> warn) {
        this.api = api; this.path = "/channels/" + channel + "/messages"; this.warn = warn;
    }

    /** {@code name} is null when buyers are not named. */
    static String text(StoreSale sale, String name) {
        String who = name == null || name.isBlank() ? sale.player() == null ? "A guild" : "A player" : "**" + plain(name) + "**";
        String what = "**" + plain(sale.item()) + "**" + (sale.quantity() > 1 ? " x" + sale.quantity() : "");
        return sale.website()
            ? "🛒 " + who + (sale.renewal() ? " renewed " : " bought ") + what + " on the website. Thank you!"
            : "👑 " + who + " bought " + what + " in the Crown Store for " + String.format(java.util.Locale.ROOT, "%,d", sale.crowns()) + (sale.crowns() == 1 ? " Crown." : " Crowns.");
    }

    /** A name is only ever text: no bold, links or hidden parts. */
    private static String plain(String text) { return text.replaceAll("[\\p{Cntrl}]", " ").replaceAll("([\\\\*_`~|>#\\[\\]()<:@])", "\\\\$1"); }

    void add(StoreSale sale, String name) {
        if (off) return;
        if (waiting.size() >= MOST_WAITING) {
            waiting.removeFirst();
            if (!full) warn.accept("Too many purchase posts are waiting for Discord, so the oldest are dropped. The purchases themselves are fine");
            full = true;
        }
        // Discord answers a repeated nonce with the first message, so a lost reply does not post twice.
        waiting.addLast(new Post(text(sale, name), UUID.nameUUIDFromBytes(sale.id().getBytes(StandardCharsets.UTF_8)).toString().replace("-", "").substring(0, 24)));
    }

    /** Sends what is waiting, until Discord asks for a pause or {@code until} passes. */
    void send(Instant until, Duration timeout) throws InterruptedException {
        while (!off && !waiting.isEmpty()) {
            Instant now = Instant.now();
            if (now.isBefore(next) || now.isAfter(until)) return;
            var post = waiting.getFirst();
            var body = new JsonObject();
            body.addProperty("content", post.text());
            body.addProperty("nonce", post.nonce());
            body.addProperty("enforce_nonce", true);
            var mentions = new JsonObject();
            mentions.add("parse", new JsonArray());
            body.add("allowed_mentions", mentions);
            DiscordApi.Reply reply;
            try { reply = api.call("POST", path, body, timeout); }
            catch (IOException failure) { lost("it could not be reached"); return; }
            if (reply.ok()) { waiting.removeFirst(); unreachable = full = false; }
            else if (reply.limited()) { next = Instant.now().plus(reply.retryAfter()); return; }
            else if (reply.status() == 400) { waiting.removeFirst(); warn.accept("Discord did not accept a purchase post, so it was left out"); }
            else if (reply.refused()) {
                off = true; waiting.clear();
                warn.accept("Purchase posts are off until the next restart: " + switch (reply.status()) {
                    case 401 -> "Discord did not accept the bot token";
                    case 403 -> "the bot may not post in that channel. Give it View Channel and Send Messages there";
                    case 404 -> "Discord has no channel with that ID, or the bot is not in that server";
                    default -> "Discord answered " + reply.status();
                });
            } else { lost("it answered " + reply.status()); return; }
        }
    }

    private void lost(String why) {
        next = Instant.now().plus(AGAIN);
        if (!unreachable) warn.accept("Discord: " + why + ". Purchase posts wait and are tried again every " + AGAIN.toSeconds() + " seconds");
        unreachable = true;
    }
}
