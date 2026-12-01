package com.hexvane.eterniamod.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CommandHintsTest {
    @Test void aTrailingSpaceStartsANewWord() {
        assertEquals(List.of(""), CommandHints.words("/"));
        assertEquals(List.of("e"), CommandHints.words("/e"));
        assertEquals(List.of("e", ""), CommandHints.words("/e "));
        assertEquals(List.of("e", "party", "inv"), CommandHints.words("/e party inv"));
        assertEquals(List.of("e", "party", ""), CommandHints.words("/e  party  "));
    }

    @Test void onlyCommandLinesGetHints() {
        assertTrue(CommandHints.commandLine("/"));
        assertTrue(CommandHints.commandLine("/e party"));
        assertFalse(CommandHints.commandLine("hello"));
        assertFalse(CommandHints.commandLine("//not a command"));
        assertFalse(CommandHints.commandLine(null));
        assertFalse(CommandHints.commandLine("/" + "x".repeat(300)));
    }

    @Test void usageNamesWhatTheCommandStillNeeds() {
        assertEquals("/e party invite <player>", CommandHints.usage("/e party invite ", List.of("player"), false));
        assertEquals("/e stats [player]", CommandHints.usage("/e stats ", List.of("player"), true));
        assertEquals("/hub", CommandHints.usage("/hub ", List.of(), false));
    }

    @Test void matchingIgnoresCase() {
        assertTrue(CommandHints.startsWith("Party", "pa"));
        assertTrue(CommandHints.startsWith("party", ""));
        assertFalse(CommandHints.startsWith("party", "x"));
    }
}
