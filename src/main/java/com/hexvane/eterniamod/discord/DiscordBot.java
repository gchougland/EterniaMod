package com.hexvane.eterniamod.discord;

import com.hexvane.eterniamod.domain.StoreSale;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * The server's Discord bot. One thread of its own makes every call, so Discord can be slow or down without a world, a
 * tick or the database ever waiting on it. Every further feature belongs on this thread too.
 */
public final class DiscordBot implements AutoCloseable {
    private static final Duration GOODBYE = Duration.ofSeconds(3);
    private final ScheduledThreadPoolExecutor worker;
    private final DiscordSettings settings;
    /** Null while that feature is off. */
    private final PlayerCountChannel players;
    private final PurchasePosts purchases;
    private final Consumer<String> warn;
    private boolean closing;

    private DiscordBot(URI address, DiscordSettings settings, IntSupplier online, Duration look, Consumer<String> warn) {
        this.warn = warn;
        this.settings = settings;
        var api = new DiscordApi(address, settings.token());
        players = settings.showsPlayers() ? new PlayerCountChannel(api, settings.playersChannel(), settings.playersEvery(), warn) : null;
        purchases = settings.postsPurchases() ? new PurchasePosts(api, settings.purchasesChannel(), warn) : null;
        worker = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("eternia-discord").factory());
        worker.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        // Reading the count is only a number in memory, so look often: after a quiet spell a change shows within a minute.
        if (players != null) worker.scheduleWithFixedDelay(() -> update(online), look.toMillis(), look.toMillis(), TimeUnit.MILLISECONDS);
        // Posts go out as they come; this only picks up what had to wait.
        if (purchases != null) worker.scheduleWithFixedDelay(this::post, look.toMillis(), Math.min(look.toMillis(), 10_000), TimeUnit.MILLISECONDS);
    }

    /** Null when no feature is set up. */
    public static DiscordBot start(DiscordSettings settings, IntSupplier online, Consumer<String> warn) {
        return start(DiscordApi.DISCORD, settings, online, Duration.ofMinutes(1), warn);
    }

    static DiscordBot start(URI address, DiscordSettings settings, IntSupplier online, Duration look, Consumer<String> warn) {
        return settings.showsPlayers() || settings.postsPurchases() ? new DiscordBot(address, settings, online, look, warn) : null;
    }

    private void update(IntSupplier online) {
        try { players.update(online.getAsInt(), Instant.now()); }
        catch (InterruptedException stopping) { Thread.currentThread().interrupt(); }
        catch (RuntimeException failure) { warn.accept("The Discord player count could not be updated: " + failure.getClass().getSimpleName()); }
    }

    /** Hands a purchase over and returns at once; never fails, whatever Discord does. {@code name} may be null. */
    public void sold(StoreSale sale, String name) {
        if (purchases == null) return;
        try { worker.execute(() -> { purchases.add(sale, settings.purchaseNames() ? name : null); post(); }); }
        catch (java.util.concurrent.RejectedExecutionException closed) { /* the server is closing */ }
    }

    private void post() {
        try { purchases.send(Instant.MAX, Duration.ofSeconds(10)); }
        catch (InterruptedException stopping) { Thread.currentThread().interrupt(); }
        catch (RuntimeException failure) { warn.accept("A purchase could not be posted to Discord: " + failure.getClass().getSimpleName()); }
    }

    /** Starts saying goodbye without waiting, so it runs beside the rest of the shutdown. */
    public synchronized void beginClose() {
        if (closing) return;
        closing = true;
        worker.execute(() -> {
            Instant end = Instant.now().plus(GOODBYE);
            try {
                if (players != null) players.offline(GOODBYE);
                if (purchases != null) purchases.send(end, Duration.ofSeconds(1));
            } catch (InterruptedException stopping) { Thread.currentThread().interrupt(); }
        });
        worker.shutdown();
    }

    /** Waits a few seconds at most: a Discord outage may not hold up a restart. */
    @Override public void close() {
        beginClose();
        try { if (!worker.awaitTermination(GOODBYE.toMillis() + 1000, TimeUnit.MILLISECONDS)) worker.shutdownNow(); }
        catch (InterruptedException stopping) { worker.shutdownNow(); Thread.currentThread().interrupt(); }
    }
}
