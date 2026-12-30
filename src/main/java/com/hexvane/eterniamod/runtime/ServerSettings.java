package com.hexvane.eterniamod.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** Private operator settings for hosts that cannot pass environment variables to Java. */
public final class ServerSettings {
    public static final String FILE_NAME = "eternia-server.properties";
    private static final Set<String> KEYS = Set.of(
        "ETERNIA_MODE", "ETERNIA_DATABASE_URL", "ETERNIA_DATABASE_USER", "ETERNIA_DATABASE_PASSWORD",
        "ETERNIA_WEBSITE_URL", "ETERNIA_DISCORD_URL", "ETERNIA_BRIDGE_ADDRESS", "ETERNIA_BRIDGE_PORT", "ETERNIA_BRIDGE_TOKEN",
        "ETERNIA_TEBEX_WEBHOOK_SECRET", "ETERNIA_ALPHA", "ETERNIA_STARTING_CROWNS", "ETERNIA_STARTING_COINS",
        "ETERNIA_BETA_CREATORS", "ETERNIA_BETA_CREATOR_ALLOWANCE", "ETERNIA_BETA_CREATOR_BONUS",
        "ETERNIA_TELEPORTER_MAP",
        "ETERNIA_DISCORD_BOT_TOKEN", "ETERNIA_DISCORD_PLAYERS_CHANNEL", "ETERNIA_DISCORD_PLAYERS_MINUTES",
        "ETERNIA_DISCORD_PURCHASES_CHANNEL", "ETERNIA_DISCORD_PURCHASES_NAMES");
    private static final String TEMPLATE = """
        # Eternia server settings. Keep this file private and outside source control.
        # Fill in values after = without surrounding quotes, then stop and start the server.
        # Nonblank environment variables override this file. Blank values use defaults.
        # This is a Java properties file: write a literal backslash as two backslashes.
        # Production requires PostgreSQL. Local mode is only for isolated development.
        ETERNIA_MODE=production
        ETERNIA_DATABASE_URL=
        ETERNIA_DATABASE_USER=
        ETERNIA_DATABASE_PASSWORD=
        ETERNIA_WEBSITE_URL=
        # Public Discord invitation shared by the Hub town crier.
        ETERNIA_DISCORD_URL=

        # Optional website and Tebex connection. Leave blank until configured.
        ETERNIA_BRIDGE_ADDRESS=
        ETERNIA_BRIDGE_PORT=
        ETERNIA_BRIDGE_TOKEN=
        ETERNIA_TEBEX_WEBHOOK_SECRET=

        # Playtests. ETERNIA_ALPHA=true remembers everyone who joins as an alpha tester (they keep the Alpha Tester
        # title after the beta wipe). The starting amounts are given once to each player the first time they join.
        ETERNIA_ALPHA=false
        ETERNIA_STARTING_CROWNS=0
        ETERNIA_STARTING_COINS=0

        # Beta creators receive this many EXTRA play Crowns on login. Use off at launch.
        # Modes: off, once, weekly. Weekly begins on Monday at 00:00 UTC; missed weeks do not accumulate.
        # Approved players only: comma separated Hytale account UUIDs.
        ETERNIA_BETA_CREATORS=
        ETERNIA_BETA_CREATOR_ALLOWANCE=off
        ETERNIA_BETA_CREATOR_BONUS=0

        # The map on the teleporter screen. Players download a picture of each adventure world as they enter it.
        # Use off to leave the map out. The rest of the screen works the same.
        ETERNIA_TELEPORTER_MAP=on

        # Discord bot. Leave blank for no bot. The token is a password: never share it.
        ETERNIA_DISCORD_BOT_TOKEN=
        # ID of a voice channel the bot renames to show how many players are online.
        ETERNIA_DISCORD_PLAYERS_CHANNEL=
        # Fewest minutes between two renames, 5 or more. Discord allows about two in ten minutes, and below 10
        # there may be none left to show that the server is offline.
        ETERNIA_DISCORD_PLAYERS_MINUTES=10
        # ID of a text channel for a post about each Crown Store and website purchase.
        ETERNIA_DISCORD_PURCHASES_CHANNEL=
        # Use on to name the buyer in those posts. Otherwise they say "A player".
        ETERNIA_DISCORD_PURCHASES_NAMES=off
        """;

    private ServerSettings() {}

    public static Map<String,String> load(Path dataDirectory, Map<String,String> environment) {
        Path path = dataDirectory.resolve(FILE_NAME);
        try {
            Files.createDirectories(dataDirectory);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    if (Files.getFileStore(dataDirectory).supportsFileAttributeView("posix"))
                        Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    else Files.createFile(path);
                    Files.writeString(path, TEMPLATE, StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException ignored) {
                    // A concurrently created operator file must never be overwritten.
                }
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 65536)
                throw new IllegalArgumentException(FILE_NAME + " must be a regular file smaller than 64 KiB");
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(path)) {
                properties.load(reader);
            } catch (IllegalArgumentException invalid) {
                // Properties parser errors can include input. Never copy secret values to logs.
                throw new IllegalArgumentException("Could not read " + FILE_NAME + "; check its properties format");
            }
            var merged = new HashMap<String,String>(environment);
            for (String key : properties.stringPropertyNames()) {
                if (!KEYS.contains(key)) throw new IllegalArgumentException("Unrecognized setting in " + FILE_NAME + "; use the names in the generated template");
                String value = properties.getProperty(key);
                if (!value.isBlank()) merged.put(key, value);
            }
            for (String key : KEYS) {
                String value = environment.get(key);
                if (value != null && !value.isBlank()) merged.put(key, value);
                else if (merged.getOrDefault(key, "").isBlank()) merged.remove(key);
            }
            return Map.copyOf(merged);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read server settings at " + path.toAbsolutePath(), failure);
        }
    }

    /** Logs origin only, never a URL, password or token. */
    public static String source(String key, Map<String,String> environment, Map<String,String> settings) {
        if (!environment.getOrDefault(key, "").isBlank()) return "environment";
        return settings.containsKey(key) ? "settings file" : "not set";
    }
}
