package com.hexvane.eterniamod.nameplate;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the nameplate pictures in the pack are and how big they are, read from {@code Server/EterniaMod/Nameplates/plates.json}.
 * {@code scripts/nameplates/PlateArt.java} writes both the pictures and this file. Hytale-free so it can be tested.
 */
public record PlateIndex(double nameCap, Map<String, Size> badges, Size sigil, double sigilGap, List<Double> buckets,
                         List<String> patterns, List<String> emblems) {
    public static final String RESOURCE = "Server/EterniaMod/Nameplates/plates.json";
    public static final PlateIndex EMPTY = new PlateIndex(0.087, Map.of(), new Size(0, 0), 0, List.of(), List.of(), List.of());
    private static volatile PlateIndex loaded;

    /** Width and height in blocks. */
    public record Size(double width, double height) {}

    public PlateIndex {
        badges = Map.copyOf(badges);
        buckets = List.copyOf(buckets);
        patterns = List.copyOf(patterns);
        emblems = List.copyOf(emblems);
    }

    /** The shipped index, read once. Empty when missing, so players keep plain names rather than lose them. */
    public static PlateIndex get() {
        var known = loaded;
        if (known != null) return known;
        try (InputStream stream = PlateIndex.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            known = stream == null ? EMPTY : parse(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException unreadable) {
            known = EMPTY;
        }
        loaded = known;
        return known;
    }

    public static PlateIndex parse(Reader json) {
        JsonObject root = JsonParser.parseReader(json).getAsJsonObject();
        var badges = new HashMap<String, Size>();
        for (var entry : root.getAsJsonObject("Badges").entrySet()) {
            var size = entry.getValue().getAsJsonObject();
            badges.put(entry.getKey(), new Size(size.get("Width").getAsDouble(), size.get("Height").getAsDouble()));
        }
        var sigil = root.getAsJsonObject("Sigil");
        var buckets = new ArrayList<Double>();
        root.getAsJsonArray("Buckets").forEach(b -> buckets.add(b.getAsDouble()));
        var patterns = new ArrayList<String>();
        root.getAsJsonArray("Patterns").forEach(p -> patterns.add(p.getAsString()));
        var emblems = new ArrayList<String>();
        root.getAsJsonArray("Emblems").forEach(e -> emblems.add(e.getAsString()));
        return new PlateIndex(root.get("NameCap").getAsDouble(), badges,
            new Size(sigil.get("Width").getAsDouble(), sigil.get("Height").getAsDouble()), sigil.get("Gap").getAsDouble(),
            buckets, patterns, emblems);
    }

    /** The bucket drawn for the half width nearest this one, or -1 when there are no sigil pictures. */
    public int bucket(double halfWidth) {
        int best = -1;
        for (int i = 0; i < buckets.size(); i++)
            if (best < 0 || Math.abs(buckets.get(i) - halfWidth) < Math.abs(buckets.get(best) - halfWidth)) best = i;
        return best;
    }
}
