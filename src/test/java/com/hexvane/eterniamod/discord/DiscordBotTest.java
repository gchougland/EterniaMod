package com.hexvane.eterniamod.discord;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

/** Against a pretend Discord on this computer. */
class DiscordBotTest {
    private static final String TOKEN = "pretend.token_for-tests.only", CHANNEL = "123456789012345678";
    private final List<String> renames = new CopyOnWriteArrayList<>(), warnings = new CopyOnWriteArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile String name = "count", retry = "120.5";
    private volatile int type = 2, answer = 200;
    private volatile CountDownLatch hold = new CountDownLatch(0);
    private HttpServer discord;
    private URI address;

    @BeforeEach void open() throws Exception {
        discord = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        discord.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
        discord.createContext("/channels/" + CHANNEL, exchange -> {
            calls.incrementAndGet();
            String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try { hold.await(); } catch (InterruptedException e) { return; }
            int status = ("Bot " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                && exchange.getRequestHeaders().getFirst("User-Agent").startsWith("DiscordBot (") ? answer : 401;
            if (status == 200 && exchange.getRequestMethod().equals("PATCH")) {
                name = JsonParser.parseString(sent).getAsJsonObject().get("name").getAsString();
                renames.add(name);
            }
            byte[] body = (status == 429 ? "{\"retry_after\":" + retry + "}"
                : "{\"id\":\"" + CHANNEL + "\",\"type\":" + type + ",\"name\":\"" + name + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        discord.start();
        address = URI.create("http://127.0.0.1:" + discord.getAddress().getPort());
    }
    @AfterEach void close() { hold.countDown(); discord.stop(0); }

    private PlayerCountChannel channel() { return new PlayerCountChannel(new DiscordApi(address, TOKEN), CHANNEL, Duration.ofMinutes(10), warnings::add); }
    private static Instant at(int seconds) { return Instant.EPOCH.plusSeconds(seconds); }

    @Test void renamesOnlyWhenTheNumberChangedAndTheWaitIsOver() throws Exception {
        var channel = channel();
        channel.update(-1, at(0));
        assertEquals(0, calls.get(), "the server is not ready yet");
        channel.update(3, at(60));
        channel.update(4, at(120));
        channel.update(5, at(659));
        assertEquals(List.of("🟢 Players online: 3"), renames);
        channel.update(3, at(660));
        assertEquals(1, renames.size(), "back to the same number");
        channel.update(6, at(720));
        assertEquals(List.of("🟢 Players online: 3", "🟢 Players online: 6"), renames);
        channel.offline(Duration.ofSeconds(3));
        assertEquals("🔴 Server offline", name);
        assertTrue(warnings.isEmpty());
    }
    @Test void aRestartWithTheSameNumberSpendsNoRename() throws Exception {
        name = "🟢 Players online: 7";
        channel().update(7, at(0));
        assertTrue(renames.isEmpty());
    }
    @Test void waitsAsLongAsDiscordAsks() throws Exception {
        var channel = channel();
        channel.update(1, at(0));
        answer = 429;
        channel.update(2, at(600));
        answer = 200;
        int before = calls.get();
        channel.update(2, at(720));
        assertEquals(before, calls.get());
        channel.update(2, at(721));
        assertEquals("🟢 Players online: 2", name);
        assertTrue(warnings.isEmpty());
    }
    @Test void wrongSettingsStopAskingAndSayWhyOnce() throws Exception {
        for (int status : new int[]{401, 403, 404}) {
            answer = status; warnings.clear(); calls.set(0);
            var channel = channel();
            for (int i = 0; i < 5; i++) channel.update(i, at(i * 3600));
            channel.offline(Duration.ofSeconds(1));
            assertEquals(1, calls.get());
            assertEquals(1, warnings.size());
            assertFalse(warnings.getFirst().contains(TOKEN));
        }
    }
    @Test void neverRenamesAnOrdinaryChannel() throws Exception {
        type = 0;
        var channel = channel();
        channel.update(1, at(0)); channel.update(2, at(3600)); channel.offline(Duration.ofSeconds(1));
        assertTrue(renames.isEmpty());
        assertEquals(1, warnings.size());
    }
    @Test void recoversFromAnOutage() throws Exception {
        var channel = channel();
        answer = 503;
        channel.update(1, at(0)); channel.update(1, at(600));
        assertEquals(1, warnings.size(), "said once");
        answer = 200;
        channel.update(1, at(1200));
        assertEquals("🟢 Players online: 1", name);
    }
    @Test @Timeout(20) void theBotCountsThenSaysGoodbye() throws Exception {
        var bot = DiscordBot.start(address, new DiscordSettings(TOKEN, CHANNEL, Duration.ofMinutes(10), "", false), () -> 12, Duration.ofMillis(20), warnings::add);
        for (int i = 0; i < 250 && renames.isEmpty(); i++) Thread.sleep(20);
        bot.close(); bot.close();
        assertEquals(List.of("🟢 Players online: 12", "🔴 Server offline"), renames);
    }
    @Test @Timeout(20) void aSilentDiscordNeverHoldsUpTheServer() throws Exception {
        hold = new CountDownLatch(1);
        var bot = DiscordBot.start(address, new DiscordSettings(TOKEN, CHANNEL, Duration.ofMinutes(10), "", false), () -> 12, Duration.ofMillis(20), warnings::add);
        for (int i = 0; i < 250 && calls.get() == 0; i++) Thread.sleep(20);
        long start = System.nanoTime();
        bot.beginClose();
        assertTrue(System.nanoTime() - start < 500_000_000L, "starting to close does not wait");
        bot.close();
        assertTrue(System.nanoTime() - start < 6_000_000_000L);
        assertEquals(1, calls.get(), "calls never pile up");
    }
    @Test void settings() {
        assertNull(DiscordBot.start(DiscordSettings.from(Map.of(), warnings::add), () -> 1, warnings::add));
        assertTrue(warnings.isEmpty());
        var good = DiscordSettings.from(Map.of("ETERNIA_DISCORD_BOT_TOKEN", "Bot " + TOKEN, "ETERNIA_DISCORD_PLAYERS_CHANNEL", CHANNEL), warnings::add);
        assertTrue(good.showsPlayers());
        assertEquals(TOKEN, good.token());
        assertEquals(Duration.ofMinutes(10), good.playersEvery());
        assertFalse(good.toString().contains(TOKEN));
        assertTrue(warnings.isEmpty());
        var bad = DiscordSettings.from(Map.of("ETERNIA_DISCORD_BOT_TOKEN", "my secret\nvalue", "ETERNIA_DISCORD_PLAYERS_CHANNEL", "#players", "ETERNIA_DISCORD_PLAYERS_MINUTES", "1"), warnings::add);
        assertFalse(bad.showsPlayers());
        assertEquals(Duration.ofMinutes(10), bad.playersEvery());
        assertEquals(3, warnings.size());
        assertFalse(String.join(" ", warnings).contains("secret"));
    }
}
