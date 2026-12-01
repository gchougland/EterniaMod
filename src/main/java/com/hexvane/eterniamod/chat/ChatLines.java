package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;

/** Draws chat lines into the dock's log and the popup HUD: channel mark, rank mark, name, then text and emotes. */
final class ChatLines {
    static final String ART = "EterniaMod/Chat/";
    private static final String SERVER_NAME_COLOR = "#f0e8d5";

    private ChatLines() {}

    /** Appends {@code line} as child {@code index} of {@code container}. {@code hud} picks the popup look. */
    static void append(UICommandBuilder c, String container, int index, ChatLine line, boolean hud) {
        String row = row(hud, index);
        c.appendInline(container, "Group " + row + " { LayoutMode: Top; }");
        if (line.isSystem()) {
            c.append(row, hud ? "EterniaMod/ChatDockHudNote.ui" : "EterniaMod/ChatDockNote.ui");
            c.set(row + " #NoteText.TextSpans", line.system());
            return;
        }
        c.append(row, hud ? "EterniaMod/ChatDockHudLine.ui" : "EterniaMod/ChatDockLine.ui");
        String parts = row + (hud ? " #HudLine" : " #ChatLine");
        int n = 0;
        pic(c, parts, n++, "Channel_" + line.channel().id());
        if (line.rank() != null) pic(c, parts, n++, "Rank_" + line.rank());
        String color = line.speakerColor() != null ? line.speakerColor() : line.channel() == ChatChannel.SERVER ? SERVER_NAME_COLOR : line.channel().color();
        word(c, parts, n++, Message.raw(line.speaker()).bold(true).color(color));
        for (var piece : ChatEmotes.pieces(line.text())) {
            if (piece.isEmote()) pic(c, parts, n++, "Emote_" + piece.emote());
            else word(c, parts, n++, Message.raw(piece.text()));
        }
    }

    static String row(boolean hud, int index) { return (hud ? "#ChatPopupRow" : "#DockRow") + index; }

    private static void pic(UICommandBuilder c, String row, int n, String art) {
        String id = "#Pic" + n;
        c.appendInline(row, "Group " + id + " { Anchor: (Width: 18, Height: 18, Right: 5, Top: 2); }");
        c.setObject(row + " " + id + ".Background", new PatchStyle(Value.of(ART + art + ".png")));
    }

    private static void word(UICommandBuilder c, String row, int n, Message text) {
        String id = "#Word" + n;
        c.appendInline(row, "Label " + id + " { Anchor: (Height: 22, Right: 5); Text: \"\"; Style: (FontSize: 15, TextColor: #f0e8d5, VerticalAlignment: Center); }");
        c.set(row + " " + id + ".TextSpans", text);
    }
}
