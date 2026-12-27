package com.hexvane.eterniamod.socialui;

import static com.hexvane.eterniamod.socialui.SeasonPassFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pass page's commands for a pass of 100 levels. The command builder needs Hytale's log manager, so the checks run
 * in a child JVM like GatehouseDeskTest. It also writes the commands for ui_render to build/season-ui/.
 */
class SeasonHallPageTest {
    @Test void passPageInEveryState(@TempDir Path temp) throws Exception {
        String cp = String.join(java.io.File.pathSeparator,
            Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            Path.of(SeasonHall.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            Path.of("src/main/resources").toAbsolutePath().toString(),
            Path.of(UICommandBuilder.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        Path log = temp.resolve("page.log"), failure = temp.resolve("failure.txt");
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager",
            "-cp", cp, Probe.class.getName(), failure.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Season page test timed out");
            assertEquals(0, process.exitValue(), Files.exists(failure) ? Files.readString(failure) : Files.readString(log));
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    public static final class Probe {
        public static void main(String[] args) {
            try {
                var states = new LinkedHashMap<String, UICommandBuilder>();
                states.put("level0", page(screen(0, false, Set.of(), List.of()), false));
                states.put("level47-free", page(screen(47 * 700 + 350, false, claimed(30, false), List.of()), false));
                states.put("level47-paid", page(screen(47 * 700 + 350, true, claimed(40, true), List.of()), true));
                states.put("level100-free-done", page(screen(70000, false, claimed(100, false), List.of()), false));
                states.put("level100-paid", page(screen(70000, true, claimed(60, true), List.of()), true));
                states.put("level100-all-done", page(screen(70000, true, claimed(100, true), List.of()), true));
                states.put("ways", page(screen(47 * 700 + 350, false, claimed(40, false), daily(30, 500, 1000, 12, 95, 2, 6200, 0, 1, 0, 41)), false));
                for (var state : states.entrySet()) write(state.getKey(), state.getValue());
                var redrawn = com.hexvane.eterniamod.ui.PageChanges.redrawn(states);
                check(redrawn.isEmpty(), "claiming a reward would scroll the track back: " + redrawn);

                var start = texts(states.get("level0"));
                check("Aqua Lamp".equals(start.get("#SpotName.Text")), "the free reward comes first " + start.get("#SpotName.Text"));
                check("10 levels to go.".equals(start.get("#SpotDetail.Text")), start.get("#SpotDetail.Text"));
                var free = texts(states.get("level100-free-done"));
                check("Every free reward claimed".equals(free.get("#SpotName.Text")), free.get("#SpotName.Text"));
                check("The premium pass unlocks 10 more rewards.".equals(free.get("#SpotDetail.Text")), free.get("#SpotDetail.Text"));
                check("Every reward claimed".equals(texts(states.get("level100-all-done")).get("#SpotName.Text")), "all claimed");
                var ways = texts(states.get("ways"));
                check("10 crops: 4 XP".equals(ways.get("#XpLeft[1] #XplGives.Text")), "crops " + ways.get("#XpLeft[1] #XplGives.Text"));
                check("120 of 400 XP today".equals(ways.get("#XpLeft[0] #XplToday.Text")), "enemies " + ways.get("#XpLeft[0] #XplToday.Text"));
                check("No daily limit".equals(ways.get("#XpRight[2] #XplNote.Text")), "creatures");
                check("false".equals(ways.get("#PassRewards.Visible")), "the track is hidden while the XP list shows");
                check("false".equals(start.get("#PassEarn.Visible")), "no XP list without rates");

                var ids = new HashSet<String>();
                for (String doc : List.of("ServicesPage", "Wallet", "ServicesSeason", "SeasonBanner", "SeasonTile", "SeasonQuestLine", "SeasonXpLine", "SideTab", "SideTabSelected", "JournalTab", "JournalTabActive")) {
                    var m = Pattern.compile("#([A-Za-z0-9]+)").matcher(Files.readString(Path.of("src/main/resources/Common/UI/Custom/EterniaMod", doc + ".ui")));
                    while (m.find()) ids.add(m.group(1));
                }
                for (var page : states.values()) for (var command : page.getCommands()) {
                    if (command.selector == null) continue;
                    var m = Pattern.compile("#([A-Za-z0-9]+)").matcher(command.selector);
                    while (m.find()) check(ids.contains(m.group(1)), "missing #" + m.group(1) + " in " + command.selector);
                }
            } catch (Throwable failure) {
                var text = new java.io.StringWriter(); failure.printStackTrace(new java.io.PrintWriter(text));
                try { Files.writeString(Path.of(args[0]), text.toString()); } catch (Exception ignored) {}
                System.exit(1);
            }
        }

        private static Map<String, String> texts(UICommandBuilder c) {
            var set = new HashMap<String, String>();
            for (var command : c.getCommands()) if (command.type.name().equals("Set")) {
                var value = com.google.gson.JsonParser.parseString(command.data).getAsJsonObject().get("0");
                if (value != null) set.put(command.selector, value.isJsonPrimitive() ? value.getAsString() : value.toString());
            }
            return set;
        }
        private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    }
}
