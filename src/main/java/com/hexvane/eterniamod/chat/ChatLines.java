package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;

/** Draws chat lines into the dock's log and the popup HUD: channel mark, [Rank]Name, creator picture, [LIVE], then text and emotes. */
final class ChatLines {
    static final String ART = "EterniaMod/Chat/";
    private static final String SERVER_NAME_COLOR = "#f0e8d5";

    private ChatLines() {}

    /** Appends {@code line} as child {@code index} of {@code container}. {@code hud} picks the popup look. */
    static void append(UICommandBuilder c, String container, int index, ChatLine line, boolean hud) {
        append(c, container, index, line, hud, true,ChatPreferences.Size.MEDIUM);
    }

    /** As above; {@code open} says whether an invite line's buttons still work. Other lines ignore it. */
    static void append(UICommandBuilder c, String container, int index, ChatLine line, boolean hud, boolean open,ChatPreferences.Size size) {
        String row = row(hud, index);
        c.appendInline(container, "Group " + row + " { LayoutMode: Top; }");
        if (line.isInvite()) {
            boolean party = line.invite() instanceof ChatLine.PartyInvite;
            String description = line.invite().description();
            Message who = Message.raw(line.invite().inviter()).bold(true).color((party ? ChatChannel.PARTY : ChatChannel.GUILD).color());
            if (hud) {
                // HUDs take no clicks, so the popup only points the way.
                c.append(row, "EterniaMod/ChatDockHudNote.ui");
                c.set(row + " #NoteText.Style.FontSize",size.pixels-1);
                c.set(row + " #NoteText.TextSpans", Message.join(who, Message.raw(description + " Open chat to answer.")));
                return;
            }
            c.append(row, "EterniaMod/ChatDockInvite.ui");
            c.set(row + " #InviteText.Style.FontSize",size.pixels-1);
            c.set(row + " #InviteText.TextSpans", Message.join(who, Message.raw(description + (open ? "" : " This invitation or request has ended."))));
            c.set(row + " #InviteYes.Visible", open);
            c.set(row + " #InviteNo.Visible", open && party);
            if (!party) c.setObject(row + " #InvitePic.Background", new PatchStyle(Value.of(ART + "Channel_guild.png")));
            return;
        }
        if (line.isSystem()) {
            c.append(row, hud ? "EterniaMod/ChatDockHudNote.ui" : "EterniaMod/ChatDockNote.ui");
            c.set(row + " #NoteText.Style.FontSize",size.pixels-1);
            c.set(row + " #NoteText.TextSpans", line.system());
            return;
        }
        c.append(row, hud ? "EterniaMod/ChatDockHudLine.ui" : "EterniaMod/ChatDockLine.ui");
        String parts = row + (hud ? " #HudLine" : " #ChatLine");
        int n = 0;
        pic(c, parts, n++,size.pixels, "Channel_" + line.channel().id());
        String color = line.speakerColor() != null ? line.speakerColor() : line.channel() == ChatChannel.SERVER ? SERVER_NAME_COLOR : line.channel().color();
        var marks = line.marks();
        Message name = Message.raw(line.speaker()).bold(true).color(color);
        word(c, parts, n++,size.pixels, marks == null || marks.rank() == null ? name : Message.join(ChatFormat.rankTag(marks), name));
        if (marks != null && marks.platform() != null) pic(c, parts, n++,size.pixels, "Creator_" + marks.platform());
        if (marks != null && marks.live()) word(c, parts, n++,size.pixels, ChatFormat.liveTag());
        for (var piece : ChatEmotes.pieces(line.text())) {
            if (piece.isEmote()) pic(c, parts, n++,size.pixels, "Emote_" + piece.emote());
            else word(c, parts, n++,size.pixels, Message.raw(piece.text()));
        }
    }

    static String row(boolean hud, int index) { return (hud ? "#ChatPopupRow" : "#DockRow") + index; }

    private static void pic(UICommandBuilder c, String row, int n,int px, String art) {
        String id = "#Pic" + n;
        c.appendInline(row, "Group " + id + " { Anchor: (Width: "+(px+3)+", Height: "+(px+3)+", Right: 5, Top: 2); }");
        c.setObject(row + " " + id + ".Background", new PatchStyle(Value.of(ART + art + ".png")));
    }

    private static void word(UICommandBuilder c, String row, int n,int px, Message text) {
        String id = "#Word" + n;
        c.appendInline(row, "Label " + id + " { Anchor: (Height: "+(px+7)+", Right: 5); Text: \"\"; Style: (FontSize: "+px+", TextColor: #f0e8d5, VerticalAlignment: Center); }");
        c.set(row + " " + id + ".TextSpans", text);
    }
}
