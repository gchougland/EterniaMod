package com.hexvane.eterniamod.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatPreferencesTest {
    final UUID player = UUID.randomUUID();

    @Test void displayChoicesSurviveChannelChangesAndReload() {
        var store=new InMemoryStore();
        var prefs=new ChatPreferences(store);
        assertEquals(ChatPreferences.Display.DEFAULT,prefs.display(player));
        prefs.select(player,ChatChannel.PARTY);
        assertEquals(ChatPreferences.Size.LARGE,prefs.cycleDisplay(player,true).size());
        prefs.cycleDisplay(player,false);
        assertEquals(ChatPreferences.Fade.ALWAYS,prefs.cycleDisplay(player,false).fade());
        prefs.select(player,ChatChannel.NEARBY);
        var reopened=new ChatPreferences(store);
        assertEquals(new ChatPreferences.Display(ChatPreferences.Size.LARGE,ChatPreferences.Fade.ALWAYS),reopened.display(player));
        assertEquals(ChatChannel.NEARBY,reopened.current(player));
        assertEquals(ChatPreferences.Display.DEFAULT,reopened.display(UUID.randomUUID()));
    }

    @Test void alwaysOnKeepsOnlyTheFiveNewestLinesRegardlessOfAge() {
        var lines=new java.util.ArrayList<ChatLine>();
        for(int i=0;i<8;i++) lines.add(new ChatLine(ChatChannel.SERVER,"A",null,null,"line"+i,null,i));
        assertEquals(lines.subList(3,8),ChatDock.recent(lines,90_000,ChatPreferences.Fade.ALWAYS));
        assertTrue(ChatDock.recent(lines,90_000,ChatPreferences.Fade.LONG).isEmpty());
    }

    @Test void newPlayersStartOnTheDefault() {
        var preferences = new ChatPreferences(new InMemoryStore());
        assertEquals(ChatChannel.SERVER, preferences.current(player));
        preferences.setDefaultChannel(ChatChannel.WORLD);
        assertEquals(ChatChannel.WORLD, preferences.current(player));
    }

    @Test void theChoiceSurvivesLeavingAndARestart(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("store.json");
        try (var store = new LocalFileStore(file)) {
            var services = new EterniaServices(store);
            assertEquals(ChatChannel.SERVER, services.chatPreferences().select(player, ChatChannel.PARTY));
            services.chatPreferences().forget(player); // logged out
            assertEquals(ChatChannel.PARTY, services.chatPreferences().current(player));
            services.chatPreferences().select(player, ChatChannel.NEARBY);
        }
        try (var store = new LocalFileStore(file)) {
            assertEquals(ChatChannel.NEARBY, new EterniaServices(store).chatPreferences().current(player));
        }
    }

    @Test void choicesArePerPlayer() {
        var preferences = new ChatPreferences(new InMemoryStore());
        UUID other = UUID.randomUUID();
        preferences.select(player, ChatChannel.GUILD);
        assertEquals(ChatChannel.GUILD, preferences.current(player));
        assertEquals(ChatChannel.SERVER, preferences.current(other));
    }

    @Test void anUnknownSavedValueFallsBackToTheDefault() {
        var store = new InMemoryStore();
        store.transaction(tx -> tx.save(ChatPreferences.NAMESPACE, player.toString(), 0, Map.of("channel", "shout")));
        assertEquals(ChatChannel.SERVER, new ChatPreferences(store).current(player));
    }

    @Test void channelNamesAndShortFormsParse() {
        assertEquals(ChatChannel.PARTY, ChatChannel.parse("p").orElseThrow());
        assertEquals(ChatChannel.PARTY, ChatChannel.parse(" Party ").orElseThrow());
        assertEquals(ChatChannel.SERVER, ChatChannel.parse("global").orElseThrow());
        assertEquals(ChatChannel.NEARBY, ChatChannel.parse("local").orElseThrow());
        assertEquals(ChatChannel.GUILD, ChatChannel.parse("g").orElseThrow());
        assertTrue(ChatChannel.parse("shout").isEmpty());
        assertTrue(ChatChannel.parse(null).isEmpty());
    }

    @Test void aliasesNeverCollide() {
        var seen = new java.util.HashSet<String>();
        for (ChatChannel channel : ChatChannel.values()) {
            assertTrue(seen.add(channel.id()), channel.id());
            for (String alias : channel.aliases()) assertTrue(seen.add(alias), alias);
        }
    }
}
