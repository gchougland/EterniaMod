package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.party.PartyActions;
import com.hexvane.eterniamod.party.PartyRuntime;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncPlayerCommand;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class EterniaPartyCommand extends AbstractCommandCollection {
    public EterniaPartyCommand() {
        super("party", "Create and manage an activity party");
        setPermissionGroups("hytale:Adventurer");
        for (String action : List.of("create","list","invite","accept","decline","leave","kick","promote","disband"))
            addSubCommand(new Action(action));
    }

    private static final class Action extends AbstractAsyncPlayerCommand {
        private final String action;
        private final RequiredArg<String> name;

        Action(String action) {
            super(action, "Party " + action);
            this.action = action;
            name = Set.of("invite","accept","decline","kick","promote").contains(action)
                ? withRequiredArg("player", "Player name", ArgTypes.STRING) : null;
        }

        @Override protected CompletableFuture<Void> executeAsync(CommandContext context, Store<EntityStore> store,
                Ref<EntityStore> ref, PlayerRef player, World world) {
            var runtime = PartyRuntime.get();
            if (runtime == null) {
                player.sendMessage(Message.raw("Parties are unavailable right now."));
                return CompletableFuture.completedFuture(null);
            }
            var services = EterniaModPlugin.get().getServices();
            CompletableFuture<String> result;
            if (name != null) {
                String targetName = name.get(context);
                result = runtime.supply(() -> services.accounts().findByName(targetName))
                    .thenCompose(account -> account.isPresent() ? namedAction(player, account.get().id())
                        : CompletableFuture.completedFuture("That player has not joined Eternia."));
            } else {
                result = switch (action) {
                    case "create" -> PartyActions.create(player);
                    case "leave" -> PartyActions.leave(player);
                    case "disband" -> PartyActions.disband(player);
                    case "list" -> runtime.supply(() -> roster(services, player.getUuid()));
                    default -> throw new IllegalStateException("Unknown party action " + action);
                };
            }
            return result.thenAccept(text -> player.sendMessage(Message.raw(text))).exceptionally(error -> {
                player.sendMessage(Message.raw("The party action could not finish. Try again."));
                return null;
            });
        }

        private CompletableFuture<String> namedAction(PlayerRef actor, UUID target) {
            return switch (action) {
                case "invite" -> PartyActions.invite(actor, target);
                case "accept" -> PartyActions.acceptFrom(actor, target);
                case "decline" -> PartyActions.declineFrom(actor, target);
                case "kick" -> PartyActions.kick(actor, target);
                case "promote" -> PartyActions.promote(actor, target);
                default -> throw new IllegalStateException("Unknown party action " + action);
            };
        }

        private static String roster(EterniaServices services, UUID actor) {
            return services.batch(() -> {
                var party = services.parties().find(actor).orElse(null);
                if (party == null) return "You have no party. Use /e party create.";
                var names = services.accounts().findAll(party.members());
                var lines = new java.util.StringJoiner("\n");
                for (var id : party.members()) {
                    var account = names.get(id);
                    lines.add((account == null ? id.toString() : account.displayName())
                        + (id.equals(party.leader()) ? " · Leader" : "")
                        + (Universe.get().getPlayer(id) == null ? " · Offline" : " · Online"));
                }
                return lines.toString();
            });
        }
    }
}
