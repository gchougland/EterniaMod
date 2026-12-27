package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.chat.ChatLine;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PartyScenesTest {
    /** Writes build/party-scenes/party.test.json with the real commands. Child JVM, as ClaimMapTest. */
    @Test void sceneCommands(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        String cp = String.join(java.io.File.pathSeparator, "src/main/resources",
            java.nio.file.Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(PartyPage.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(UICommandBuilder.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            java.nio.file.Path.of(com.google.gson.JsonParser.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        var out = java.nio.file.Path.of("build", "party-scenes");
        var log = temp.resolve("scenes.log");
        var failure = temp.resolve("failure.txt");
        String exe = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var process = new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"), "bin", exe).toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager", "-Djava.awt.headless=true",
            "-cp", cp, PartyScenes.class.getName(), out.toString(), failure.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS), "party scenes timed out");
            assertEquals(0, process.exitValue(), java.nio.file.Files.exists(failure) ? java.nio.file.Files.readString(failure) : java.nio.file.Files.readString(log));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        assertTrue(java.nio.file.Files.exists(out.resolve("party.test.json")));
    }

    @Test void inviteButtonsStopWhenExpiredOrAnswered() {
        UUID party = UUID.randomUUID();
        var invite = new ChatLine.PartyInvite(party, "Gibson", 10_000);
        assertTrue(invite.open(9_999, Set.of()));
        assertFalse(invite.open(10_000, Set.of()));
        assertFalse(invite.open(5_000, Set.of(invite.key())));
        assertTrue(invite.open(5_000, Set.of(UUID.randomUUID() + "@10000")));
        // A new invite from the same party, after the first was answered, works again.
        var again = new ChatLine.PartyInvite(party, "Gibson", 20_000);
        assertTrue(again.open(12_000, Set.of(invite.key())));
    }
}
