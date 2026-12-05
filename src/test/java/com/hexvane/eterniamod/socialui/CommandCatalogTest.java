package com.hexvane.eterniamod.socialui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import org.junit.jupiter.api.Test;

class CommandCatalogTest {
    @Test void claimSearchFindsTheHousingAndAdventureMapsThePlayerCanUse() {
        var housing = entry("/e claim");
        var personal = entry("/e land map");
        var guild = entry("/e land guild");
        assertEquals(java.util.List.of(housing, personal, guild),
            CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.TRAVEL, "claim"));
        assertEquals(java.util.List.of(housing, personal, guild),
            CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.TRAVEL, "adventure claim"));
        assertEquals(java.util.List.of(personal),
            CommandCatalog.shown(java.util.List.of(personal), CommandCatalog.Group.TRAVEL, "claim adventure"));
    }
    private static CommandCatalog.Entry entry(String typed) {
        return CommandCatalog.ENTRIES.stream().filter(entry -> entry.typed().equals(typed)).findFirst().orElseThrow();
    }

    @Test void commandLinesDropTheSlashAndFillTheName() {
        assertEquals("hub", entry("/hub").line(""));
        assertEquals("tpa Rowan", entry("/tpa NAME").line("Rowan"));
        assertEquals("e party invite Mira", entry("/e party invite NAME").line("Mira"));
        assertTrue(entry("/e stats NAME").needsName());
        assertFalse(entry("/e stats").needsName());
        var whisper = entry("/msg NAME MESSAGE");
        assertTrue(whisper.needsName());
        assertTrue(whisper.needsMessage());
        assertEquals("msg MESSAGE", whisper.line("MESSAGE"));
        assertTrue(CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.TRAVEL, "/whisper").contains(whisper));
        var guild = entry("/e guildchat MESSAGE");
        assertTrue(guild.needsInput());
        assertTrue(guild.needsMessage());
        assertFalse(guild.needsName());
        assertEquals("e guildchat", guild.line(""));
    }

    @Test void namedTeleportAnswersUseTheSamePermissionAsTheirBareCommand() {
        for (String verb : java.util.List.of("tpaccept","tpdeny")) {
            var named = entry("/"+verb+" --player=NAME");
            assertTrue(named.needsName());
            assertEquals(verb+" --player=Mira",named.line("Mira"));
            assertEquals(entry("/"+verb).path(),named.path());
        }
        assertEquals(java.util.List.of("tpask"),entry("/tpask NAME").path());
        assertEquals("tpask Mira",entry("/tpask NAME").line("Mira"));
    }

    @Test void namesMustBeOneSafeWord() {
        assertTrue(CommandCatalog.validName("Rowan_42"));
        assertTrue(CommandCatalog.validName("  Ash "));
        assertFalse(CommandCatalog.validName(""));
        assertFalse(CommandCatalog.validName("Rowan here"));
        assertFalse(CommandCatalog.validName("x;/op me"));
        assertFalse(CommandCatalog.validName(null));
    }

    @Test void partyCommandsExposeAllNineRegisteredActions() {
        var actions = CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.PARTY, "").stream()
            .map(e -> e.path().getLast()).collect(java.util.stream.Collectors.toSet());
        assertEquals(java.util.Set.of("create","invite","accept","decline","list","leave","kick","promote","disband"), actions);
        assertEquals("e party decline Mira", entry("/e party decline NAME").line("Mira"));
    }

    @Test void aGroupShowsOnlyItsOwnCommandsAndSearchCrossesGroups() {
        var travel = CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.TRAVEL, "");
        assertTrue(travel.stream().allMatch(entry -> entry.group() == CommandCatalog.Group.TRAVEL));
        assertEquals(11, travel.size());
        assertTrue(travel.contains(entry("/mount")));
        assertTrue(travel.contains(entry("/home")));
        var party = CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.TRAVEL, "  PARTY ");
        assertTrue(party.stream().anyMatch(entry -> entry.group() == CommandCatalog.Group.PARTY));
        assertTrue(party.stream().anyMatch(entry -> entry.group() == CommandCatalog.Group.CHAT));
        assertTrue(CommandCatalog.shown(CommandCatalog.ENTRIES, CommandCatalog.Group.CHAT, "zzzz").isEmpty());
    }

    @Test void everyEntryIsListedOnceAndEveryGroupHasCommands() {
        assertEquals(CommandCatalog.ENTRIES.size(), new HashSet<>(CommandCatalog.ENTRIES.stream().map(CommandCatalog.Entry::typed).toList()).size());
        for (var group : CommandCatalog.Group.values())
            assertFalse(CommandCatalog.shown(CommandCatalog.ENTRIES, group, "").isEmpty(), group.name());
        for (var entry : CommandCatalog.ENTRIES) assertTrue(entry.typed().startsWith("/"), entry.typed());
    }

    @Test void registeredCommandsAndTheirChatAliasesFindTheSamePermittedEntry() {
        var permitted = java.util.List.of(entry("/e c party"), entry("/e c server"), entry("/home"));
        for (String query : java.util.List.of("/e c p", "/e chat party", "/ETERNIA chat P", "eternia c party"))
            assertEquals(java.util.List.of(entry("/e c party")), CommandCatalog.shown(permitted, CommandCatalog.Group.TRAVEL, query));
        assertTrue(CommandCatalog.shown(permitted, CommandCatalog.Group.TRAVEL, "/e c g").isEmpty());
    }

    @Test void chatStatusUsesTheParentCommandPermission() {
        var status = entry("/e c");
        assertEquals(java.util.List.of("eternia", "chat"), status.path());
        assertEquals("e c", status.line(""));
        assertFalse(status.needsInput());
        for (String alias : java.util.List.of("/eternia chat", "/e c")) {
            assertEquals(java.util.List.of(status), CommandCatalog.shown(java.util.List.of(status), CommandCatalog.Group.TRAVEL, alias));
            assertTrue(CommandCatalog.shown(java.util.List.of(status), CommandCatalog.Group.CHAT, "/e chat help").isEmpty());
        }
    }

    @Test void eachOneTimeMessageUsesTheSamePermissionAsItsChannel() {
        for (var channel : com.hexvane.eterniamod.chat.ChatChannel.values()) {
            String typed = "/e c " + channel.id();
            var message = entry(typed + " MESSAGE");
            assertTrue(message.needsMessage());
            assertFalse(message.needsName());
            assertEquals(entry(typed).path(), message.path());
            assertEquals(typed.substring(1), message.line(""));
        }
    }
}
