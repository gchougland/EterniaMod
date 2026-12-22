package com.hexvane.eterniamod.chat;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.collections.CollectionRuntime;
import com.hexvane.eterniamod.collections.TitleColors;
import com.hexvane.eterniamod.domain.CreatorProfiles;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.ranks.Rank;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;

/**
 * How chat lines look: {@code [Party] [Rank]Name: message}. The tag carries the channel colour; the name carries it too
 * on every channel except Server, so private lines stand out in a busy chat box.
 */
public final class ChatFormat {
    /** Muted Citadel text for feedback lines (switch confirmations, hints). */
    public static final String NOTE_COLOR = "#b5c3b8";
    /** Citadel warning colour for "nobody heard that". */
    public static final String WARN_COLOR = "#e69085";

    static final String LIVE_COLOR = "#ff5a5a";

    private ChatFormat() {}

    public static Message tag(ChatChannel channel) {
        return Message.translation(channel.langKey("tag")).color(channel.color());
    }

    /** The channel's name, coloured, for use inside feedback sentences. */
    public static Message channelName(ChatChannel channel) {
        return Message.translation(channel.langKey("name")).color(channel.color()).bold(true);
    }

    /**
     * One chat line. {@code name} comes from {@link #speaker}, which adds the rank. A titled
     * speaker's name takes their title's colour ({@code nameColor}) on every channel; otherwise the channel colour.
     */
    public static Message line(ChatChannel channel, Message name, String nameColor, String text) {
        if (nameColor != null) name = name.color(nameColor);
        else if (channel != ChatChannel.SERVER) name = name.color(channel.color());
        return Message.join(tag(channel), Message.raw(" "), name, Message.raw(": "), Message.raw(text));
    }

    /** {@code [Rank]Name [LIVE]} as plain chat text, for when the dock is not running. */
    static Message speaker(ChatLine line) {
        Message name = Message.raw(line.speaker());
        var marks = line.marks();
        if (marks == null) return name;
        if (marks.rank() != null) name = Message.join(rankTag(marks), name);
        return marks.live() ? Message.join(name, Message.raw(" "), liveTag()) : name;
    }

    static Message rankTag(ChatLine.Marks marks) {
        Message tag = Message.raw("[" + marks.rank() + "]").bold(true);
        return marks.rankColor() == null ? tag : tag.color(marks.rankColor());
    }

    static Message liveTag() { return Message.raw("[LIVE]").bold(true).color(LIVE_COLOR); }

    /** One chat line from an online player, dressed with their rank and creator marks. May read storage: worker threads only. */
    static ChatLine from(EterniaServices services, PlayerRef sender, ChatChannel channel, String text) {
        var look = look(sender);
        var creators = services.creators();
        String platform = null;
        // A picture is never worth losing a message over.
        try { platform = creators.platform(sender.getUuid()).map(CreatorProfiles.Platform::id).orElse(null); }
        catch (RuntimeException unavailable) { /* shown again on the next message */ }
        return ChatLine.chat(channel, inline(sender.getUsername()), look == null ? null : nameColor(look.colour(), look.rank()),
            marks(look == null ? null : look.rank(), platform, creators.live(sender.getUuid())), text);
    }

    /** A worn title colours the name; without one the rank does. */
    static String nameColor(String titleColor, String rankId) { return titleColor != null ? titleColor : rankColor(rankId); }

    static ChatLine.Marks marks(String rankId, String platform, boolean live) {
        var rank = Rank.find(rankId).orElse(null);
        return new ChatLine.Marks(rank == null ? null : rank.displayName(), rankColor(rankId), platform, live);
    }

    private static String rankColor(String rankId) { return Rank.find(rankId).map(rank -> TitleColors.get().of(rank.titleId())).orElse(null); }

    private static CollectionRuntime.TitleLook look(PlayerRef player) {
        var plugin = EterniaModPlugin.get();
        var collections = plugin == null ? null : plugin.getCollectionRuntime();
        return collections == null ? null : collections.look(player.getUuid());
    }

    /** A feedback line for the player. */
    public static Message note(Message body) { return body.color(NOTE_COLOR); }
    public static Message warn(Message body) { return body.color(WARN_COLOR); }

    static String inline(String text) { return text == null ? "" : text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " "); }
}
