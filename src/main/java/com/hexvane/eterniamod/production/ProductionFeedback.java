package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hypixel.hytale.protocol.packets.interface_.Notification;
import com.hypixel.hytale.protocol.packets.interface_.NotificationStyle;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.UUID;

/** Notices that reach a station's owner wherever they are. Any thread. */
final class ProductionFeedback {
    private ProductionFeedback() {}

    /** Once per fill: tells the owner, in whichever world they are, that the stockpile is waiting. */
    static void full(ProductionRuntime runtime, Station s) {
        if (s.toldFull) return;
        s.toldFull = true;
        PlayerRef owner = owner(s);
        if (owner == null) return;
        toast(owner, "eternia:production:full:" + s.row.id, "Your " + runtime.profession(s).station() + " is full", "Come home to collect it.");
        ProductionActions.sound(owner, "SFX_Discovery_Z1_Short");
    }

    /** Once when an owner comes back: what their stations made while they were away. */
    static void away(String ownerKey, ProductionRuntime.Away away) {
        PlayerRef owner = player(ownerKey);
        if (owner == null) return;
        String made = ProductionMath.format(away.made);
        String title, text;
        if (away.stations == 1) {
            title = "Your " + away.station + " kept working while you were away";
            text = "It made " + made + " " + away.unit + "." + levels(away) + (away.full > 0 ? " Its bonus bucket is full, so come home to collect it." : "");
        } else {
            title = "Your stations kept working while you were away";
            text = "They made " + made + " goods." + levels(away) + (away.full == away.stations ? " Their bonus buckets are all full, so come home to collect."
                : away.full > 0 ? " " + away.full + " of them are full." : "");
        }
        toast(owner, "eternia:production:away", title, text);
    }

    /** A station reached the season goal: the title is theirs. */
    static void seasonGoal(UUID player, int level) {
        PlayerRef owner = player("PLAYER:" + player);
        if (owner == null) return;
        toast(owner, "eternia:production:goal", "Season goal reached!", "A station reached level " + level + ". You earned the Tireless title.");
        ProductionActions.sound(owner, "SFX_Discovery_Z1_Medium");
    }

    /** Players who spied on this owner's stations since they were last told. */
    static void spied(PlayerRef owner, java.util.List<String> visitors) {
        String who = visitors.size() == 1 ? visitors.get(0)
            : visitors.size() == 2 ? visitors.get(0) + " and " + visitors.get(1)
            : visitors.get(visitors.size() - 1) + " and " + (visitors.size() - 1) + " others";
        toast(owner, "eternia:production:spied", who + " spied on your stations",
            "Spy on theirs to boost your own.");
    }

    private static String levels(ProductionRuntime.Away away) {
        return away.levels <= 0 ? "" : away.levels == 1 ? " One new level finished building." : " " + away.levels + " new levels finished building.";
    }

    static void lookKept(ProductionRuntime runtime, Station s, String reason) {
        PlayerRef owner = owner(s);
        if (owner != null) toast(owner, "eternia:production:look:" + s.row.id, "Your " + runtime.profession(s).station() + " could not be rebuilt yet",
            reason == null || reason.isBlank() ? "Move what stands on it, then upgrade once more." : reason);
    }

    static PlayerRef owner(Station s) { return player(s.row.owner); }

    private static PlayerRef player(String ownerKey) {
        Universe universe = Universe.get();
        if (universe == null || ownerKey == null || !ownerKey.startsWith("PLAYER:")) return null;
        try {
            PlayerRef player = universe.getPlayer(UUID.fromString(ownerKey.substring(7)));
            return player == null || player.getWorldUuid() == null ? null : player;
        } catch (IllegalArgumentException bad) { return null; }
    }

    static void toast(PlayerRef player, String tag, String title, String text) {
        var packet = new Notification();
        packet.style = NotificationStyle.Success;
        packet.tag = tag;
        packet.icon = "UI/Custom/EterniaMod/Icons/coins.png";
        packet.message = Message.raw(title).getFormattedMessage();
        packet.secondaryMessage = Message.raw(text).getFormattedMessage();
        player.getPacketHandler().writeNoCache(packet);
    }
}
