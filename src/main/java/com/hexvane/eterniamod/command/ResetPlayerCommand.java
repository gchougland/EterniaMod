package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.PlayerReset;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import java.util.concurrent.CompletableFuture;

final class ResetPlayerCommand extends AbstractAsyncCommand {
    private final RequiredArg<String> username = withRequiredArg("username", "Exact Hytale username", ArgTypes.STRING);
    private final RequiredArg<String> confirm = withRequiredArg("confirm", "Type confirm to schedule a fresh start", ArgTypes.STRING);

    ResetPlayerCommand() {
        super("resetplayer", "Reset one player, including their personal plot and alpha purchases, on the next server start");
        setPermissionGroups();
        requirePermission("eternia.admin.resetplayer");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        var plugin = EterniaModPlugin.get();
        String name = username.get(context);
        if (!"confirm".equalsIgnoreCase(confirm.get(context))) {
            context.sendMessage(Message.raw("To clear this player's progress, personal plot and alpha purchases, type /e admin resetplayer " + name + " confirm"));
            return CompletableFuture.completedFuture(null);
        }
        String staff = context.sender().getUsername();
        return SocialUiBootstrap.supply(plugin.getServices(), () -> {
            if (!hasPermission(context.sender())) throw new IllegalStateException("You do not have permission to reset players.");
            return PlayerReset.queue(plugin.getServices(), name, staff);
        }).handle((id, error) -> {
            if (error == null) {
                plugin.getLogger().atWarning().log("%s scheduled an individual playtest reset for %s (%s)", staff, name, id);
                context.sendMessage(Message.raw(name + " will start fresh after the next server restart."));
            } else {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                context.sendMessage(Message.raw("Could not schedule the reset. " + cause.getMessage()));
            }
            return null;
        });
    }
}
