package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The chat dock and its popup with a party invite line, as the real code draws them. */
public final class ChatInviteScenes {
    private ChatInviteScenes() {}

    private static List<ChatLine> lines(long now) {
        return List.of(
            ChatLine.chat(ChatChannel.SERVER, "Mira", null, null, "anyone up for the caves tonight?"),
            ChatLine.invite(new ChatLine.PartyInvite(UUID.randomUUID(), "Tobble", now - 1_000)),
            ChatLine.system(Message.raw("You left the party.")),
            ChatLine.chat(ChatChannel.SERVER, "Gibson", null, null, "come with us :smile:"),
            ChatLine.invite(new ChatLine.PartyInvite(UUID.randomUUID(), "Gibson", now + 15 * 60_000)));
    }

    /** The open dock: an old invite that ended and a fresh one with Accept and Decline. */
    public static UICommandBuilder dock() {
        long now = System.currentTimeMillis();
        var c = new UICommandBuilder();
        ChatDockPage.commands(c, ChatChannel.SERVER, false, "", lines(now), Set.of(), now);
        return c;
    }

    /** The popup while the dock is closed: the invite says to open chat. */
    public static UICommandBuilder popup() {
        var all = lines(System.currentTimeMillis());
        return ChatDockHud.commands(List.of(all.get(3), all.get(4)));
    }
}
