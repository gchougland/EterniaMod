package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.universe.Universe;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** /e admin claims (world) off|on|status: stop or allow claiming in one world, whatever plots it already has. */
final class ClaimsCommand extends AbstractAsyncCommand {
    private final RequiredArg<String> world = withRequiredArg("world", "World name", ArgTypes.STRING);
    private final RequiredArg<String> mode = withRequiredArg("action", "off, on or status", ArgTypes.STRING);

    ClaimsCommand() {
        super("claims", "Stop or allow claiming plots in one world");
        setPermissionGroups("hytale:WorldEditor");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        var plugin = EterniaModPlugin.get();
        var target = Universe.get().getWorld(world.get(context));
        String action = mode.get(context).toLowerCase(Locale.ROOT);
        if (target == null) return reply(context, "No loaded world is called " + world.get(context) + ".");
        String name = target.getName();
        var closures = plugin.getClaimClosures();
        if (action.equals("status"))
            return reply(context, "Claiming is " + (closures.isClosed(name) ? "off" : "on") + " in " + name + ".");
        if (!action.equals("off") && !action.equals("on"))
            return reply(context, "Use /e admin claims " + name + " off, on or status.");
        boolean close = action.equals("off");
        return CompletableFuture.runAsync(() -> {
            try {
                boolean changed = closures.set(name, close);
                if (changed) plugin.getLogger().atInfo().log("%s turned claiming %s in %s", context.sender().getUsername(), action, name);
                context.sendMessage(Message.raw("Claiming is " + (changed ? "now " : "already ") + action + " in " + name + "."
                    + (close ? " Nobody can claim, place or grow a plot there. Plots already there stay until you pack them." : "")));
            } catch (IOException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not save the claiming setting for %s", name);
                context.sendMessage(Message.raw("That could not be saved, so nothing changed. Try again."));
            }
        });
    }

    private static CompletableFuture<Void> reply(CommandContext context, String message) {
        context.sendMessage(Message.raw(message));
        return CompletableFuture.completedFuture(null);
    }
}
