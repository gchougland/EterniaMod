package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.HashSet;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatDockSelectorsTest {
    @Test void fifthChatRowWritesRichTextOnlyToLabelsItCreated(@TempDir Path temp) throws Exception {
        String cp = String.join(java.io.File.pathSeparator, location(getClass()), location(ChatLines.class),
            location(UICommandBuilder.class));
        String exe = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var log = temp.resolve("selectors.log");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",exe).toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager",
            "-cp",cp,Probe.class.getName()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(30,TimeUnit.SECONDS));
            assertEquals(0,child.exitValue(),Files.readString(log));
        } finally { if (child.isAlive()) child.destroyForcibly(); }
    }

    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    public static final class Probe {
        public static void main(String[] args) {
            try { verify(); }
            catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
            System.exit(0);
        }

        private static void verify() {
            verifyHistoryRollover();
            for (boolean hud : new boolean[]{false,true}) {
                var commands = new UICommandBuilder();
                ChatLines.append(commands,hud ? "#ChatHud" : "#DockLog",4,
                    ChatLine.chat(ChatChannel.SERVER,"Tester",null,new ChatLine.Marks("Admin","#ff5555","twitch",true),"one :heart: two"),hud);
                if (commands.getCommands().length == 0 || java.util.Arrays.stream(commands.getCommands()).noneMatch(c -> c.data != null && c.data.contains("Creator_twitch")))
                    throw new AssertionError("No creator picture");
                var labels = new HashSet<String>();
                int writes = 0;
                for (var command : commands.getCommands()) {
                    if ("AppendInline".equals(command.type.name()) && command.text.startsWith("Label ")) {
                        String id = command.text.split(" ",3)[1];
                        labels.add(command.selector + " " + id + ".TextSpans");
                    }
                    if (command.selector != null && command.selector.endsWith(".TextSpans")) {
                        if (command.selector.contains("[") || !labels.contains(command.selector)) throw new AssertionError(command.selector);
                        writes++;
                    }
                }
                if (writes != 4) throw new AssertionError("Expected four text labels, got " + writes);
            }
        }

        private static void verifyHistoryRollover() {
            var message = ChatLine.chat(ChatChannel.SERVER, "Tester", null, null, "Hello :heart:");
            var invitation = ChatLine.invite(new ChatLine.GuildInvite("invite", "Tester", "Guild", Long.MAX_VALUE));
            var batch = java.util.List.of(message, invitation, ChatLine.system(com.hypixel.hytale.server.core.Message.raw("Welcome")));
            var live = new java.util.LinkedHashSet<String>();
            var initial = new UICommandBuilder();
            ChatDockPage.commands(initial, ChatChannel.SERVER, false, "", java.util.Collections.nCopies(ChatDock.HISTORY, message));
            replayRows(initial, live);
            for (int offset = 0; offset < 2 * ChatDock.HISTORY; offset += batch.size()) {
                var delta = new UICommandBuilder();
                var events = new com.hypixel.hytale.server.core.ui.builder.UIEventBuilder();
                int first = ChatDock.HISTORY + offset;
                ChatDockPage.appendIncoming(delta, events, first, batch, java.util.Set.of(), 0, ChatPreferences.Size.MEDIUM);
                replayRows(delta, live);
                var expected = java.util.stream.IntStream.range(offset + batch.size(), first + batch.size())
                    .mapToObj(i -> ChatLines.row(false, i)).toList();
                if (!java.util.List.copyOf(live).equals(expected)) throw new AssertionError("Incorrect history after row " + first);
                var bindings = events.getEvents();
                if (bindings.length != 1 || !(ChatLines.row(false, first + 1) + " #InviteYes").equals(bindings[0].selector))
                    throw new AssertionError("Incorrect invite binding after row " + first);
            }
        }

        private static void replayRows(UICommandBuilder commands, java.util.Set<String> live) {
            for (var command : commands.getCommands()) {
                if ("#DockLog".equals(command.selector) && "AppendInline".equals(command.type.name())) {
                    if (!live.add(command.text.split(" ", 3)[1])) throw new AssertionError("Duplicate chat row");
                } else if (command.selector != null && command.selector.startsWith("#DockRow")) {
                    String row = command.selector.split(" ", 2)[0];
                    if (!live.contains(row)) throw new AssertionError("Missing row for " + command.selector);
                    if ("Remove".equals(command.type.name())) live.remove(row);
                }
            }
        }
    }
}
