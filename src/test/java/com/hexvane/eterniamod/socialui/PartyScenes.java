package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.chat.ChatInviteScenes;
import com.hexvane.eterniamod.party.PartyHudScenes;
import com.hexvane.eterniamod.party.PartyRuntime;
import com.hexvane.eterniamod.ui.JournalChrome;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/**
 * Writes the Party screen, the party HUD and the chat invite line as ui_render test cases with the exact commands the
 * code sends ({@code party.test.json}). Child JVM entry: the engine's command builder needs Hytale's log manager.
 */
public final class PartyScenes {
    static final String PROJECT = "EterniaMod";
    static final String UI = PROJECT + "/src/main/resources/Common/UI/Custom/EterniaMod/";
    static final UUID ME = new UUID(1, 1), MIRA = new UUID(1, 2), TOBBLE = new UUID(1, 3), WREN = new UUID(1, 4), ASH = new UUID(1, 5);

    public static void main(String[] args) throws Exception {
        try {
            write(Path.of(args[0]));
        } catch (Throwable failure) {
            var text = new java.io.StringWriter();
            failure.printStackTrace(new java.io.PrintWriter(text));
            Files.writeString(Path.of(args[1]), text.toString());
            System.exit(1);
        }
        System.exit(0);
    }

    record Scene(String name, String title, String document, UICommandBuilder commands) {}

    static List<Scene> scenes() {
        var out = new ArrayList<Scene>();
        var invites = List.of(new PartyPage.Invite(new UUID(9, 1), "Gibson", 3, Instant.now().plusSeconds(11 * 60)),
            new PartyPage.Invite(new UUID(9, 2), "Ash", 1, Instant.now().plusSeconds(150)));
        out.add(new Scene("party-none", "party screen: no party, two invites waiting", "PartyPage.ui",
            page(new PartyPage.Snapshot(null, List.of(), invites, List.of()), ME, "", "")));
        var members = List.of(new PartyPage.Person(ME, "Gibson", "The Hub"), new PartyPage.Person(MIRA, "Mira", "The Hub"),
            new PartyPage.Person(TOBBLE, "Tobble", "Emberwild"), new PartyPage.Person(WREN, "Wren", null));
        var candidates = List.of(new PartyPage.Candidate(ASH, "Ash", "6 blocks away", true, false, false),
            new PartyPage.Candidate(new UUID(1, 6), "Bramblefoot", "The Hub", true, false, true),
            new PartyPage.Candidate(new UUID(1, 7), "Quill", "21 blocks away", false, true, false),
            new PartyPage.Candidate(new UUID(1, 8), "Sorrel", "40 blocks away", false, false, false));
        out.add(new Scene("party-leader", "party screen: leader with members and players to invite", "PartyPage.ui",
            page(new PartyPage.Snapshot(ME, members, List.of(), candidates), ME, "kick:" + TOBBLE, "Party invitation sent.")));
        out.add(new Scene("party-member", "party screen: member view", "PartyPage.ui",
            page(new PartyPage.Snapshot(MIRA, members, List.of(), List.of()), ME, "", "You joined the party.")));
        out.add(new Scene("party-hud", "party HUD: leader, two hurt members, one away", "PartyHud.ui", PartyHudScenes.hud()));
        out.add(new Scene("chat-invite-dock", "chat dock: invite line with Accept and Decline, and one that ended", "ChatDock.ui", ChatInviteScenes.dock()));
        out.add(new Scene("chat-invite-popup", "chat popup: invite says to open chat", "ChatDockHud.ui", ChatInviteScenes.popup()));
        return out;
    }

    private static UICommandBuilder page(PartyPage.Snapshot s, UUID me, String confirm, String status) {
        var c = new UICommandBuilder();
        var sections = EterniaServicesPage.journalSections();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            JournalChrome.navTab(c, i, EterniaServicesPage.journalTabLabel(section), EterniaServicesPage.journalTabIcon(section), section == EterniaServicesPage.Section.PARTY, false);
        }
        long now = System.currentTimeMillis();
        var world = new UUID(7, 7);
        var health = new HashMap<UUID, PartyRuntime.Health>();
        health.put(ME, new PartyRuntime.Health(88, 100, world, now));
        health.put(MIRA, new PartyRuntime.Health(41, 100, world, now));
        health.put(TOBBLE, new PartyRuntime.Health(19, 100, world, now));
        PartyPage.draw(c, s, me, false, true, confirm, status, health, (selector, route) -> { });
        return c;
    }

    /** Every state of the party page can become every other without its lists jumping back to the top. */
    static void checkChanges() {
        var states = new java.util.LinkedHashMap<String, UICommandBuilder>();
        for (var scene : scenes()) if (scene.document().equals("PartyPage.ui")) {
            var c = new UICommandBuilder();
            c.append("EterniaMod/PartyPage.ui");
            var all = new ArrayList<>(List.of(c.getCommands()));
            all.addAll(List.of(scene.commands().getCommands()));
            states.put(scene.name(), new UICommandBuilder() {
                @Override public com.hypixel.hytale.protocol.packets.interface_.CustomUICommand[] getCommands() { return all.toArray(com.hypixel.hytale.protocol.packets.interface_.CustomUICommand[]::new); }
            });
        }
        var redrawn = com.hexvane.eterniamod.ui.PageChanges.redrawn(states);
        if (states.size() != 3 || !redrawn.isEmpty()) throw new AssertionError("the party lists would scroll back: " + redrawn);
    }

    static void write(Path dir) throws Exception {
        checkChanges();
        Files.createDirectories(dir);
        var scenes = scenes();
        StringBuilder json = new StringBuilder("{\n \"cases\": [\n");
        for (int i = 0; i < scenes.size(); i++) {
            Scene scene = scenes.get(i);
            json.append("  {\n   \"name\": \"").append(scene.title()).append("\",\n   \"steps\": [ {\n    \"tool\": \"ui_render\",\n")
                .append("    \"name\": \"").append(scene.name()).append("\",\n    \"arguments\": {\n")
                .append("     \"root\": \"projects\",\n     \"path\": \"").append(UI).append(scene.document()).append("\",\n")
                .append("     \"crop\": \"page\",\n")
                .append("     \"commands\": ").append(commands(scene.commands())).append("\n    },\n    \"expect\": { \"valid\": true },\n")
                .append("    \"golden\": \"docs/ui/party/").append(scene.name()).append(".png\"\n   } ]\n  }")
                .append(i + 1 < scenes.size() ? ",\n" : "\n");
        }
        json.append(" ]\n}\n");
        Files.writeString(dir.resolve("party.test.json"), json.toString(), StandardCharsets.UTF_8);
    }

    /** The commands as the wire sends them, leaving out a first Append of the document itself (ui_render opens it). */
    static String commands(UICommandBuilder c) {
        StringBuilder out = new StringBuilder("[");
        var all = c.getCommands();
        int written = 0;
        for (int i = 0; i < all.length; i++) {
            var cmd = all[i];
            if (i == 0 && cmd.selector == null && cmd.type.name().equals("Append")) continue;
            out.append(written++ == 0 ? "\n      " : ",\n      ").append("{\"type\": \"").append(cmd.type.name()).append('"');
            if (cmd.selector != null) out.append(", \"selector\": ").append(quote(cmd.selector));
            if (cmd.text != null) out.append(", \"text\": ").append(quote(cmd.text));
            if (cmd.data != null) out.append(", \"data\": ").append(cmd.data);
            out.append('}');
        }
        return out.append("\n     ]").toString();
    }

    private static String quote(String s) { return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"'; }
}
