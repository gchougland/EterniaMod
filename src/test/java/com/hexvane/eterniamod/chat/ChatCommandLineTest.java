package com.hexvane.eterniamod.chat;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ChatCommandLineTest {
    @Test void aSlashLineIsACommand() {
        assertEquals("e housing", ChatCommandLine.command("/e housing"));
        assertEquals("tpa Rowan", ChatCommandLine.command("  /tpa Rowan  "));
        assertEquals("hub", ChatCommandLine.command("/ hub"));
    }

    @Test void everythingElseIsChat() {
        assertNull(ChatCommandLine.command("hello /e housing"));
        assertNull(ChatCommandLine.command("/"));
        assertNull(ChatCommandLine.command("// not a command, just slashes"));
        assertNull(ChatCommandLine.command("@party on my way"));
        assertNull(ChatCommandLine.command(null));
    }
}
