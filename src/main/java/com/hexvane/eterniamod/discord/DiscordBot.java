package com.hexvane.eterniamod.discord;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * The server's Discord bot. One thread of its own makes every call, so Discord can be slow or down without a world, a
 * tick or the database ever waiting on it. Further features (posts about purchases, for example) belong on this thread too.
 */
public final class DiscordBot implements AutoCloseable {
    private static final Duration GOODBYE = Duration.ofSeconds(3);
    private final ScheduledThreadPoolExecutor worker;
    private final PlayerCountChannel players;
    private final Consumer<String> warn;
    private boolean closing;

    private DiscordBot(URI address, DiscordSettings settings, IntSupplier online, Duration look, Consumer<String> warn) {
        this.warn = warn;
        players = new PlayerCountChannel(new DiscordApi(address, settings.token()), settings.playersChannel(), settings.playersEvery(), warn);
        worker = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("eternia-discord").factory());
        worker.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        // Reading the count is only a number in memory, so look often: after a quiet spell a change shows within a minute.
        worker.scheduleWithFixedDelay(() -> update(online), look.toMillis(), look.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Null when no feature is set up. */
    public static DiscordBot start(DiscordSettings settings, IntSupplier online, Consumer<String> warn) {
        return start(DiscordApi.DISCORD, settings, online, Duration.ofMinutes(1), warn);
    }

    static DiscordBot start(URI address, DiscordSettings settings, IntSupplier online, Duration look, Consumer<String> warn) {
        return settings.showsPlayers() ? new DiscordBot(address, settings, online, look, warn) : null;
    }

    private void update(IntSupplier online) {
        try { players.update(online.getAsInt(), Instant.now()); }
        catch (InterruptedException stopping) { Thread.currentThread().interrupt(); }
        catch (RuntimeException failure) { warn.accept("The Discord player count could not be updated: " + failure.getClass().getSimpleName()); }
    }

    /** Starts saying goodbye without waiting, so it runs beside the rest of the shutdown. */
    public synchronized void beginClose() {
        if (closing) return;
        closing = true;
        worker.execute(() -> {
            try { players.offline(GOODBYE); } catch (InterruptedException stopping) { Thread.currentThread().interrupt(); }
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
