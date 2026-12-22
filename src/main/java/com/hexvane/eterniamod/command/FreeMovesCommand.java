package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** /e admin freemoves on|off|status: let everyone move and pack plots without a move credit, or ask for one again. */
final class FreeMovesCommand extends AbstractAsyncCommand {
    private final RequiredArg<String> mode = withRequiredArg("action", "on, off or status", ArgTypes.STRING);

    FreeMovesCommand() {
        super("freemoves", "Turn free plot moves on or off for everyone");
        setPermissionGroups("hytale:WorldEditor");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        var plugin = EterniaModPlugin.get();
        var moves = plugin.getFreeMoves();
        String action = mode.get(context).toLowerCase(Locale.ROOT);
        if (action.equals("status")) return reply(context, "Free plot moves are " + (moves.on() ? "on." : "off. Each move uses one move credit."));
        if (!action.equals("on") && !action.equals("off")) return reply(context, "Use /e admin freemoves on, off or status.");
        return CompletableFuture.runAsync(() -> {
            try {
                boolean changed = moves.set(action.equals("on"));
                if (changed) plugin.getLogger().atInfo().log("%s turned free plot moves %s", context.sender().getUsername(), action);
                context.sendMessage(Message.raw("Free plot moves are " + (changed ? "now " : "already ") + action
                    + (moves.on() ? ". Moving or packing a plot uses no move credit." : ". Each move uses one move credit.")));
            } catch (IOException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not save the free plot moves setting");
                context.sendMessage(Message.raw("That could not be saved, so nothing changed. Try again."));
            }
        });
    }

    private static CompletableFuture<Void> reply(CommandContext context, String message) {
        context.sendMessage(Message.raw(message));
        return CompletableFuture.completedFuture(null);
    }
}
