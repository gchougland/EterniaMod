package com.hexvane.eterniamod.discord;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

/** Real purchases through both stores, posted to a pretend Discord on this computer. */
class PurchasePostsTest {
    private static final String TOKEN = "pretend.token_for-tests.only", CHANNEL = "123456789012345678";
    private final EterniaServices services = new EterniaServices(new InMemoryStore());
    private final UUID player = UUID.randomUUID();
    private final List<JsonObject> posts = new CopyOnWriteArrayList<>();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Integer> answers = new LinkedBlockingQueue<>();
    private volatile CountDownLatch hold = new CountDownLatch(0);
    private volatile int calls;
    private HttpServer discord;
    private DiscordBot bot;

    @BeforeEach void open() throws Exception {
        discord = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        discord.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
        discord.createContext("/channels/" + CHANNEL + "/messages", exchange -> {
            calls++;
            var sent = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            try { hold.await(); } catch (InterruptedException e) { return; }
            Integer planned = answers.poll();
            int status = planned == null ? 200 : planned;
            if (status == 200) posts.add(sent);
            byte[] body = (status == 429 ? "{\"retry_after\":1}" : "{}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        discord.start();
        services.accounts().recordAuthenticatedLogin(player, "Sir_Bun*");
        services.commerce().register(new CommerceService.Product("topup", 1, "500 Crowns", List.of(new CommerceService.Benefit(PremiumService.CROWNS, OwnershipService.Kind.QUANTITY, 500, false)), false));
        services.commerce().register(new CommerceService.Product("monthly", 1, "Eternal", List.of(new CommerceService.Benefit("eternia:perk/test", OwnershipService.Kind.UNLOCK, 1, true)), true));
        services.premium().register(new PremiumService.Item("eternia:store/bed", 1, "Plushie Bed", "Soft.", "Furnishings", 200, List.of(new CommerceService.Benefit("eternia:prop/bed_test", OwnershipService.Kind.QUANTITY, 1, false))));
    }
    @AfterEach void close() { hold.countDown(); if (bot != null) bot.close(); discord.stop(0); }

    private void start(boolean names) {
        bot = DiscordBot.start(URI.create("http://127.0.0.1:" + discord.getAddress().getPort()),
            new DiscordSettings(TOKEN, "", Duration.ofMinutes(10), CHANNEL, names), () -> 0, Duration.ofMillis(50), warnings::add);
        services.onStoreSale(sale -> bot.sold(sale, services.accounts().displayNameNow(sale.player()).orElse(null)));
    }
    private void topup(String transaction) { services.commerce().fulfill(new CommerceService.VerifiedPurchase("tebex", transaction, "topup", "topup", 1, Owner.player(player), 1, "", null, null)); }
    private void month(String transaction, Instant from) { services.commerce().fulfill(new CommerceService.VerifiedPurchase("tebex", transaction, "monthly", "monthly", 1, Owner.player(player), 1, "sub", from, from.plus(Duration.ofDays(30)))); }
    private void buy(String request) { services.premium().purchase(player, "eternia:store/bed", 1, 200, request); }
    private List<String> texts(int expected) throws Exception {
        for (int i = 0; i < 400 && posts.size() < expected; i++) Thread.sleep(10);
        Thread.sleep(120);
        return posts.stream().map(p -> p.get("content").getAsString()).toList();
    }

    @Test @Timeout(20) void postsEachPurchaseOnceWithoutNames() throws Exception {
        start(false);
        topup("one"); topup("one");
        buy("click"); buy("click");
        assertThrows(DomainException.class, () -> buy("already owned"));
        month("m1", Instant.now()); month("m2", Instant.now().plus(Duration.ofDays(30)));
        assertEquals(List.of("🛒 A player bought **500 Crowns** on the website. Thank you!",
            "👑 A player bought **Plushie Bed** in the Crown Store for 200 Crowns.",
            "🛒 A player bought **Eternal** on the website. Thank you!",
            "🛒 A player renewed **Eternal** on the website. Thank you!"), texts(4));
        for (var post : posts) {
            assertEquals("{\"parse\":[]}", post.get("allowed_mentions").toString());
            assertTrue(post.get("enforce_nonce").getAsBoolean() && post.get("nonce").getAsString().length() <= 25);
        }
        assertEquals(4, posts.stream().map(p -> p.get("nonce")).distinct().count());
        assertTrue(warnings.isEmpty());
    }
    @Test @Timeout(20) void namesArePlainText() throws Exception {
        start(true);
        topup("one");
        assertEquals(List.of("🛒 **Sir\\_Bun\\*** bought **500 Crowns** on the website. Thank you!"), texts(1));
    }
    @Test @Timeout(20) void aPurchaseThatRollsBackIsNeverPosted() throws Exception {
        start(false);
        assertThrows(IllegalStateException.class, () -> services.batch(() -> { topup("one"); throw new IllegalStateException("undone"); }));
        assertTrue(texts(0).isEmpty());
    }
    @Test @Timeout(20) void waitsWhenAskedAndLosesNothing() throws Exception {
        start(false);
        answers.add(429);
        topup("one"); topup("two");
        assertEquals(2, texts(2).size());
        assertTrue(warnings.isEmpty());
    }
    @Test @Timeout(20) void wrongPermissionStopsAsking() throws Exception {
        start(false);
        answers.add(403);
        topup("one"); topup("two"); topup("three");
        assertTrue(texts(0).isEmpty());
        assertEquals(1, calls);
        assertEquals(1, warnings.size());
    }
    @Test @Timeout(20) void aSilentDiscordNeverDelaysAPurchase() throws Exception {
        hold = new CountDownLatch(1);
        start(false);
        long before = System.nanoTime();
        for (int i = 0; i < PurchasePosts.MOST_WAITING + 50; i++) topup("t" + i);
        assertTrue(System.nanoTime() - before < 5_000_000_000L);
        assertEquals(500L * (PurchasePosts.MOST_WAITING + 50), services.premium().balance(player).available());
        assertTrue(calls <= 1);
        long closing = System.nanoTime();
        bot.close();
        assertTrue(System.nanoTime() - closing < 6_000_000_000L);
        topup("after closing");
        assertEquals(500L * (PurchasePosts.MOST_WAITING + 51), services.premium().balance(player).available());
    }
    @Test void onlyTheOldestPostsAreDropped() {
        var full = new PurchasePosts(new DiscordApi(URI.create("http://127.0.0.1:1"), TOKEN), CHANNEL, warnings::add);
        for (int i = 0; i < PurchasePosts.MOST_WAITING * 2; i++) full.add(new StoreSale("s" + i, true, player, "Thing", 1, 0, false), null);
        assertEquals(1, warnings.size());
    }
}
