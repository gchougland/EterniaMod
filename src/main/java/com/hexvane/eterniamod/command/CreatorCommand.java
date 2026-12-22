package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.CreatorProfiles.Platform;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.concurrent.CompletableFuture;

/** {@code /e creator youtube|twitch|hide}: the picture a creator shows beside their name in chat. */
final class CreatorCommand extends AbstractCommandCollection {
    CreatorCommand() {
        super("creator", "Show where you make videos or stream");
        setPermissionGroups("hytale:Adventurer");
        for (Platform platform : Platform.values()) addSubCommand(new Choose(platform.id(), platform));
        addSubCommand(new Choose("hide", null));
    }

    private static final class Choose extends AbstractAsyncCommand {
        private final Platform platform;

        Choose(String name, Platform platform) {
            super(name, platform == null ? "Hide your creator picture in chat" : "Show the " + platform.label() + " picture beside your name in chat");
            this.platform = platform;
            setPermissionGroups("hytale:Adventurer");
        }

        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            if (!(context.sender() instanceof PlayerRef player)) return inGameOnly(context);
            var creators = EterniaModPlugin.get().getServices().creators();
            return CreatorGuestCommand.reply(context, () -> {
                creators.choose(player.getUuid(), platform);
                return platform == null ? "Your creator picture is hidden in chat."
                    : "The " + platform.label() + " picture now shows beside your name in chat.";
            });
        }
    }

    /** {@code /e live}: turns the LIVE mark in chat on or off. It turns off by itself when the creator leaves. */
    static final class Live extends AbstractAsyncCommand {
        Live() {
            super("live", "Turn your LIVE mark in chat on or off");
            setPermissionGroups("hytale:Adventurer");
        }

        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            if (!(context.sender() instanceof PlayerRef player)) return inGameOnly(context);
            var creators = EterniaModPlugin.get().getServices().creators();
            return CreatorGuestCommand.reply(context, () -> {
                boolean on = creators.toggleLive(player.getUuid());
                if (Universe.get().getPlayer(player.getUuid()) == null) creators.forget(player.getUuid());
                return on ? "You are marked LIVE in chat. Type /e live again when you finish." : "Your LIVE mark is off.";
            });
        }
    }

    private static CompletableFuture<Void> inGameOnly(CommandContext context) {
        context.sendMessage(Message.raw("Use this command in game."));
        return CompletableFuture.completedFuture(null);
    }
}
