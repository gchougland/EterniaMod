package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.portals.PortalBootstrap;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import java.util.concurrent.CompletableFuture;

/** /e admin teleportermap: makes the map on the teleporter screen again now, instead of waiting for the next one. */
final class TeleporterMapCommand extends AbstractAsyncCommand {
    TeleporterMapCommand() {
        super("teleportermap", "Update the map on the teleporter screen now");
        setPermissionGroups("hytale:WorldEditor");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        return PortalBootstrap.refreshMaps().handle((text, error) -> {
            if (error != null) EterniaModPlugin.get().getLogger().atWarning().withCause(error).log("Could not refresh the teleporter maps");
            context.sendMessage(Message.raw(error == null ? text : "That did not work. Try again in a moment."));
            return null;
        });
    }
}
