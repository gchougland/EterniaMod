package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.chat.ChatChannel;
import com.hypixel.hytale.server.core.command.system.AbstractCommand;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The player commands listed in the Collection's Commands category. Each entry names the words the
 * game registers it under, so the list can show only what the player may run and run it for them.
 */
public final class CommandCatalog {
    private CommandCatalog() {}

    public enum Group {
        TRAVEL("Travel"), HOUSING("Housing and land"), PARTY("Parties"), CHAT("Chat"), MENUS("Menus and records"), TUTORIAL("Tutorial");
        public final String label;
        Group(String label) { this.label = label; }
    }

    /**
     * One command. {@code typed} is what the player would type, with {@code NAME} where a player's
     * name goes; {@code path} is the registered command and subcommand names it runs through.
     */
    public record Entry(Group group, String typed, String does, List<String> path) {
        public boolean needsName() { return typed.contains(" NAME") || typed.endsWith("=NAME"); }
        public boolean needsCode() { return typed.endsWith(" CODE"); }
        public boolean needsInput() { return needsName() || needsCode() || needsMessage(); }
        public boolean needsMessage() { return typed.endsWith(" MESSAGE"); }
        /** The command line to run, without the slash. */
        public String line(String name) {
            String command = needsMessage() ? typed.substring(1, typed.length() - " MESSAGE".length()) : typed.substring(1);
            return needsCode() ? command.replace(" CODE", " " + name) : command.replace(" NAME", " " + name).replace("=NAME", "=" + name);
        }
        /** Whether running it opens a page of its own, which replaces the Journal instead of the Journal closing first. */
        public boolean opensPage() { return OPENS_PAGE.contains(typed); }
    }

    private static final java.util.Set<String> OPENS_PAGE = java.util.Set.of("/e worlds", "/e claim", "/e myplots", "/e housing", "/e land map",
        "/e land friends", "/e land guild",
        "/e menu", "/e quests", "/e stats", "/e stats NAME");

    private static Entry e(Group group, String typed, String does, String... path) { return new Entry(group, typed, does, List.of(path)); }

