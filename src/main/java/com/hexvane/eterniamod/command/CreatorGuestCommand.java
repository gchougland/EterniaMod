package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

final class CreatorGuestCommand extends AbstractAsyncCommand {
    private final RequiredArg<String> code = withRequiredArg("code", "Code from a creator", ArgTypes.STRING);

    CreatorGuestCommand() {
        super("guest", "Redeem a creator code for the Herald's Guest title");
        setPermissionGroups("hytale:Adventurer");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        if (!(context.sender() instanceof PlayerRef player)) {
            context.sendMessage(Message.raw("Use your guest code in game."));
            return CompletableFuture.completedFuture(null);
        }
        String input = code.get(context);
        var services = EterniaModPlugin.get().getServices();
        return reply(context, () -> services.creatorCodes().redeem(player.getUuid(), input)
            ? "You earned Herald's Guest! Equip your title in Journal > Collection."
            : "You already claimed Herald's Guest. Equip your title in Journal > Collection.");
    }

    static final class Issue extends AbstractAsyncCommand {
        private final RequiredArg<String> player = withRequiredArg("player", "Creator's username", ArgTypes.STRING);
        private final RequiredArg<Integer> uses = withRequiredArg("uses", "Number of viewers who can use this code", ArgTypes.INTEGER);
        Issue() {
            super("guestcode", "Issue a viewer code for an approved creator");
            setPermissionGroups();
            requirePermission("eternia.admin.herald");
        }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            String name = player.get(context);
            int limit = uses.get(context);
            var services = EterniaModPlugin.get().getServices();
            return reply(context, () -> {
                var account = services.accounts().findByName(name).orElseThrow(() ->
                    new DomainException(DomainException.Code.NOT_FOUND, "That creator must join Eternia first."));
                String code = services.creatorCodes().issue(account.id(), limit);
                return "Viewer code for " + account.displayName() + ". Share this command: /e guest " + code;
            });
        }
    }

    private static CompletableFuture<Void> reply(CommandContext context, Supplier<String> work) {
        var plugin = EterniaModPlugin.get();
        return SocialUiBootstrap.supply(plugin.getServices(), work).handle((message, error) -> {
            if (error == null) context.sendMessage(Message.raw(message));
            else if (error.getCause() instanceof DomainException issue) context.sendMessage(Message.raw(issue.getMessage()));
            else {
                plugin.getLogger().atWarning().withCause(error).log("Creator code request failed");
                context.sendMessage(Message.raw("Could not confirm the creator code. Please try again."));
            }
            return null;
        });
    }
}
