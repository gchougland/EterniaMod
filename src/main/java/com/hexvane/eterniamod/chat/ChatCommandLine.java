package com.hexvane.eterniamod.chat;

/** Tells a typed command from chat in the Chat Dock: a line starting with {@code /}, as the game's own chat treats it. */
public final class ChatCommandLine {
    private ChatCommandLine() {}

    /** The command to run without its leading slash, or null when the line is chat (or only a slash). */
    public static String command(String typed) {
        if (typed == null) return null;
        String line = typed.strip();
        if (!line.startsWith("/") || line.startsWith("//")) return null;
        String command = line.substring(1).strip();
        return command.isEmpty() ? null : command;
    }
}
