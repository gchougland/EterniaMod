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
            for (boolean hud : new boolean[]{false,true}) {
                var commands = new UICommandBuilder();
                ChatLines.append(commands,hud ? "#ChatHud" : "#DockLog",4,
                    ChatLine.chat(ChatChannel.SERVER,"Tester",null,null,"one :heart: two"),hud);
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
                if (writes != 3) throw new AssertionError("Expected three text labels, got " + writes);
            }
        }
    }
}
