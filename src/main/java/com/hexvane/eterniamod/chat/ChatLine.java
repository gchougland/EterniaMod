package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.Message;
import java.util.UUID;

/**
 * One line in the chat dock. A chat line has a channel, a speaker and typed text; a system line (feedback, hints,
 * anything the server would have printed in the game's chat) carries a ready message instead; an invite line carries a
 * party invitation that the dock draws with Accept and Decline buttons.
 */
public record ChatLine(ChatChannel channel, String speaker, String speakerColor, String rank, String text, Message system, long at, PartyInvite invite) {
    /** A party invitation from {@code inviter} to join {@code party}, open until {@code expiresAt} (epoch millis). */
    public record PartyInvite(UUID party, String inviter, long expiresAt) {
        /** This invite and no other, so a later invite from the same party gets working buttons again. */
        public String key() { return party + "@" + expiresAt; }

        /** Whether the buttons still work: not past its time and not answered from this dock. */
        public boolean open(long now, java.util.Set<String> answered) { return now < expiresAt && !answered.contains(key()); }
    }

    public ChatLine(ChatChannel channel, String speaker, String speakerColor, String rank, String text, Message system, long at) {
        this(channel, speaker, speakerColor, rank, text, system, at, null);
    }

    /** {@code speakerColor} is the colour of the speaker's title, or null to use the channel colour. */
    public static ChatLine chat(ChatChannel channel, String speaker, String speakerColor, String rank, String text) {
        return new ChatLine(channel, speaker, speakerColor, rank, text, null, System.currentTimeMillis());
    }

    public static ChatLine system(Message message) {
        return new ChatLine(null, null, null, null, null, message, System.currentTimeMillis());
    }

    public static ChatLine invite(PartyInvite invite) {
        return new ChatLine(null, null, null, null, null, null, System.currentTimeMillis(), invite);
    }

    public boolean isSystem() { return system != null; }

    public boolean isInvite() { return invite != null; }
}
