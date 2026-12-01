package com.hexvane.eterniamod.chat;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.AbstractCommand;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Command suggestions for the Chat Dock's message box, read from the game's own command tree as the player types:
 * matching commands and subcommands, values for the argument being typed (such as online player names), and the
 * game's usage line for the command so far. In memory only; safe on the world thread.
 */
final class CommandHints {
    private CommandHints() {}

    static final int MAX = 6;

    /** One suggestion: what the box holds after picking it, what the row shows, and its description. */
    record Hint(String completion, String label, Message description) {}

    /** What to show under the box for this text. {@code usage} is null when there is no command yet. */
    record Result(List<Hint> hints, Message usage) {
        static final Result NONE = new Result(List.of(), null);
        boolean empty() { return hints.isEmpty() && usage == null; }
    }

    /** The words of a command line after its slash; a trailing space starts a new, empty word. */
    static List<String> words(String text) {
        String body = text.substring(1);
        List<String> words = new ArrayList<>(List.of(body.split(" ", -1)));
        words.removeIf(String::isEmpty);
        if (body.isEmpty() || body.endsWith(" ")) words.add("");
        return words;
    }

    /** Whether the text is a command line the dock should help with: a slash and at least nothing after it. */
    static boolean commandLine(String text) { return text != null && text.startsWith("/") && !text.startsWith("//") && text.length() <= 200; }

    static boolean startsWith(String value, String prefix) { return value.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT)); }

    private static final Pattern KEY = Pattern.compile("[a-z0-9_]+(\\.[A-Za-z0-9_]+)+");

    /** A description that is a translation key is shown translated by the player's game. */
    static Message describe(String description) {
        if (description == null || description.isBlank()) return Message.raw("");
        return KEY.matcher(description).matches() ? Message.translation(description) : Message.raw(description);
    }

    static Result hints(CommandSender sender, String text) {
        if (!commandLine(text)) return Result.NONE;
        List<String> words = words(text);
        Collection<AbstractCommand> options = permitted(sender, CommandManager.get().getCommandRegistration().values());
        AbstractCommand command = null;
        StringBuilder path = new StringBuilder("/");
        String named = "/";
        int argument = -1;
        for (int i = 0; i < words.size() - 1; i++) {
            AbstractCommand next = argument < 0 ? find(options, words.get(i)) : null;
            if (next != null) {
                command = next;
                path.append(words.get(i)).append(' ');
                named = path.toString();
                options = permitted(sender, command.getSubCommands().values());
            } else {
                if (command == null) return Result.NONE;
                argument = argument < 0 ? 1 : argument + 1;
                path.append(words.get(i)).append(' ');
            }
        }
        String partial = words.getLast();
        List<Hint> hints = new ArrayList<>();
        if (argument < 0) {
            for (AbstractCommand option : options) {
                String name = matchingName(option, partial);
                if (name == null) continue;
                hints.add(new Hint(path + name + " ", path + name, describe(option.getDescription())));
                if (hints.size() == MAX) break;
            }
        }
        if (command != null && hints.size() < MAX) {
            int index = Math.max(0, argument);
            var required = command.getRequiredArguments();
            if (index < required.size() && !(argument < 0 && !hints.isEmpty())) {
                var arg = required.get(index);
                List<String> values;
                try { values = arg.getSuggestions(sender, new String[] {partial}); }
                catch (RuntimeException unavailable) { values = List.of(); }
                // Many of Eternia's commands take a player's name as plain text, which suggests nothing. Offer the
                // players online, as the game does for its own player arguments.
                if ((values == null || values.isEmpty()) && arg.getName() != null && arg.getName().toLowerCase(Locale.ROOT).contains("player"))
                    values = onlineNames(sender);
                for (String value : values == null ? List.<String>of() : values) {
                    if (value == null || value.isBlank() || !startsWith(value, partial)) continue;
                    hints.add(new Hint(path + value + " ", path + value, describe(arg.getDescription())));
                    if (hints.size() == MAX) break;
                }
            }
        }
        // The game's own usage text lists a whole command tree, too long for the dock. Only a command with no
        // subcommands gets a line, naming what it still needs: /e party invite <player>.
        Message usage = null;
        if (command != null && command.getSubCommands().isEmpty())
            usage = Message.raw(usage(named, command.getRequiredArguments().stream().map(arg -> arg.getName()).toList(),
                !command.getVariantCommands().isEmpty()));
        return new Result(List.copyOf(hints), usage);
    }

    /** Everyone online except the sender, by name. */
    private static List<String> onlineNames(CommandSender sender) {
        java.util.UUID self = sender instanceof com.hypixel.hytale.server.core.universe.PlayerRef player ? player.getUuid() : null;
        return com.hypixel.hytale.server.core.universe.Universe.get().getPlayers().stream()
            .filter(player -> !player.getUuid().equals(self)).map(com.hypixel.hytale.server.core.universe.PlayerRef::getUsername)
            .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** A short usage line: the command as typed, then each argument it takes; in brackets when it can be left out. */
    static String usage(String path, List<String> arguments, boolean optional) {
        StringBuilder line = new StringBuilder(path.strip());
        for (String argument : arguments) line.append(' ').append(optional ? "[" : "<").append(argument).append(optional ? "]" : ">");
        return line.toString();
    }

    /** The name or alias of a command that begins with what was typed; the name when both do. */
    private static String matchingName(AbstractCommand command, String partial) {
        String name = command.getName();
        if (name != null && startsWith(name, partial)) return name;
        if (partial.isEmpty()) return null;
        for (String alias : command.getAliases()) if (startsWith(alias, partial)) return alias;
        return null;
    }

    private static AbstractCommand find(Collection<AbstractCommand> options, String word) {
        for (AbstractCommand option : options) {
            if (word.equalsIgnoreCase(option.getName())) return option;
            for (String alias : option.getAliases()) if (word.equalsIgnoreCase(alias)) return option;
        }
        return null;
    }

    /** The commands the sender may run, each once, sorted by name. */
    private static List<AbstractCommand> permitted(CommandSender sender, Collection<AbstractCommand> commands) {
        Set<AbstractCommand> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<AbstractCommand> list = new ArrayList<>();
        for (AbstractCommand command : commands) {
            if (command == null || command.getName() == null || !seen.add(command)) continue;
            boolean allowed;
            try { allowed = command.hasPermission(sender); } catch (RuntimeException unknown) { allowed = false; }
            if (allowed) list.add(command);
        }
        list.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return list;
    }
}
