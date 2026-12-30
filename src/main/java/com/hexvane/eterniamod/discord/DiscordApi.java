package com.hexvane.eterniamod.discord;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Plain calls to Discord as the server's bot. Every call waits for the network: only for {@link DiscordBot}'s own thread. */
final class DiscordApi {
    static final URI DISCORD = URI.create("https://discord.com/api/v10");
    /** {@code retryAfter} is zero unless Discord asked for a pause. */
    record Reply(int status, JsonObject body, Duration retryAfter) {
        boolean ok() { return status / 100 == 2; }
        boolean limited() { return status == 429; }
        /** The settings are wrong: asking again cannot help, and Discord blocks servers that keep asking. */
        boolean refused() { return status / 100 == 4 && !limited(); }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI base;
    private final String token;

    DiscordApi(URI base, String token) { this.base = base; this.token = token; }

    Reply call(String method, String path, JsonObject body, Duration timeout) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
            .header("Authorization", "Bot " + token)
            .header("User-Agent", "DiscordBot (https://discord.com/developers/docs, 1.0)");
        if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
        else request.header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonObject answer;
        try { answer = JsonParser.parseString(response.body()).getAsJsonObject(); }
        catch (RuntimeException notJson) { answer = new JsonObject(); }
        return new Reply(response.statusCode(), answer, response.statusCode() == 429 ? pause(response, answer) : Duration.ZERO);
    }

    private static Duration pause(HttpResponse<String> response, JsonObject answer) {
        double seconds = 60;
        try {
            seconds = answer.has("retry_after") ? answer.get("retry_after").getAsDouble()
                : Double.parseDouble(response.headers().firstValue("Retry-After").orElse("60"));
        } catch (RuntimeException unreadable) { /* a minute */ }
        return Duration.ofMillis((long) (Math.clamp(seconds, 1, 86_400) * 1000));
    }
}
