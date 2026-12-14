package com.hexvane.eterniamod.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A translation key with no line in the English language files reaches the player as the raw key, like
 * "eternia_hexplots.plots.claim.restoreFailed". This finds the keys the code names and checks each one exists.
 */
class LangKeysTest {
    private static final Path LANG = Path.of("src/main/resources/Server/Languages/en-US");
    private static final Path JAVA = Path.of("src/main/java");

    private static Set<String> keys() throws IOException {
        Set<String> keys = new TreeSet<>();
        try (Stream<Path> files = Files.list(LANG)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".lang")).toList()) {
                String ns = file.getFileName().toString().replace(".lang", "");
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    line = line.strip();
                    if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) continue;
                    keys.add(ns + "." + line.substring(0, line.indexOf('=')).strip());
                }
            }
        }
        return keys;
    }

    @Test
    void everyKeyTheCodeNamesHasEnglishText() throws IOException {
        Set<String> keys = keys();
        String namespaces = keys.stream().map(k -> Pattern.quote(k.substring(0, k.indexOf('.'))))
            .distinct().collect(Collectors.joining("|"));
        Pattern literal = Pattern.compile("\"((?:" + namespaces + ")\\.[A-Za-z0-9_.\\-]*[A-Za-z0-9])\"");
        Pattern constant = Pattern.compile("\\bString\\s+([A-Za-z_]\\w*)\\s*=\\s*\"((?:" + namespaces + ")[A-Za-z0-9_.\\-]*)\"\\s*;");
        Pattern joined = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\+\\s*\"([A-Za-z0-9_.\\-]*[A-Za-z0-9])\"");
        Pattern plots = Pattern.compile("(?<![\\w])plots\\(\\s*\"([^\"]+)\"");
        Map<String, Set<String>> missing = new TreeMap<>();
        try (Stream<Path> files = Files.walk(JAVA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String src = Files.readString(file, StandardCharsets.UTF_8);
                String name = file.getFileName().toString();
                Map<String, String> constants = new HashMap<>();
                var c = constant.matcher(src);
                while (c.find()) constants.put(c.group(1), c.group(2));
                var m = literal.matcher(src);
                while (m.find()) check(keys, m.group(1), name, missing);
                var j = joined.matcher(src);
                while (j.find()) if (constants.containsKey(j.group(1))) check(keys, constants.get(j.group(1)) + j.group(2), name, missing);
                if (src.contains("HexPlotText")) {
                    var p = plots.matcher(src);
                    while (p.find()) check(keys, "eternia_hexplots.plots." + p.group(1), name, missing);
                }
            }
        }
        for (HexClaimRules.Reason reason : HexClaimRules.Reason.values()) check(keys, reason.langKey(), "HexClaimRules.Reason", missing);
        assertEquals(Map.of(), missing, "Keys with no English text; players would see the raw key");
    }

    /** A key, or a prefix the code adds more to (a constant like "eterniamod_ui.eterniamod.ui.buildingplacement"). */
    private static void check(Set<String> keys, String key, String where, Map<String, Set<String>> missing) {
        String prefix = key.endsWith(".") ? key : key + ".";
        if (keys.contains(key) || keys.stream().anyMatch(k -> k.startsWith(prefix))) return;
        missing.computeIfAbsent(key, k -> new TreeSet<>()).add(where);
    }
}
