package com.hexvane.eterniamod.stats;

import com.google.gson.Gson;
import org.bson.BsonDocument;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.ToLongFunction;

/** Reads Aetherhaven's published world saves on the stats worker. Only model fields used for scores are decoded. */
final class TownEconomyBoards {
    static final String TREASURY = "town_treasury", GOODS = "town_crafted_goods";
    private static final Gson JSON = new Gson();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm 'UTC'")
        .withZone(ZoneOffset.UTC);
    private record WorldSave(List<Town> towns) {}
    private record Town(UUID townId, String displayName, long treasuryGoldCoinCount, Warehouse warehouse) {}
    private record Warehouse(String outputData) {}
    private record Score(String world, UUID id, String name, long gold, long goods) {}

    static Map<String,List<String>> read(Path worlds, Clock clock) {
        List<Score> rows = new ArrayList<>();
        try (var directories = Files.list(worlds)) {
            for (Path world : directories.filter(Files::isDirectory).toList()) {
                Path file = world.resolve("towns.json");
                if (Files.notExists(file)) continue;
                try (var reader = Files.newBufferedReader(file)) {
                    WorldSave save = JSON.fromJson(reader, WorldSave.class);
                    if (save == null || save.towns() == null) throw new IOException("Missing towns in " + file);
                    var seen = new HashSet<UUID>();
                    for (Town town : save.towns()) {
                        if (town.townId() == null || !seen.add(town.townId())) throw new IOException("Invalid town ID in " + file);
                        String name = town.displayName() == null || town.displayName().isBlank()
                            ? "Town " + town.townId().toString().substring(0, 4) : town.displayName().strip();
                        rows.add(new Score(world.getFileName().toString(), town.townId(), name,
                            town.treasuryGoldCoinCount(), outputUnits(town.warehouse())));
                    }
                }
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        String stamp = "Town saves checked " + STAMP.format(clock.instant());
        return Map.of(TREASURY, rank(rows, Score::gold, stamp), GOODS, rank(rows, Score::goods, stamp));
    }

    private static long outputUnits(Warehouse warehouse) {
        if (warehouse == null || warehouse.outputData() == null || warehouse.outputData().isBlank()) return 0;
        var inventory = BsonDocument.parse(warehouse.outputData());
        long total = 0;
        for (var item : inventory.getDocument("Items", new BsonDocument()).values()) {
            var stack = item.asDocument();
            if (stack.getString("Id").getValue().isEmpty()) continue;
            int quantity = stack.containsKey("Quantity") ? stack.getNumber("Quantity").intValue() : 1;
            total = Math.addExact(total, Math.max(0, quantity));
        }
        return total;
    }

    private static List<String> rank(List<Score> scores, ToLongFunction<Score> value, String stamp) {
        var top = scores.stream().filter(s -> value.applyAsLong(s) > 0)
            .sorted(Comparator.comparingLong(value).reversed().thenComparing(Score::world).thenComparing(s -> s.id().toString()))
            .limit(10).toList();
        List<String> lines = new ArrayList<>();
        int rank = 0;
        long previous = 0;
        for (Score town : top) {
            long score = value.applyAsLong(town);
            if (score != previous) rank = lines.size() + 1;
            lines.add(rank + ".  " + town.name() + " (" + town.world() + ")     " + StatsText.number(score));
            previous = score;
        }
        if (lines.isEmpty()) lines.add("No town scores yet.");
        lines.add(stamp);
        return List.copyOf(lines);
    }
}