    public static final List<Entry> ENTRIES = List.of(
        e(Group.MENUS, "/e guest CODE", "Redeem a creator code for the Herald's Guest title.", "eternia", "guest"),
        e(Group.TRAVEL, "/hub", "Go back to the Hub.", "hub"),
        e(Group.TRAVEL, "/mount", "Ride your equipped mount. H does the same.", "mount"),
        e(Group.TRAVEL, "/home", "Return to your own plot.", "home"),
        e(Group.TRAVEL, "/e worlds", "Open the world picker.", "eternia", "worlds"),
        e(Group.TRAVEL, "/tpa NAME", "Ask to go to an online player.", "tpa"),
        e(Group.TRAVEL, "/tpask NAME", "Ask to visit an online player, just like /tpa.", "tpask"),
        e(Group.TRAVEL, "/tpahere NAME", "Ask a player to come to you.", "tpahere"),
        e(Group.TRAVEL, "/tpaccept", "Accept your newest teleport request.", "tpaccept"),
        e(Group.TRAVEL, "/tpdeny", "Turn down your newest teleport request.", "tpdeny"),
        e(Group.TRAVEL, "/tpaccept --player=NAME", "Accept the request from a specific player.", "tpaccept"),
        e(Group.TRAVEL, "/tpdeny --player=NAME", "Turn down the request from a specific player.", "tpdeny"),
        e(Group.HOUSING, "/e claim", "Open Home to claim a plot, or land in an adventure world.", "eternia", "claim"),
        e(Group.HOUSING, "/e myplots", "Open Home to see your plots and hexes.", "eternia", "myplots"),
        e(Group.HOUSING, "/e housing", "Open Home, just like the Home tab in your Journal.", "eternia", "housing"),
        e(Group.HOUSING, "/e shopreturn", "Go back after visiting a player shop.", "eternia", "shopreturn"),
        e(Group.HOUSING, "/e borders", "See plot borders as Off, Low or Strong, like /e borders strong.", "eternia", "borders"),
        e(Group.HOUSING, "/e land map", "Open the map to claim personal land in an adventure world.", "eternia", "land", "map"),
        e(Group.HOUSING, "/e land guild", "Open the map to claim guild land in an adventure world.", "eternia", "land", "guild"),
        e(Group.HOUSING, "/e land friends", "Choose who can use your adventure land.", "eternia", "land", "friends"),
        e(Group.HOUSING, "/e land unfriend NAME", "Stop sharing your adventure land with a player.", "eternia", "land", "unfriend"),
        e(Group.HOUSING, "/e land friend NAME", "Let someone build and open chests on your land.", "eternia", "land", "friend"),
        e(Group.PARTY, "/e party create", "Start a party.", "eternia", "party", "create"),
        e(Group.PARTY, "/e party invite NAME", "Invite a player, if you lead the party.", "eternia", "party", "invite"),
        e(Group.PARTY, "/e party accept NAME", "Join the party you were invited to.", "eternia", "party", "accept"),
        e(Group.PARTY, "/e party decline NAME", "Decline an invitation from that player's party.", "eternia", "party", "decline"),
        e(Group.PARTY, "/e party list", "See who is in your party.", "eternia", "party", "list"),
        e(Group.PARTY, "/e party leave", "Leave your party.", "eternia", "party", "leave"),
        e(Group.PARTY, "/e party kick NAME", "Remove a member if you lead the party.", "eternia", "party", "kick"),
        e(Group.PARTY, "/e party promote NAME", "Give party leadership to this member.", "eternia", "party", "promote"),
        e(Group.PARTY, "/e party disband", "End the party you lead.", "eternia", "party", "disband"),
        e(Group.CHAT, "/e c", "See your current chat channel and the shortcuts for switching channels.", "eternia", "chat"),
        e(Group.CHAT, "/e c server", "Talk to the whole server.", "eternia", "chat", "server"),
        e(Group.CHAT, "/msg NAME MESSAGE", "Send a private message to an online player. You can also type /whisper.", "msg"),
        e(Group.CHAT, "/e c world", "Talk to everyone in your world.", "eternia", "chat", "world"),
        e(Group.CHAT, "/e c nearby", "Talk to players near you.", "eternia", "chat", "nearby"),
        e(Group.CHAT, "/e c party", "Talk to your party.", "eternia", "chat", "party"),
        e(Group.CHAT, "/e c guild", "Talk to your guild.", "eternia", "chat", "guild"),
        e(Group.CHAT, "/e c server MESSAGE", "Send one message to the whole server and keep your current channel.", "eternia", "chat", "server"),
        e(Group.CHAT, "/e c world MESSAGE", "Send one message to players in your world and keep your current channel.", "eternia", "chat", "world"),
        e(Group.CHAT, "/e c nearby MESSAGE", "Send one message to nearby players and keep your current channel.", "eternia", "chat", "nearby"),
        e(Group.CHAT, "/e c party MESSAGE", "Send one message to your party and keep your current channel.", "eternia", "chat", "party"),
        e(Group.CHAT, "/e c guild MESSAGE", "Send one message to your guild and keep your current channel.", "eternia", "chat", "guild"),
        e(Group.CHAT, "/e guildchat MESSAGE", "Send one message to your online guild members and keep your current chat channel.", "eternia", "guildchat"),
        e(Group.CHAT, "/e chat help", "See your channel and the channel list.", "eternia", "chat", "help"),
        e(Group.CHAT, "/e creator youtube", "Creators: show the YouTube picture beside your name in chat.", "eternia", "creator", "youtube"),
        e(Group.CHAT, "/e creator twitch", "Creators: show the Twitch picture beside your name in chat.", "eternia", "creator", "twitch"),
        e(Group.CHAT, "/e creator hide", "Creators: hide your picture in chat.", "eternia", "creator", "hide"),
        e(Group.CHAT, "/e live", "Creators: turn your LIVE mark in chat on or off.", "eternia", "live"),
        e(Group.MENUS, "/e menu", "Open the Eternia menu.", "eternia", "menu"),
        e(Group.MENUS, "/e quests", "Open your quests.", "eternia", "quests"),
        e(Group.MENUS, "/e stats", "Open your records.", "eternia", "stats"),
        e(Group.MENUS, "/e stats NAME", "See another player's records.", "eternia", "stats"),
        e(Group.TUTORIAL, "/e tutorial status", "See how far along you are.", "eternia", "tutorial", "status"),
        e(Group.TUTORIAL, "/e tutorial hide", "Hide the tutorial panel.", "eternia", "tutorial", "hide"),
        e(Group.TUTORIAL, "/e tutorial show", "Bring the panel back.", "eternia", "tutorial", "show"),
        e(Group.TUTORIAL, "/e tutorial skip", "Skip the walkthrough.", "eternia", "tutorial", "skip"),
        e(Group.TUTORIAL, "/e tutorial restart", "Start the walkthrough again.", "eternia", "tutorial", "restart"));

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,32}");

    /** A player name safe to put on a command line: one word of letters, digits and underscores. */
    public static boolean validName(String name) { return name != null && NAME.matcher(name.strip()).matches(); }

    /** What the list shows: a search across every group when there is one, otherwise the chosen group. */
    public static List<Entry> shown(List<Entry> entries, Group group, String search) {
        String query = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) return entries.stream().filter(entry -> entry.group == group).toList();
        String command = registeredSearch(query);
        String[] terms = query.startsWith("/") ? new String[]{query} : query.split("\\s+");
        return entries.stream().filter(entry -> {
            String description = (entry.typed + " " + entry.does + " " + entry.group.label).toLowerCase(Locale.ROOT);
            return java.util.Arrays.stream(terms).allMatch(description::contains)
                || String.join(" ", entry.path).startsWith(command);
        }).toList();
    }

    private static String registeredSearch(String query) {
        String[] words = query.replaceFirst("^/", "").split("\\s+");
        if (words[0].equals("e")) words[0] = "eternia";
        if (words[0].equals("eternia") && words.length >= 2) {
            if (words[1].equals("c")) words[1] = "chat";
            if (words[1].equals("chat") && words.length == 3)
                words[2] = ChatChannel.parse(words[2]).map(ChatChannel::id).orElse(words[2]);
        }
        return String.join(" ", words);
    }

    /**
     * Whether the sender may run this command, asked of the game's own command tree: the command
     * and every subcommand on its path must exist and allow the sender. In memory only.
     */
    public static boolean permitted(CommandSender sender, Entry entry) {
        AbstractCommand command = CommandManager.get().getCommandRegistration().get(entry.path.getFirst());
        if (command == null || !command.hasPermission(sender)) return false;
        for (String word : entry.path.subList(1, entry.path.size())) {
            command = command.getSubCommand(word);
            if (command == null || !command.hasPermission(sender)) return false;
        }
        return true;
    }
}
