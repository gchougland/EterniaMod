package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.protocol.packets.interface_.AddToServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.ServerPlayerListPlayer;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

final class MapPlayerList {
    private MapPlayerList() {}

    /** Native roster packets may be shared between viewers. Only copy rows whose label changes. */
    static AddToServerPlayerList titled(AddToServerPlayerList packet, Map<UUID, String> names, Predicate<UUID> hidden) {
        if (packet.players == null) return packet;
        var rows = new ArrayList<ServerPlayerListPlayer>(packet.players.length);
        boolean changed = false;
        for (var row : packet.players) {
            if (hidden.test(row.uuid)) {
                changed = true;
                continue;
            }
            String name = names.get(row.uuid);
            if (name != null && !name.equals(row.username)) {
                row = new ServerPlayerListPlayer(row);
                row.username = name;
                changed = true;
            }
            rows.add(row);
        }
        return changed ? new AddToServerPlayerList(rows.toArray(ServerPlayerListPlayer[]::new)) : packet;
    }
}
