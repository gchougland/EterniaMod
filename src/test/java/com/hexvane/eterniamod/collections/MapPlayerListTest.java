package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.protocol.packets.interface_.AddToServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.ServerPlayerListPlayer;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MapPlayerListTest {
    @Test void eachViewerGetsOnlyVisibleRowsWithTheOriginalIdentityAndStatus() {
        var mira = new ServerPlayerListPlayer(UUID.randomUUID(), "Mira", UUID.randomUUID(), 60, true, 2, null);
        var rowan = new ServerPlayerListPlayer(UUID.randomUUID(), "Rowan", UUID.randomUUID(), 40, false, null, null);
        var original = new AddToServerPlayerList(new ServerPlayerListPlayer[]{mira, rowan});
        var titles = Map.of(mira.uuid, "Founder Mira of Eternia");
        var visible = MapPlayerList.titled(original, titles, rowan.uuid::equals);
        assertEquals(1, visible.players.length);
        var expected = new ServerPlayerListPlayer(mira);
        expected.username = "Founder Mira of Eternia";
        assertEquals(expected, visible.players[0]);
        assertSame(visible, MapPlayerList.titled(visible, titles, rowan.uuid::equals));
        var hidden = MapPlayerList.titled(original, titles, mira.uuid::equals);
        assertArrayEquals(new ServerPlayerListPlayer[]{rowan}, hidden.players);
        assertEquals("Mira", original.players[0].username);
        assertSame(original, MapPlayerList.titled(original, Map.of(), id -> false));
    }
}
